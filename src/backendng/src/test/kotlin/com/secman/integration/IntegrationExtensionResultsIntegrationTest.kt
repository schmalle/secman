package com.secman.integration

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubRepository
import com.secman.domain.User.Role
import com.secman.domain.Workgroup
import com.secman.dto.*
import com.secman.event.ChatNotificationEvent
import com.secman.repository.AssetRepository
import com.secman.repository.GithubRepositoryRepository
import com.secman.repository.UserRepository
import com.secman.repository.WorkgroupRepository
import com.secman.service.AppSettingsService
import com.secman.service.AssetBulkDeleteService
import com.secman.service.AssetCascadeDeleteService
import com.secman.service.IntegrationHealthNotifier
import com.secman.service.IntegrationHealthRepository
import com.secman.service.MaterializedViewRefreshService
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import com.secman.util.targetKey
import io.micronaut.context.event.ApplicationEventPublisher
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.mockk.mockk
import io.mockk.verify
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant
import java.util.UUID

/** Contract version 2 against real HTTP and MariaDB, with synthetic hosts only. */
@MicronautTest(environments = ["test"], transactional = false)
class IntegrationExtensionResultsIntegrationTest {
    @Inject @field:Client("/") lateinit var http: HttpClient
    @Inject lateinit var users: UserRepository
    @Inject lateinit var assets: AssetRepository
    @Inject lateinit var groups: WorkgroupRepository
    @Inject lateinit var repositories: GithubRepositoryRepository
    @Inject lateinit var deletion: AssetCascadeDeleteService
    @Inject lateinit var bulkDeletion: AssetBulkDeleteService
    @Inject lateinit var health: IntegrationHealthRepository
    @Inject lateinit var settings: AppSettingsService
    @Inject lateinit var mapper: ObjectMapper
    @Inject lateinit var transactions: io.micronaut.transaction.TransactionOperations<java.sql.Connection>

    private val base = Instant.now().minusSeconds(7200)
    private fun at(minute: Long) = base.plusSeconds(minute * 60)
    private fun unique() = UUID.randomUUID().toString().replace("-", "").take(12)
    private fun host() = "h" + unique() + ".example.test"

    private fun token(vararg roles: Role, group: Workgroup? = null): String {
        val name = "ext-" + UUID.randomUUID()
        val user = TestDataFactory.createUserWithRoles(name, "$name@example.test", Role.USER, *roles)
        if (group != null) user.workgroups = mutableSetOf(group)
        users.save(user)
        return TestAuthHelper.getAuthToken(http, name)
    }
    private val admin by lazy { token(Role.ADMIN) }
    private fun group() = groups.save(Workgroup(name = "ext-" + unique()))
    private fun asset(name: String, uri: String? = null, group: Workgroup? = null, type: String = "SERVER") =
        assets.save(TestDataFactory.createAsset(name, type).apply { this.uri = uri; group?.let { workgroups.add(it) } }).id!!

    private fun count(sql: String, vararg args: Any): Long = transactions.executeRead<Long> { state ->
        state.connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { i, v -> statement.setObject(i + 1, v) }
            statement.executeQuery().use { rows -> check(rows.next()); rows.getLong(1) }
        }
    }
    private fun sql(sql: String, vararg args: Any) = transactions.executeWrite<Int> { state ->
        state.connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { i, v -> statement.setObject(i + 1, v) }
            statement.executeUpdate()
        }
    }

    private fun <T : Any> get(token: String, path: String, type: Argument<T>): T =
        http.toBlocking().retrieve(HttpRequest.GET<Any>(path).bearerAuth(token), type)
    private inline fun <reified T : Any> get(token: String, path: String): T = get(token, path, Argument.of(T::class.java))
    private inline fun <reified T : Any> page(token: String, path: String): List<T> =
        get(token, "/api/integrations/v1$path", Argument.of(IntegrationPage::class.java, T::class.java))
            .content.map { it as T }
    private fun status(block: () -> Any): HttpStatus =
        try { block(); HttpStatus.OK } catch (e: HttpClientResponseException) { e.status }

    private fun post(token: String, body: DirectIntegrationRunRequest) = http.toBlocking().exchange(
        HttpRequest.POST("/api/integrations/v1/direct-runs", body).bearerAuth(token), DirectIntegrationRunAck::class.java).body()!!

    private fun body(url: String, minute: Long, mode: String = "security", vararg findings: IntegrationFindingInput,
                     status: String = "SUCCESS", complete: Boolean = mode != "source") = DirectIntegrationRunRequest(
        mode, url, null, "ext-run:" + UUID.randomUUID(), status, complete, at(minute).minusSeconds(5), at(minute), "{}",
        findings.toList())

    private fun finding(id: String) = IntegrationFindingInput(id, severity = "HIGH", title = "Finding $id")
    private fun png() = IntegrationAttachmentInput("shot.png", "image/png",
        mapper.readTree(File("../../docs/contracts/integration-direct-run-v2.json")).get("screenshots")[0].get("base64").asText())

    private fun pqc(host: String, status: String) = PqcObservationInput("https://$host:443/", status)

    @Test
    fun `two urls on one asset keep separate subjects and never resolve each other`() {
        val host = host()
        val first = post(admin, body("https://$host/a", 1, findings = arrayOf(finding("one"))))
        val second = post(admin, body("https://$host/b", 2, findings = arrayOf(finding("two"))))
        assertThat(second.assetId).isEqualTo(first.assetId)
        assertThat(second.subjectId).isNotEqualTo(first.subjectId)
        assertThat(second.resolved).isZero()

        // Default port and host case name the same URL.
        val again = post(admin, body("https://${host.uppercase()}:443/a", 3))
        assertThat(again.subjectId).isEqualTo(first.subjectId)
        assertThat(again.resolved).isEqualTo(1)
        val open = page<IntegrationFindingDto>(admin, "/findings?assetId=${first.assetId}&state=OPEN&includeHistorical=true")
        assertThat(open.map { it.externalId }).containsExactly("two")
        assertThat(get<IntegrationSubjectDto>(admin, "/api/integrations/v1/subjects/${first.subjectId}").targetUrl)
            .isEqualTo("https://${host.uppercase()}:443/a")
    }

    @Test
    fun `a subject without a url key is adopted only by the url it recorded`() {
        val host = host()
        val inventory = WebInventoryInput(false, WebExposureInput("https://$host/a", null, "REACHABLE", 200, 0, "local"))
        val first = post(admin, body("https://$host/a", 1).copy(inventory = inventory))
        sql("UPDATE integration_subject SET target_key = '', target_url = NULL WHERE id = ?", first.subjectId)

        assertThat(post(admin, body("https://$host/b", 2)).subjectId).isNotEqualTo(first.subjectId)
        assertThat(post(admin, body("https://$host/a", 3)).subjectId).isEqualTo(first.subjectId)
        assertThat(count("SELECT COUNT(*) FROM integration_subject WHERE id = ? AND target_key = ?",
            first.subjectId, targetKey("https://$host/a", false)!!)).isEqualTo(1)
    }

    @Test
    fun `a named asset must be accessible and match the target`() {
        val group = group()
        val host = host()
        val id = asset("box-" + unique(), "https://$host/app", group)
        val hidden = asset(host())
        val vuln = token(Role.VULN, group = group)
        val assetsBefore = count("SELECT COUNT(*) FROM asset")

        assertThat(post(vuln, body("https://${host.uppercase()}/other", 1).copy(assetId = id)).assetId).isEqualTo(id)
        assertThat(status { post(vuln, body("https://$host/", 2).copy(assetId = hidden)) }).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(status { post(admin, body("https://$host/", 3).copy(assetId = Long.MAX_VALUE)) }).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(status { post(vuln, body("https://${host()}/", 4).copy(assetId = id)) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(count("SELECT COUNT(*) FROM asset")).isEqualTo(assetsBefore)
    }

    @Test
    fun `source mode resolves by asset, inventory and uri, and only admin creates`() {
        val group = group()
        val vuln = token(Role.VULN, group = group)
        val name = "org-" + unique() + "/repo"
        val url = "https://github.com/$name"

        assertThat(status { post(vuln, body(url, 1, "source")) }).isEqualTo(HttpStatus.NOT_FOUND)
        val inventory = repositories.save(GithubRepository(githubRepoId = System.nanoTime(), name = "repo",
            owner = name.substringBefore('/'), fullName = name, htmlUrl = url))
        assertThat(status { post(vuln, body(url, 2, "source")) }).isEqualTo(HttpStatus.NOT_FOUND)

        val created = post(admin, body(url, 3, "source"))
        assertThat(created.assetCreated).isTrue()
        assertThat(assets.findById(created.assetId).get().type).isEqualTo("REPOSITORY")
        assertThat(get<IntegrationSubjectDto>(admin, "/api/integrations/v1/subjects/${created.subjectId}").githubRepositoryId)
            .isEqualTo(inventory.id)
        assertThat(post(admin, body(url, 4, "source")).subjectId).isEqualTo(created.subjectId)

        listOf("$url.git", "$url/", "$url.git/").forEachIndexed { i, it ->
            assertThat(post(admin, body(it, 10L + i, "source")).subjectId).isEqualTo(created.subjectId)
        }

        // Without inventory the asset with exactly that URI is used; the asset id form ignores .git and a slash.
        val other = "https://git.example.test/team/" + unique()
        val byUri = asset("manual-" + unique(), "$other.git", group, "REPOSITORY")
        assertThat(post(vuln, body(other, 5, "source")).assetId).isEqualTo(byUri)
        assertThat(post(vuln, body("$other/", 6, "source").copy(assetId = byUri)).assetId).isEqualTo(byUri)
        assertThat(status { post(vuln, body("$other-x", 7, "source").copy(assetId = byUri)) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { post(admin, body(other, 8, "source", complete = true)) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { post(admin, body("https://git.example.test/", 9, "source")) }).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    private fun inventoryRepository(name: String) = repositories.save(GithubRepository(githubRepoId = System.nanoTime(),
        name = "repo", owner = name.substringBefore('/'), fullName = name, htmlUrl = "https://github.com/$name"))

    private fun subject(id: Long) = get<IntegrationSubjectDto>(admin, "/api/integrations/v1/subjects/$id")

    @Test
    fun `source mode prefers an accessible uri match over creating the inventory asset`() {
        val group = group()
        val name = "org-" + unique() + "/repo"
        val url = "https://github.com/$name"
        val existing = asset("manual-" + unique(), url, group, "REPOSITORY")
        val inventory = inventoryRepository(name)

        val ack = post(admin, body(url, 1, "source"))

        assertThat(ack.assetId).isEqualTo(existing)
        assertThat(ack.assetCreated).isFalse()
        assertThat(count("SELECT COUNT(*) FROM asset WHERE name = ?", name)).isZero()
        assertThat(subject(ack.subjectId).githubRepositoryId).isEqualTo(inventory.id)
        assertThat(post(token(Role.VULN, group = group), body(url, 2, "source")).subjectId).isEqualTo(ack.subjectId)
    }

    @Test
    fun `an existing subject is linked once the inventory knows the repository`() {
        val byUri = "org-" + unique() + "/repo"
        val byId = "org-" + unique() + "/repo"
        val named = asset("manual-" + unique(), "https://github.com/$byId", type = "REPOSITORY")
        val first = post(admin, body("https://github.com/$byUri", 1, "source"))
        val second = post(admin, body("https://github.com/$byId", 1, "source").copy(assetId = named))
        assertThat(subject(first.subjectId).githubRepositoryId).isNull()

        val one = inventoryRepository(byUri)
        val two = inventoryRepository(byId)
        assertThat(post(admin, body("https://github.com/$byUri", 2, "source")).subjectId).isEqualTo(first.subjectId)
        assertThat(post(admin, body("https://github.com/$byId", 2, "source").copy(assetId = named)).subjectId)
            .isEqualTo(second.subjectId)

        assertThat(subject(first.subjectId).githubRepositoryId).isEqualTo(one.id)
        assertThat(subject(second.subjectId).githubRepositoryId).isEqualTo(two.id)
    }

    @Test
    fun `a given owner wins when the asset is created through the inventory`() {
        val name = "org-" + unique() + "/repo"
        inventoryRepository(name)
        val ack = post(admin, body("https://github.com/$name", 1, "source").copy(owner = " team@example.org "))
        assertThat(ack.assetCreated).isTrue()
        assertThat(assets.findById(ack.assetId).get().owner).isEqualTo("team@example.org")
    }

    @Test
    fun `an unchanged status after a long gap starts a new period and keeps past weeks`() {
        val host = host()
        val token = admin
        fun scan(minute: Long) = post(token, body("https://$host/", minute, "pqc").copy(pqc = pqc(host, "CLASSICAL_ONLY")))
        val ack = scan(1)
        sql("UPDATE pqc_status_period SET started_at = TIMESTAMPADD(DAY, -70, started_at), " +
            "last_observed_at = TIMESTAMPADD(DAY, -60, last_observed_at) WHERE asset_id = ?", ack.assetId)
        sql("UPDATE pqc_observation SET observed_at = TIMESTAMPADD(DAY, -60, observed_at), " +
            "status_changed_at = TIMESTAMPADD(DAY, -70, status_changed_at) WHERE asset_id = ?", ack.assetId)
        fun trend() = get<PqcTrendDto>(token, "/api/pqc/trend?weeks=10&assetId=${ack.assetId}").weeks
            .map { it.assetsByVerdict["NOT_READY"] }
        // Weeks 9..0 back: observed 60 days ago, so weeks 8 to 5 count and the later ones do not.
        val before = listOf(1L, 1L, 1L, 1L, 1L, 0L, 0L, 0L, 0L, 0L)
        assertThat(trend()).isEqualTo(before)

        scan(2)

        assertThat(count("SELECT COUNT(*) FROM pqc_status_period WHERE asset_id = ?", ack.assetId)).isEqualTo(2)
        assertThat(count("SELECT COUNT(*) FROM pqc_status_period WHERE asset_id = ? AND ended_at = last_observed_at",
            ack.assetId)).isEqualTo(1)
        assertThat(count("SELECT COUNT(*) FROM pqc_observation WHERE asset_id = ? " +
            "AND status_changed_at < TIMESTAMPADD(DAY, -60, observed_at)", ack.assetId)).isEqualTo(1)
        assertThat(trend()).isEqualTo(before.dropLast(1) + 1L)
    }

    @Test
    fun `personal data findings are rejected and only the summary is stored`() {
        val url = "https://git.example.test/team/" + unique()
        listOf(finding("x").copy(ruleId = "PDP-CONTACT"), finding("source-v1:PDP-CONTACT:1")).forEach {
            assertThat(status { post(admin, body(url, 1, "source", it)) }).isEqualTo(HttpStatus.BAD_REQUEST)
        }
        val data = PersonalDataInput(true, 4, 2, mapOf("contact" to 3), false, true, false, "abc123")
        val ack = post(admin, body(url, 2, "source").copy(personalData = data))

        assertThat(get<IntegrationRunDetailDto>(admin, "/api/integrations/v1/runs/${ack.runId}").personalData).isEqualTo(data)
        val path = "/privacy-summaries?assetId=${ack.assetId}"
        val row = page<PrivacySummaryDto>(admin, "$path&category=contact&potential=true").single()
        assertThat(row.categories).containsExactly(org.assertj.core.api.Assertions.entry("contact", 3))
        assertThat(row.tableCount).isEqualTo(2)
        assertThat(page<PrivacySummaryDto>(admin, "$path&category=health")).isEmpty()
        assertThat(page<PrivacySummaryDto>(admin, "$path&potential=false")).isEmpty()
        assertThat(page<PrivacySummaryDto>(token(Role.VULN), path)).isEmpty()
        assertThat(status { page<PrivacySummaryDto>(token(), path) }).isEqualTo(HttpStatus.FORBIDDEN)

        // Access to the asset alone does not show the summary.
        val group = group()
        sql("INSERT INTO asset_workgroups (asset_id, workgroup_id) VALUES (?, ?)", ack.assetId, group.id!!)
        val reader = token(group = group)
        assertThat(get<IntegrationRunDetailDto>(reader, "/api/integrations/v1/runs/${ack.runId}").personalData).isNull()
        listOf(Role.VULN, Role.SECCHAMPION).forEach {
            assertThat(get<IntegrationRunDetailDto>(token(it, group = group), "/api/integrations/v1/runs/${ack.runId}").personalData)
                .isEqualTo(data)
        }

        // The next summary replaces this one, so the old run no longer reports any.
        post(admin, body(url, 3, "source").copy(personalData = data.copy(categories = mapOf("health" to 1))))
        assertThat(get<IntegrationRunDetailDto>(admin, "/api/integrations/v1/runs/${ack.runId}").personalData).isNull()
        assertThat(page<PrivacySummaryDto>(admin, path).single().categories.keys).containsExactly("health")

        transactions.executeWrite<Any?> { deletion.deleteAsset(ack.assetId, "test-admin", true) }
        assertThat(count("SELECT COUNT(*) FROM integration_privacy_summary WHERE subject_id = ?", ack.subjectId)).isZero()
    }

    @Test
    fun `screenshots are downloadable and kept for the latest three runs`() {
        val url = "https://${host()}/"
        val runs = (1L..4L).map { post(admin, body(url, it).copy(screenshots = listOf(png()))) }
        fun detail(id: Long) = get<IntegrationRunDetailDto>(admin, "/api/integrations/v1/runs/$id")
        assertThat(detail(runs[0].runId).screenshots).isEmpty()
        assertThat(runs.drop(1).map { detail(it.runId).screenshots.size }).containsExactly(1, 1, 1)
        val shot = detail(runs[3].runId).screenshots.single()
        val path = "/api/integrations/v1/runs/${runs[3].runId}/screenshots/${shot.id}"
        val response = http.toBlocking().exchange(HttpRequest.GET<Any>(path).bearerAuth(admin), ByteArray::class.java)
        assertThat(response.header("X-Content-Type-Options")).isEqualTo("nosniff")
        assertThat(response.header("Content-Disposition")).startsWith("attachment;")
        assertThat(status { get<ByteArray>(token(Role.VULN), path) }).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(status { get<ByteArray>(admin, "/api/integrations/v1/runs/${runs[1].runId}/screenshots/${shot.id}") })
            .isEqualTo(HttpStatus.NOT_FOUND)
        val text = IntegrationAttachmentInput("a.txt", "text/plain", "ZXZpZGVuY2U=")
        assertThat(status { post(admin, body(url, 5).copy(screenshots = listOf(text))) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { post(admin, body(url, 6).copy(screenshots = List(6) { png() })) }).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `version 2 fixtures are accepted and their new fields can be read back and filtered`() {
        val direct = mapper.readValue(File("../../docs/contracts/integration-direct-run-v2.json"), DirectIntegrationRunRequest::class.java)
        val host = host()
        val id = asset(host, "https://$host/")
        val ack = post(admin, direct.copy(targetUrl = "https://$host/", assetId = id, runKey = "v2-" + unique()))
        val detail = get<IntegrationRunDetailDto>(admin, "/api/integrations/v1/runs/${ack.runId}")
        assertThat(detail.diagnostics).isEqualTo(direct.diagnostics)
        assertThat(detail.pqc).isEqualTo(direct.pqc)
        assertThat(detail.run.errorCount).isEqualTo(1)
        assertThat(detail.screenshots).hasSize(1)

        val expected = direct.findings.single()
        val filters = "assetId=$id&ruleId=${expected.ruleId}&cwe=CWE-693&validation=DETERMINISTIC&suppressed=false"
        val found = page<IntegrationFindingDto>(admin, "/findings?$filters").single()
        assertThat(found.detectedBy).isEqualTo(expected.detectedBy)
        assertThat(found.owasp).isEqualTo(expected.owasp)
        assertThat(page<IntegrationFindingDto>(admin, "/findings?assetId=$id&suppressed=true")).isEmpty()
        assertThat(page<IntegrationRunDto>(admin, "/runs?assetId=$id&status=SUCCESS&since=2000-01-01T00:00:00Z")).hasSize(1)
        assertThat(page<IntegrationRunDto>(admin, "/runs?assetId=$id&since=2999-01-01T00:00:00Z")).isEmpty()
        assertThat(get<PqcObservationPage>(admin, "/api/pqc/observations?assetId=$id").totalElements).isEqualTo(1)

        // The source fixture's ids are placeholders, so its blocks are applied through a direct source run.
        val source = mapper.readValue(File("../../docs/contracts/integration-run-v2.json"), IntegrationRunRequest::class.java)
        val accepted = post(admin, body("https://git.example.test/team/" + unique(), 1, "source", source.findings.single(),
            status = "PARTIAL").copy(diagnostics = source.diagnostics, personalData = source.personalData))
        assertThat(accepted.accepted).isEqualTo(1)
    }

    @Test
    fun `diagnostics accept host names only and web blocks stay with web modes`() {
        val url = "https://${host()}/"
        val browser = RunDiagnosticsInput(browser = BrowserDiagnosticsInput("OK", hops = listOf("$url?token=1")))
        assertThat(status { post(admin, body(url, 1).copy(diagnostics = browser)) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { post(admin, body(url, 1).copy(personalData = PersonalDataInput(false, 0, 0))) })
            .isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { post(admin, body("https://git.example.test/a/b", 1, "source").copy(screenshots = listOf(png()))) })
            .isEqualTo(HttpStatus.BAD_REQUEST)
    }

    private fun targets(token: String, query: String) =
        get<ScanTargetPage>(token, "/api/integrations/v1/scan-targets?$query")

    @Test
    fun `scan targets are scoped and report their state`() {
        val group = group()
        val member = token(Role.VULN, group = group)
        val hosts = List(4) { host() }
        val ok = asset(hosts[0], "HTTPS://${hosts[0].uppercase()}/app?x=1#y", group)
        val failing = asset(hosts[1], "https://${hosts[1]}", group)
        val overdue = asset(hosts[2], "http://${hosts[2]}:8080/", group)
        val never = asset(hosts[3], "https://${hosts[3]}/", group)
        asset(host(), "https://user:secret@${host()}/", group)
        asset(host(), "ssh://${host()}/", group)
        asset(host(), "https://git.example.test/a/b", group, "REPOSITORY")
        asset(host(), "https://${host()}/")

        fun run(id: Long, url: String, status: String) =
            post(admin, body(url, 1, status = status, complete = false).copy(assetId = id,
                diagnostics = RunDiagnosticsInput(errors = listOf("could not connect"))))
        run(ok, "HTTPS://${hosts[0].uppercase()}/app", "SUCCESS")
        run(failing, "https://${hosts[1]}", "FAILED")
        val late = run(overdue, "http://${hosts[2]}:8080/", "SUCCESS")
        // A run for another URL of the asset says nothing about the asset's own address.
        run(never, "https://${hosts[3]}/elsewhere", "SUCCESS")
        sql("UPDATE integration_subject SET last_successful_scan_at = TIMESTAMPADD(DAY, -30, last_successful_scan_at) WHERE id = ?",
            late.subjectId)

        val all = targets(member, "mode=security")
        assertThat(all.content.map { it.assetId to it.state })
            .containsExactly(ok to "OK", failing to "FAILING", overdue to "OVERDUE", never to "NEVER")
        assertThat(all.counts).containsEntry("OK", 1L).containsEntry("FAILING", 1L)
            .containsEntry("OVERDUE", 1L).containsEntry("NEVER", 1L)
        assertThat(all.content.first().url).isEqualTo("HTTPS://${hosts[0].uppercase()}/app")
        assertThat(all.content[1].lastError).isEqualTo("could not connect")
        assertThat(all.content[3].dueAt).isNull()
        val filtered = targets(member, "mode=security&state=FAILING&size=1")
        assertThat(filtered.content.map { it.assetId }).containsExactly(failing)
        assertThat(filtered.totalElements).isEqualTo(1)
        assertThat(targets(member, "size=2&page=1").content.map { it.assetId }).containsExactly(overdue, never)
        // The pqc mode has its own scanner, so nothing has been checked in it.
        assertThat(targets(member, "state=NEVER").totalElements).isEqualTo(4)
        assertThat(targets(token(Role.VULN), "mode=security").content).isEmpty()
        assertThat(status { targets(member, "mode=source") }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { targets(token(), "mode=pqc") }).isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `a plain http url shares the pqc target of its https endpoint`() {
        val host = host()
        val first = post(admin, body("https://$host/", 1, "pqc", complete = false))
        listOf("http://$host/", "http://${host.uppercase()}:80/path").forEachIndexed { i, url ->
            assertThat(post(admin, body(url, 2L + i, "pqc", complete = false)).subjectId).isEqualTo(first.subjectId)
        }
        assertThat(post(admin, body("http://$host:8080/", 5, "pqc", complete = false)).subjectId)
            .isNotEqualTo(first.subjectId)
    }

    @Test
    fun `a recent deliberate skip is neither failing nor stale until the scans stop`() {
        val group = group()
        val member = token(Role.VULN, group = group)
        val host = host()
        val id = asset(host, "http://$host:8080/", group)
        val skipped = post(admin, body("http://$host:8080/", 119, status = "SKIPPED", complete = false).copy(assetId = id))
        sql("UPDATE integration_subject SET created_at = TIMESTAMPADD(DAY, -30, created_at) WHERE id = ?", skipped.subjectId)
        fun subject() = get<IntegrationSubjectDto>(admin, "/api/integrations/v1/subjects/${skipped.subjectId}")
        fun staleCount() = get<IntegrationSummaryDto>(member, "/api/integrations/v1/summary").staleSubjects
        fun marked() = count("SELECT COUNT(*) FROM integration_subject WHERE id = ? AND stale_notified_at IS NOT NULL", skipped.subjectId)
        fun claim() = health.claimStaleSubjects(skipped.scannerId, Instant.now())

        val recent = targets(member, "mode=security&state=SKIPPED")
        assertThat(recent.content.map { it.assetId }).containsExactly(id)
        assertThat(recent.counts).containsEntry("SKIPPED", 1L).containsEntry("FAILING", 0L).containsEntry("OVERDUE", 0L)
        assertThat(recent.content.single().dueAt).isAfter(Instant.now())
        assertThat(subject().stale).isFalse()
        assertThat(staleCount()).isZero()
        claim()
        assertThat(marked()).isZero()

        sql("UPDATE integration_subject SET last_scan_at = TIMESTAMPADD(DAY, -30, last_scan_at) WHERE id = ?", skipped.subjectId)
        assertThat(targets(member, "mode=security").content.single().state).isEqualTo("OVERDUE")
        assertThat(subject().stale).isTrue()
        assertThat(staleCount()).isEqualTo(1)
        claim()
        assertThat(marked()).isEqualTo(1)
    }

    @Test
    fun `stale subjects are claimed one by one and a success clears the mark`() {
        val url = "https://${host()}/"
        val ack = post(admin, body(url, 1))
        fun marked() = count("SELECT COUNT(*) FROM integration_subject WHERE id = ? AND stale_notified_at IS NOT NULL", ack.subjectId)
        fun age() = sql("UPDATE integration_subject SET last_successful_scan_at = TIMESTAMPADD(DAY, -30, last_successful_scan_at) WHERE id = ?",
            ack.subjectId)
        age()
        val publisher = mockk<ApplicationEventPublisher<ChatNotificationEvent>>(relaxed = true)
        val notifier = IntegrationHealthNotifier(health, publisher, settings, mockk<MaterializedViewRefreshService>(relaxed = true))
        notifier.sweep()
        notifier.sweep()
        verify(exactly = 1) { publisher.publishEvent(any()) }
        assertThat(marked()).isEqualTo(1)

        post(admin, body(url, 2, status = "FAILED", complete = false))
        assertThat(marked()).isEqualTo(1)
        post(admin, body(url, 3))
        assertThat(marked()).isZero()
    }

    @Test
    fun `status periods follow status changes and feed the weekly trend`() {
        val host = host()
        val token = admin
        val ack = post(token, body("https://$host/", 1, "pqc").copy(pqc = pqc(host, "CLASSICAL_ONLY")))
        fun periods() = count("SELECT COUNT(*) FROM pqc_status_period WHERE asset_id = ?", ack.assetId)
        post(token, body("https://$host/", 2, "pqc").copy(pqc = pqc(host, "CLASSICAL_ONLY")))
        post(token, body("https://$host/", 3, "pqc").copy(pqc = pqc(host, "INCONCLUSIVE")))
        assertThat(periods()).isEqualTo(1)
        post(token, body("https://$host/", 4, "pqc").copy(pqc = pqc(host, "PQ_PREFERRED")))
        assertThat(periods()).isEqualTo(2)
        assertThat(count("SELECT COUNT(*) FROM pqc_status_period WHERE asset_id = ? AND ended_at IS NULL", ack.assetId)).isEqualTo(1)

        // Move the first period back so that only it covers the week before last.
        sql("UPDATE pqc_status_period SET started_at = TIMESTAMPADD(DAY, -20, started_at), " +
            "ended_at = TIMESTAMPADD(DAY, -10, ended_at), last_observed_at = TIMESTAMPADD(DAY, -10, last_observed_at) " +
            "WHERE asset_id = ? AND ended_at IS NOT NULL", ack.assetId)
        sql("UPDATE pqc_status_period SET started_at = TIMESTAMPADD(DAY, -10, started_at) WHERE asset_id = ? AND ended_at IS NULL",
            ack.assetId)
        val trend = get<PqcTrendDto>(token, "/api/pqc/trend?weeks=4&assetId=${ack.assetId}").weeks
        assertThat(trend.map { it.assetsByVerdict["NOT_READY"] }).containsExactly(0L, 1L, 0L, 0L)
        assertThat(trend.map { it.assetsByVerdict["READY"] }).containsExactly(0L, 0L, 1L, 1L)
        assertThat(get<PqcTrendDto>(token(Role.VULN), "/api/pqc/trend?weeks=2").weeks)
            .allSatisfy { assertThat(it.assetsByVerdict.values.sum()).isZero() }
        assertThat(status { get<PqcTrendDto>(token, "/api/pqc/trend?weeks=105") }).isEqualTo(HttpStatus.BAD_REQUEST)

        transactions.executeWrite<Any?> { deletion.deleteAsset(ack.assetId, "test-admin", true) }
        assertThat(periods()).isZero()
    }

    @Test
    fun `bulk deletion removes the version 2 rows`() {
        val host = host()
        post(admin, body("https://$host/", 1).copy(pqc = pqc(host, "NO_TLS13"), screenshots = listOf(png())))
        post(admin, body("https://git.example.test/team/" + unique(), 1, "source")
            .copy(personalData = PersonalDataInput(true, 1, 1, mapOf("contact" to 1))))

        bulkDeletion.deleteAllAssets()

        listOf("integration_attachment", "pqc_status_period", "integration_privacy_category",
            "integration_privacy_summary", "integration_subject").forEach {
            assertThat(count("SELECT COUNT(*) FROM $it")).describedAs(it).isZero()
        }
    }
}

package com.secman.integration

import com.secman.domain.NotificationLog
import com.secman.domain.NotificationType
import com.secman.domain.Workgroup
import com.secman.dto.*
import com.secman.repository.AssetRepository
import com.secman.repository.NotificationLogRepository
import com.secman.repository.UserRepository
import com.secman.repository.WorkgroupRepository
import com.secman.service.AssetCascadeDeleteService
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** Real HTTP and MariaDB; every fixture uses unique synthetic names under the disposable test schema. */
@MicronautTest(environments = ["test"], transactional = false)
class IntegrationDirectRunIntegrationTest {
    @Inject @field:Client("/") lateinit var http: HttpClient
    @Inject lateinit var users: UserRepository
    @Inject lateinit var assets: AssetRepository
    @Inject lateinit var groups: WorkgroupRepository
    @Inject lateinit var deletion: AssetCascadeDeleteService
    @Inject lateinit var notifications: NotificationLogRepository
    @Inject lateinit var transactions: io.micronaut.transaction.TransactionOperations<java.sql.Connection>

    private val base = Instant.now().minusSeconds(7200)
    private fun at(minute: Long) = base.plusSeconds(minute * 60)
    private fun host() = "h" + UUID.randomUUID().toString().replace("-", "").take(12) + ".example.test"

    private fun token(vararg roles: com.secman.domain.User.Role, group: Workgroup? = null): String {
        val name = "direct-" + UUID.randomUUID()
        val user = TestDataFactory.createUserWithRoles(name, "$name@example.test", com.secman.domain.User.Role.USER, *roles)
        if (group != null) user.workgroups = mutableSetOf(group)
        users.save(user)
        return TestAuthHelper.getAuthToken(http, name)
    }
    private val admin get() = token(com.secman.domain.User.Role.ADMIN)

    private fun group() = groups.save(Workgroup(name = "direct-" + UUID.randomUUID().toString().take(20)))
    private fun asset(name: String, group: Workgroup? = null, account: String? = null) =
        assets.save(TestDataFactory.createAsset(name).apply { group?.let { workgroups.add(it) }; cloudAccountId = account }).id!!

    private fun pqc(host: String, status: String = "CLASSICAL_ONLY") = PqcObservationInput(
        "https://$host:443/", status, "203.0.113.10", true, null, "x25519", false, "classical only",
        "RSA-2048", "sha256WithRSAEncryption", true)

    private fun body(
        url: String, minute: Long, mode: String = "security", key: String = UUID.randomUUID().toString(),
        pqc: PqcObservationInput? = null, status: String = "SUCCESS", account: String? = null
    ) = DirectIntegrationRunRequest(mode, url, account, "secman-web-check-direct-v1:$key", status, true,
        at(minute).minusSeconds(5), at(minute), "{}", emptyList(), null, pqc)

    private fun post(token: String, body: DirectIntegrationRunRequest) = http.toBlocking().exchange(
        HttpRequest.POST("/api/integrations/v1/direct-runs", body).bearerAuth(token), DirectIntegrationRunAck::class.java).body()!!

    private fun status(block: () -> Any): HttpStatus =
        try { block(); HttpStatus.OK } catch (e: HttpClientResponseException) { e.status }

    private fun count(sql: String, vararg args: Any): Long = transactions.executeRead<Long> { state ->
        state.connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { i, v -> statement.setObject(i + 1, v) }
            statement.executeQuery().use { rows -> check(rows.next()); rows.getLong(1) }
        }
    }
    private fun updateRow(sql: String, vararg args: Any) = transactions.executeWrite<Int> { state ->
        state.connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { i, v -> statement.setObject(i + 1, v) }
            statement.executeUpdate()
        }
    }

    private fun observations(token: String, query: String = ""): PqcObservationPage = http.toBlocking().retrieve(
        HttpRequest.GET<Any>("/api/pqc/observations$query").bearerAuth(token), PqcObservationPage::class.java)

    @Test
    fun `admin run auto-creates the asset and a second run reuses it`() {
        val token = admin
        val host = host()
        val first = post(token, body("https://${host.uppercase()}/", 1))
        assertThat(first.assetCreated).isTrue()
        assertThat(first.accepted).isZero()
        val asset = assets.findByNameIgnoreCase(host)!!
        assertThat(asset.id).isEqualTo(first.assetId)
        assertThat(asset.type).isEqualTo("SERVER")
        assertThat(asset.owner).isEqualTo("CLI-IMPORT")
        assertThat(asset.uri).isEqualTo("https://${host.uppercase()}/")
        assertThat(asset.manualCreator).isNotNull()

        val second = post(token, body("https://$host/", 2))
        assertThat(second.assetCreated).isFalse()
        assertThat(second.assetId).isEqualTo(first.assetId)
        assertThat(second.scannerId).isEqualTo(first.scannerId)
        assertThat(second.subjectId).isEqualTo(first.subjectId)
        assertThat(count("SELECT COUNT(*) FROM asset WHERE name = ?", host)).isEqualTo(1)
    }

    @Test
    fun `identical retry replays and reused run key with other content conflicts`() {
        val token = admin
        val host = host()
        val request = body("https://$host/", 1, key = "replay-${UUID.randomUUID()}")
        val first = post(token, request)
        assertThat(post(token, request).replayed).isTrue()
        assertThat(post(token, request).runId).isEqualTo(first.runId)
        assertThat(status { post(token, request.copy(completeCoverage = false)) }).isEqualTo(HttpStatus.CONFLICT)
    }

    @Test
    fun `single subject route follows the listing scope and capabilities need a login`() {
        val ack = post(admin, body("https://${host()}/", 1))
        fun subject(token: String) = http.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/integrations/v1/subjects/${ack.subjectId}").bearerAuth(token), IntegrationSubjectDto::class.java)

        val found = subject(admin)
        assertThat(found.id).isEqualTo(ack.subjectId)
        assertThat(found.scannerId).isEqualTo(ack.scannerId)
        assertThat(found.assetId).isEqualTo(ack.assetId)
        assertThat(status { subject(token(com.secman.domain.User.Role.VULN)) }).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(status { http.toBlocking().retrieve(HttpRequest.GET<Any>("/api/integrations/v1/subjects/${ack.subjectId}")) })
            .isEqualTo(HttpStatus.UNAUTHORIZED)

        val limits = http.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/integrations/v1/capabilities").bearerAuth(token(com.secman.domain.User.Role.VULN)),
            IntegrationCapabilitiesDto::class.java)
        assertThat(limits.maxFindingsPerRun).isEqualTo(500)
        assertThat(limits.directModes).containsExactlyInAnyOrder("security", "security-extended", "visual", "pqc", "source")
        assertThat(limits.sources).contains("SOURCE_CODE", "WEB_SECURITY")
        assertThat(status { http.toBlocking().retrieve(HttpRequest.GET<Any>("/api/integrations/v1/capabilities")) })
            .isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `vuln user without an accessible asset gets 404 and nothing is created`() {
        val host = host()
        assertThat(status { post(token(com.secman.domain.User.Role.VULN), body("https://$host/", 1)) }).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(count("SELECT COUNT(*) FROM asset WHERE name = ?", host)).isZero()

        // An existing asset outside the caller's scope is indistinguishable from a missing one.
        val hidden = host()
        asset(hidden)
        assertThat(status { post(token(com.secman.domain.User.Role.VULN), body("https://$hidden/", 1)) }).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(count("SELECT COUNT(*) FROM asset WHERE name = ?", hidden)).isEqualTo(1)
    }

    @Test
    fun `vuln user with an accessible asset is accepted`() {
        val group = group()
        val host = host()
        val assetId = asset(host, group)
        val ack = post(token(com.secman.domain.User.Role.VULN, group = group), body("https://$host/", 1))
        assertThat(ack.assetId).isEqualTo(assetId)
        assertThat(ack.assetCreated).isFalse()
    }

    @Test
    fun `two accessible matches conflict and awsAccountNumber narrows the match`() {
        val group = group()
        val host = host()
        asset(host, group, "111111111111")
        val second = asset(host, group, "222222222222")
        val vuln = token(com.secman.domain.User.Role.VULN, group = group)
        assertThat(status { post(vuln, body("https://$host/", 1)) }).isEqualTo(HttpStatus.CONFLICT)
        assertThat(post(vuln, body("https://$host/", 2, account = "222222222222")).assetId).isEqualTo(second)
    }

    @Test
    fun `invalid direct requests are rejected before anything is created`() {
        val token = admin
        val host = host()
        val invalid = listOf(
            body("https://$host/", 1, mode = "bogus"),
            body("https://user:pw@$host/", 1),
            body("https://$host/?q=1", 1),
            body("ftp://$host/", 1),
            body("https://$host/", 1, account = "12345"),
            body("https://$host/", 1, mode = "visual", pqc = pqc(host)),
            body("https://$host/", 1, pqc = pqc(host).copy(status = "UNKNOWN"))
        )
        invalid.forEach { assertThat(status { post(token, it) }).isEqualTo(HttpStatus.BAD_REQUEST) }
        assertThat(count("SELECT COUNT(*) FROM asset WHERE name = ?", host)).isZero()
    }

    @Test
    fun `privacy notifications need a login and the scanner service user`() {
        val ack = post(admin, body("https://${host()}/", 1))
        val request = IntegrationPrivacyNotificationRequest(
            ack.scannerId, ack.subjectId, listOf("privacy@example.test"), null, "COMPLETE",
            PrivacyInventorySummary(1, mapOf("contact" to 1), false, false, false),
            listOf(PrivacyTraceLocation("src/app.py", 3, "PDP-CONTACT", "contact", "low")))
        fun send(token: String?) = http.toBlocking().exchange(
            HttpRequest.POST("/api/integrations/v1/privacy-notifications", request).apply { token?.let { bearerAuth(it) } },
            IntegrationPrivacyNotificationAck::class.java)

        assertThat(status { send(null) }).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(status { send(token(com.secman.domain.User.Role.VULN)) }).isIn(HttpStatus.FORBIDDEN, HttpStatus.NOT_FOUND)
    }

    @Test
    fun `disabled system scanner rejects direct runs and the regular runs path rejects system scanners`() {
        val token = admin
        val ack = post(token, body("https://${host()}/", 1))
        val regular = IntegrationRunRequest(ack.scannerId, ack.subjectId, "regular-${UUID.randomUUID()}", "SUCCESS", true, at(5), at(6))
        val submit = { http.toBlocking().exchange(HttpRequest.POST("/api/integrations/v1/runs", regular).bearerAuth(token), IntegrationRunAck::class.java) }
        assertThat(status { submit() }).isEqualTo(HttpStatus.FORBIDDEN)

        updateRow("UPDATE integration_scanner SET enabled = 0 WHERE id = ?", ack.scannerId)
        assertThat(status { post(token, body("https://${host()}/", 7)) }).isEqualTo(HttpStatus.FORBIDDEN)
        updateRow("UPDATE integration_scanner SET enabled = 1 WHERE id = ?", ack.scannerId)
    }

    @Test
    fun `pqc observation is stored, overwritten only by newer runs and ignored for failed runs`() {
        val token = admin
        val host = host()
        val first = post(token, body("https://$host/", 10, mode = "pqc", pqc = pqc(host, "CLASSICAL_ONLY")))
        // Reads one column of the single observation row for this endpoint, or null when absent.
        fun row(column: String): String? = transactions.executeRead<String?> { state ->
            state.connection.prepareStatement("SELECT $column FROM pqc_observation WHERE asset_id = ? AND host = ? AND port = 443").use {
                it.setLong(1, first.assetId); it.setString(2, host)
                it.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
            }
        }
        assertThat(row("status")).isEqualTo("CLASSICAL_ONLY")
        assertThat(row("certificate_quantum_vulnerable")).isIn("1", "true")

        // The other direct mode writes the same endpoint with an older snapshot: no overwrite.
        post(token, body("https://$host/", 5, mode = "security", pqc = pqc(host, "PQ_PREFERRED")))
        assertThat(row("status")).isEqualTo("CLASSICAL_ONLY")
        // A newer snapshot replaces it and keeps first_seen_at.
        val firstSeen = row("first_seen_at")
        post(token, body("https://$host/", 20, mode = "security", pqc = pqc(host, "PQ_PREFERRED")))
        assertThat(row("status")).isEqualTo("PQ_PREFERRED")
        assertThat(row("first_seen_at")).isEqualTo(firstSeen)
        // Failed runs never touch it.
        post(token, body("https://$host/", 30, mode = "pqc", status = "FAILED", pqc = pqc(host, "NO_TLS13")))
        assertThat(row("status")).isEqualTo("PQ_PREFERRED")
        assertThat(count("SELECT COUNT(*) FROM pqc_observation WHERE asset_id = ?", first.assetId)).isEqualTo(1)
    }

    @Test
    fun `pqc reads are scoped, bounded, filtered and escape wildcards`() {
        val group = group()
        val visible = host()
        val hidden = host()
        val visibleId = asset(visible, group)
        val admin = admin
        post(admin, body("https://$visible/", 1, mode = "pqc", pqc = pqc(visible, "NO_TLS13")))
        post(admin, body("https://$hidden/", 1, mode = "pqc", pqc = pqc(hidden)))

        val member = token(com.secman.domain.User.Role.VULN, group = group)
        val page = observations(member)
        assertThat(page.content.map { it.host }).containsExactly(visible)
        assertThat(page.content.single().assetId).isEqualTo(visibleId)
        assertThat(page.totalElements).isEqualTo(1)
        val summary = http.toBlocking().retrieve(HttpRequest.GET<Any>("/api/pqc/summary").bearerAuth(member), PqcSummaryDto::class.java)
        assertThat(summary.total).isEqualTo(1)
        assertThat(summary.byStatus["NO_TLS13"]).isEqualTo(1)
        assertThat(summary.quantumVulnerableCertificates).isEqualTo(1)

        val outsider = token(com.secman.domain.User.Role.VULN)
        assertThat(observations(outsider).content).isEmpty()
        assertThat(observations(token(com.secman.domain.User.Role.SECCHAMPION), "?search=${hidden.take(8)}").content.map { it.host }).contains(hidden)

        assertThat(observations(member, "?status=CLASSICAL_ONLY").content).isEmpty()
        assertThat(observations(member, "?status=NO_TLS13").content).hasSize(1)
        assertThat(observations(member, "?search=" + visible.take(6).uppercase()).content).hasSize(1)
        // Unescaped, "_" and "%" would match every host.
        assertThat(observations(admin, "?search=_").content).isEmpty()
        assertThat(observations(admin, "?search=%25").content).isEmpty()

        listOf("?size=0", "?size=101", "?page=-1", "?status=BOGUS", "?search=" + "a".repeat(201)).forEach {
            assertThat(status { observations(member, it) }).isEqualTo(HttpStatus.BAD_REQUEST)
        }
        val plain = token()
        assertThat(status { observations(plain) }).isEqualTo(HttpStatus.FORBIDDEN)
    }

    private fun column(assetId: Long, name: String): String? = transactions.executeRead<String?> { state ->
        state.connection.prepareStatement("SELECT $name FROM pqc_observation WHERE asset_id = ?").use {
            it.setLong(1, assetId)
            it.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
        }
    }

    @Test
    fun `a conclusive pqc-only run counts as an observation of the server`() {
        val token = admin
        val host = host()
        val ack = post(token, body("https://$host/", 1, mode = "pqc", pqc = pqc(host)))
        assertThat(assets.findById(ack.assetId).get().verifiedObservedAt).isNotNull()

        val silent = host()
        val inconclusive = post(token, body("https://$silent/", 1, mode = "pqc", pqc = pqc(silent, "INCONCLUSIVE")))
        val partial = host()
        val failed = post(token, body("https://$partial/", 1, mode = "pqc", status = "PARTIAL", pqc = pqc(partial)))
            .let { it.assetId }
        assertThat(assets.findById(inconclusive.assetId).get().verifiedObservedAt).isNull()
        assertThat(assets.findById(failed).get().verifiedObservedAt).isNull()
    }

    @Test
    fun `a run without certificate data keeps the stored certificate`() {
        val token = admin
        val host = host()
        val ack = post(token, body("https://$host/", 1, pqc = pqc(host)))
        post(token, body("https://$host/", 2, mode = "pqc", pqc = pqc(host, "PQ_PREFERRED").copy(
            certificateKey = null, certificateSignature = null, certificateQuantumVulnerable = null)))
        assertThat(column(ack.assetId, "status")).isEqualTo("PQ_PREFERRED")
        assertThat(column(ack.assetId, "certificate_key")).isEqualTo("RSA-2048")
        assertThat(column(ack.assetId, "certificate_signature")).isEqualTo("sha256WithRSAEncryption")
        assertThat(column(ack.assetId, "certificate_quantum_vulnerable")).isIn("1", "true")
    }

    @Test
    fun `an inconclusive probe never replaces a conclusive result`() {
        val token = admin
        val host = host()
        val ack = post(token, body("https://$host/", 1, mode = "pqc", pqc = pqc(host)))
        val observed = column(ack.assetId, "observed_at")
        post(token, body("https://$host/", 2, mode = "pqc", pqc = pqc(host, "INCONCLUSIVE")))
        assertThat(column(ack.assetId, "status")).isEqualTo("CLASSICAL_ONLY")
        assertThat(column(ack.assetId, "observed_at")).isEqualTo(observed)
    }

    @Test
    fun `owner is set on creation and over the placeholder only, by admins only`() {
        val token = admin
        fun owner(id: Long) = assets.findById(id).get().owner
        fun run(token: String, host: String, minute: Long, owner: String?) =
            post(token, body("https://$host/", minute).copy(owner = owner))
        val created = host()
        assertThat(owner(run(token, created, 1, "platform-team@example.org").assetId)).isEqualTo("platform-team@example.org")
        assertThat(owner(run(token, created, 2, "other@example.org").assetId)).isEqualTo("platform-team@example.org")

        val group = group()
        val placeholder = host()
        val id = assets.save(TestDataFactory.createAsset(placeholder, owner = "CLI-IMPORT").apply { workgroups.add(group) }).id!!
        run(token(com.secman.domain.User.Role.VULN, group = group), placeholder, 1, "vuln@example.org")
        assertThat(owner(id)).isEqualTo("CLI-IMPORT")
        run(token, placeholder, 2, "team@example.org")
        assertThat(owner(id)).isEqualTo("team@example.org")

        listOf("a".repeat(256), "line\nbreak").forEach {
            assertThat(status { run(token, host(), 1, it) }).isEqualTo(HttpStatus.BAD_REQUEST)
        }
    }

    private fun pqcAssets(token: String, query: String = ""): PqcAssetPage = http.toBlocking().retrieve(
        HttpRequest.GET<Any>("/api/pqc/assets$query").bearerAuth(token), PqcAssetPage::class.java)

    @Test
    fun `asset verdict is the worst endpoint, scoped, filtered, paged and exportable`() {
        val group = group()
        val marker = "v" + UUID.randomUUID().toString().take(8)
        fun endpoint(name: String, port: Int, status: String, minute: Long) =
            post(admin, body("https://$name/", minute, mode = "pqc",
                pqc = pqc(name, status).copy(endpoint = "https://$name:$port/")))
        val mixed = "$marker-a.example.test"
        val ready = "$marker-b.example.test"
        val hidden = "$marker-c.example.test"
        asset(mixed, group)
        asset(ready, group)
        endpoint(mixed, 443, "PQ_PREFERRED", 1)
        endpoint(mixed, 8443, "PQ_SUPPORTED", 2)
        endpoint(mixed, 9443, "INCONCLUSIVE", 3)
        endpoint(ready, 443, "PQ_PREFERRED", 1)
        endpoint(hidden, 443, "NO_TLS13", 1)

        val member = token(com.secman.domain.User.Role.VULN, group = group)
        val page = pqcAssets(member)
        assertThat(page.content.map { it.assetName to it.verdict }).containsExactly(mixed to "PARTIAL", ready to "READY")
        assertThat(page.content.first().endpointCount).isEqualTo(3)
        assertThat(page.content.first().affectedEndpointCount).isEqualTo(1)
        assertThat(page.content.first().current).isTrue()
        assertThat(pqcAssets(member, "?verdict=READY").content.map { it.assetName }).containsExactly(ready)
        assertThat(pqcAssets(member, "?size=1&page=1").content.map { it.assetName }).containsExactly(ready)
        assertThat(pqcAssets(admin, "?search=${marker.uppercase()}").content.map { it.assetName })
            .containsExactly(hidden, mixed, ready)
        val summary = http.toBlocking().retrieve(HttpRequest.GET<Any>("/api/pqc/summary").bearerAuth(member), PqcSummaryDto::class.java)
        assertThat(summary.assetsByVerdict).containsEntry("PARTIAL", 1L).containsEntry("READY", 1L).containsEntry("NOT_READY", 0L)

        val xlsx = http.toBlocking().retrieve(HttpRequest.GET<Any>("/api/pqc/assets/export?verdict=READY").bearerAuth(member), ByteArray::class.java)
        assertThat(xlsx.take(2)).containsExactly('P'.code.toByte(), 'K'.code.toByte())
        assertThat(status { pqcAssets(member, "?verdict=BOGUS") }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { pqcAssets(token()) }).isEqualTo(HttpStatus.FORBIDDEN)
    }

    private fun preview(token: String, address: String): PqcSendResponse = http.toBlocking().retrieve(
        HttpRequest.POST("/api/pqc/notifications/send", PqcSendRequest(onlyEmail = address)).bearerAuth(token),
        PqcSendResponse::class.java)

    @Test
    fun `preview is admin only, lists the owner's affected assets and skips mailed ones`() {
        val token = admin
        val name = "owner-" + UUID.randomUUID().toString().take(8)
        val address = "$name@example.test"
        users.save(TestDataFactory.createUserWithRoles(name, address, com.secman.domain.User.Role.USER))
        val host = host()
        val ack = post(token, body("https://$host/", 1, mode = "pqc", pqc = pqc(host)).copy(owner = address))

        assertThat(preview(token, address).recipients.single().assetCount).isEqualTo(1)
        assertThat(status { preview(token(com.secman.domain.User.Role.VULN), address) }).isEqualTo(HttpStatus.FORBIDDEN)

        notifications.save(NotificationLog(assetId = ack.assetId, assetName = host, ownerEmail = address,
            notificationType = NotificationType.PQC_STATUS, status = "SENT"))
        assertThat(preview(token, address).recipients).isEmpty()
    }

    @Test
    fun `a blank recipient filter is a bad request`() {
        val token = admin
        // Raw JSON: the client's serializer would leave an empty string out of a DTO.
        listOf("", "  ").forEach {
            val request = HttpRequest.POST("/api/pqc/notifications/send", """{"onlyEmail":"$it"}""").bearerAuth(token)
            assertThat(status { http.toBlocking().retrieve(request) }).isEqualTo(HttpStatus.BAD_REQUEST)
        }
    }

    @Test
    fun `deleting an asset removes its pqc rows and leaves other assets alone`() {
        val token = admin
        val gone = host()
        val kept = host()
        val goneAck = post(token, body("https://$gone/", 1, mode = "pqc", pqc = pqc(gone)))
        val keptAck = post(token, body("https://$kept/", 1, mode = "pqc", pqc = pqc(kept)))
        assertThat(count("SELECT COUNT(*) FROM pqc_observation WHERE asset_id = ?", goneAck.assetId)).isEqualTo(1)

        transactions.executeWrite<Any?> { deletion.deleteAsset(goneAck.assetId, "test-admin", true) }

        assertThat(count("SELECT COUNT(*) FROM pqc_observation WHERE asset_id = ?", goneAck.assetId)).isZero()
        assertThat(count("SELECT COUNT(*) FROM pqc_observation WHERE asset_id = ?", keptAck.assetId)).isEqualTo(1)
    }

    @Test
    fun `deleting an asset removes all its integration rows and keeps scanner and other assets`() {
        val token = admin
        val gone = host()
        val kept = host()
        fun full(host: String) = body("https://$host/", 1, pqc = pqc(host)).copy(
            findings = listOf(IntegrationFindingInput("f-$host", severity = "HIGH", title = "Finding",
                attachments = listOf(IntegrationAttachmentInput("evidence.txt", "text/plain", "ZXZpZGVuY2U=")))),
            inventory = WebInventoryInput(true,
                WebExposureInput("https://$host/", "https://$host/", "REACHABLE", 200, 0, "local"),
                listOf(WebComponentInput("nginx", "WEB_SERVER", "nginx", "1.0", 0.9, "HTTP_HEADER", "Server: nginx"))))
        val goneAck = post(token, full(gone))
        val keptAck = post(token, full(kept))
        val tables = listOf("integration_subject", "integration_run", "integration_finding", "web_exposure", "web_component")
        fun rows(table: String, assetId: Long) = when (table) {
            "integration_subject" -> count("SELECT COUNT(*) FROM integration_subject WHERE asset_id = ?", assetId)
            else -> count("SELECT COUNT(*) FROM $table t JOIN integration_subject s ON s.id = t.subject_id WHERE s.asset_id = ?", assetId)
        }
        fun attachments(subjectId: Long) = count("SELECT COUNT(*) FROM integration_attachment a JOIN integration_run r ON r.id = a.run_id WHERE r.subject_id = ?", subjectId)
        tables.forEach { assertThat(rows(it, goneAck.assetId)).describedAs(it).isEqualTo(1) }
        assertThat(attachments(goneAck.subjectId)).isEqualTo(1)

        transactions.executeWrite<Any?> { deletion.deleteAsset(goneAck.assetId, "test-admin", true) }

        tables.forEach { assertThat(rows(it, goneAck.assetId)).describedAs(it).isZero() }
        assertThat(attachments(goneAck.subjectId)).isZero()
        assertThat(count("SELECT COUNT(*) FROM pqc_observation WHERE asset_id = ?", goneAck.assetId)).isZero()
        assertThat(count("SELECT COUNT(*) FROM integration_scanner WHERE id = ?", goneAck.scannerId)).isEqualTo(1)
        tables.forEach { assertThat(rows(it, keptAck.assetId)).describedAs(it).isEqualTo(1) }
        assertThat(attachments(keptAck.subjectId)).isEqualTo(1)
        assertThat(count("SELECT COUNT(*) FROM pqc_observation WHERE asset_id = ?", keptAck.assetId)).isEqualTo(1)
    }
}

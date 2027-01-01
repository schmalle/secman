package com.secman.service

import com.secman.domain.*
import com.secman.dto.*
import com.secman.repository.AssetRepository
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestDataFactory
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import jakarta.transaction.Transactional
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Run only against an explicitly confirmed disposable TEST_DB_* database. */
@MicronautTest(environments = ["test"], transactional = false)
class IntegrationPersistenceTest : BaseIntegrationTest() {
    @Inject lateinit var users: UserRepository
    @Inject lateinit var assets: AssetRepository
    @Inject lateinit var vulnerabilities: com.secman.repository.VulnerabilityRepository
    @Inject lateinit var admin: IntegrationAdminService
    @Inject lateinit var scans: IntegrationScanService
    @Inject lateinit var reads: IntegrationReadService
    @Inject lateinit var cleanup: IntegrationPersistenceCleanup
    private lateinit var user: User
    private lateinit var asset: Asset
    private lateinit var auth: Authentication
    private var scannerId = 0L
    private var subjectId = 0L
    private val time = Instant.now().minusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)

    @BeforeEach
    fun seed() {
        val suffix = UUID.randomUUID().toString()
        user = users.save(TestDataFactory.createAdminUser("integration-$suffix", "$suffix@example.test"))
        auth = Authentication.build(user.username, listOf("ADMIN", "USER"))
        asset = assets.save(TestDataFactory.createAsset(name = "integration-$suffix", owner = user.username).apply {
            cloudAccountId = "111122223333"
        })
        scannerId = admin.saveScanner(null, IntegrationScannerRequest("Integration persistence test", "WEB_SECURITY", user.id!!), auth).id
        subjectId = admin.bind(scannerId, IntegrationSubjectRequest(assetId = asset.id), auth)
    }

    @AfterEach
    fun removeFixture() {
        if (scannerId != 0L) cleanup.remove(scannerId, asset.id!!, user.id!!)
    }

    private fun body(index: Long, findings: List<IntegrationFindingInput> = emptyList(), status: String = "SUCCESS", complete: Boolean = true) =
        IntegrationRunRequest(scannerId, subjectId, "run-$index", status, complete, time.plusSeconds(index), time.plusSeconds(index), findings = findings)
    private fun evidence(id: String = "stable") = IntegrationFindingInput(id, severity = "HIGH", title = "Original title", evidence = "Retained evidence",
        attachments = listOf(IntegrationAttachmentInput("evidence.txt", "text/plain", "ZXZpZGVuY2U=")))

    @Test
    fun `stale history remains authorized without entering current inventory`() {
        val accepted = scans.submit(body(1, listOf(evidence())), auth)
        asset.verifiedObservedAt = java.time.LocalDateTime.now().minusDays(10)
        assets.update(asset)
        val finding = reads.findings(0, 100, IntegrationFindingFilter(scannerId = scannerId, includeHistorical = true), auth).content.single()
        assertThat(reads.findings(0, 100, IntegrationFindingFilter(scannerId = scannerId), auth).content).isEmpty()
        assertThat(reads.run(accepted.id, auth).run.id).isEqualTo(accepted.id)
        assertThat(reads.finding(finding.id, auth).id).isEqualTo(finding.id)
        assertThat(reads.subject(subjectId, auth).id).isEqualTo(subjectId)
        val outsider = Authentication.build("unassigned-user", listOf("USER"), mapOf("userId" to Long.MAX_VALUE))
        assertThatThrownBy { reads.run(accepted.id, outsider) }.isInstanceOf(HttpStatusException::class.java)
        assertThat(reads.findings(0, 100, IntegrationFindingFilter(includeHistorical = true), outsider).content).isEmpty()
    }

    @Test
    fun `a retired source cannot be registered`() {
        val request = IntegrationScannerRequest("Retired source", "GITHUB_AI", user.id!!)
        assertThatThrownBy { admin.saveScanner(null, request, auth) }.isInstanceOf(HttpStatusException::class.java)
    }

    @Test
    fun `a stored scanner of a retired source can be disabled and its findings filtered`() {
        cleanup.storeSource(scannerId, "GITHUB_AI")
        scans.submit(body(1, listOf(evidence())), auth)
        assertThat(reads.findings(0, 100, IntegrationFindingFilter(scannerId = scannerId, source = "GITHUB_AI"), auth).content)
            .hasSize(1)

        val request = IntegrationScannerRequest("Renamed", "GITHUB_AI", user.id!!, enabled = false)
        val saved = admin.saveScanner(scannerId, request, auth)
        assertThat(saved.name).isEqualTo("Renamed")
        assertThat(saved.enabled).isFalse()
    }

    @Test
    fun `subject discovery exposes the AWS account identity used by scanner CSV imports`() {
        assertThat(reads.subjects(scannerId, 0, 100, auth).content.single().cloudAccountId)
            .isEqualTo("111122223333")
    }

    @Test
    fun `global roles page subjects and runs without an ID list while other users stay scoped`() {
        scans.submit(body(1), auth)
        val champion = Authentication.build("champion-${UUID.randomUUID()}", listOf("SECCHAMPION", "USER"))
        assertThat(reads.subjects(scannerId, 0, 100, champion).content.map { it.id }).contains(subjectId)
        assertThat(reads.runs(0, 100, IntegrationRunFilter(scannerId), champion).content).hasSize(1)

        val outsider = Authentication.build("unassigned-user", listOf("USER"), mapOf("userId" to Long.MAX_VALUE))
        val none = reads.subjects(scannerId, 0, 100, outsider)
        assertThat(none.content).isEmpty()
        assertThat(none.totalElements).isZero()
        assertThat(reads.runs(0, 100, IntegrationRunFilter(scannerId), outsider).content).isEmpty()
        assertThatThrownBy { reads.subject(subjectId, outsider) }.isInstanceOf(HttpStatusException::class.java)
    }

    @Test
    fun `pages repeat their index as page and capabilities mirror the enforced limits`() {
        val page = reads.subjects(scannerId, 0, 100, auth)
        assertThat(page.page).isEqualTo(page.number)
        val limits = reads.capabilities()
        assertThat(limits.maxFindingsPerRun).isEqualTo(IntegrationRunValidator.MAX_FINDINGS)
        assertThat(limits.maxComponentsPerRun).isEqualTo(IntegrationRunValidator.MAX_COMPONENTS)
        assertThat(limits.maxPageSize).isEqualTo(100)
        assertThat(limits.directModes).containsExactlyInAnyOrderElementsOf(IntegrationDirectRunService.MODES.keys)
        assertThat(limits.sources).containsExactlyInAnyOrderElementsOf(IntegrationRunValidator.SOURCES)
        val tooMany = (1..IntegrationRunValidator.MAX_FINDINGS + 1).map { IntegrationFindingInput("f$it", severity = "LOW", title = "t") }
        assertThatThrownBy { scans.submit(body(9, tooMany), auth) }.isInstanceOf(HttpStatusException::class.java)
    }

    @Test
    fun `atomic snapshots replay resolve reopen and retain historic evidence`() {
        val first = scans.submit(body(1, listOf(evidence())), auth)
        assertThat(scans.submit(body(1, listOf(evidence())), auth).replayed).isTrue()
        val original = reads.findings(0, 100, IntegrationFindingFilter(scannerId = scannerId), auth).content.single()
        scans.submit(body(2, status = "PARTIAL"), auth)
        assertThat(reads.finding(original.id, auth).state).isEqualTo("OPEN")
        assertThat(scans.submit(body(3), auth).resolved).isEqualTo(1)
        assertThat(reads.finding(original.id, auth).vulnerabilityId).isNull()
        scans.submit(body(4, listOf(evidence().copy(severity = "INFO", title = "Renamed"))), auth)
        val reopened = reads.finding(original.id, auth)
        assertThat(reopened.firstSeenAt).isEqualTo(original.firstSeenAt)
        assertThat(reopened.severity).isEqualTo("INFO")
        assertThat(reopened.vulnerabilityId).isNotEqualTo(original.vulnerabilityId)
        val historic = reads.run(first.id, auth)
        assertThat(historic.findings.single().title).isEqualTo("Original title")
        val attachment = historic.attachments.single()
        assertThat(reads.attachment(attachment.findingId, attachment.id, auth).content).isEqualTo("evidence".toByteArray())
        assertThat(reads.summary(auth).openFindings).isGreaterThanOrEqualTo(1)
        assertThat(reads.globalSummary().totalSubjects).isGreaterThanOrEqualTo(1)
    }

    @Test
    fun `invalid snapshot and replay conflict do not change prior persisted findings`() {
        scans.submit(body(1, listOf(evidence())), auth)
        assertThatThrownBy { scans.submit(body(2, listOf(evidence().copy(attachments = listOf(
            IntegrationAttachmentInput("bad.png", "image/png", "YQ=="))))), auth) }.isInstanceOf(HttpStatusException::class.java)
        assertThatThrownBy { scans.submit(body(1), auth) }.isInstanceOf(HttpStatusException::class.java)
        val findings = reads.findings(0, 100, IntegrationFindingFilter(scannerId = scannerId), auth)
        assertThat(findings.content.single().state).isEqualTo("OPEN")
        assertThat(reads.runs(0, 100, IntegrationRunFilter(scannerId, subjectId), auth).totalElements).isEqualTo(1)
    }

    @Test
    fun `web inventory is queryable scoped and retained with its historical run`() {
        val component = WebComponentInput(
            "web_server:abc", "WEB_SERVER", "nginx", "1.25.4", 0.9,
            "HTTP_HEADER", "Server header matched nginx"
        )
        val inventory = WebInventoryInput(
            true,
            WebExposureInput(
                "https://example.test/", "https://example.test/", "REACHABLE",
                200, 0, "secman-web-check"
            ),
            listOf(component)
        )

        val accepted = scans.submit(body(1).copy(inventory = inventory), auth)

        assertThat(reads.webExposureSummary(auth).reachableAssets).isGreaterThanOrEqualTo(1)
        assertThat(reads.webExposures(0, 100, WebExposureFilter("REACHABLE"), auth).content)
            .anyMatch { it.assetId == asset.id && it.httpStatus == 200 }
        assertThat(reads.webComponents(0, 100, WebComponentFilter(search = "nginx"), auth).content)
            .anyMatch { it.assetId == asset.id && it.componentKey == component.componentKey }
        assertThat(reads.run(accepted.id, auth).inventory?.components?.single()?.name).isEqualTo("nginx")

        scans.submit(body(2).copy(inventory = inventory.copy(components = emptyList())), auth)
        assertThat(reads.webComponents(
            0, 100, WebComponentFilter(state = "RESOLVED", search = "nginx"), auth
        ).content).anyMatch { it.assetId == asset.id && it.state == "RESOLVED" }
    }

    @Test
    fun `account and domain current queries retain other sources and older open scanner observations`() {
        vulnerabilities.save(Vulnerability(asset = asset, vulnerabilityId = "MANUAL-OBSERVATION", source = "CLI_MANUAL",
            cvssSeverity = "High", scanTimestamp = java.time.LocalDateTime.now()))
        scans.submit(body(1, listOf(evidence("first"))), auth)
        scans.submit(body(2, listOf(evidence("second")), status = "PARTIAL"), auth)
        val current = vulnerabilities.findLatestVulnerabilitiesForAssetIds(setOf(asset.id!!))
        assertThat(current).hasSize(3)
        assertThat(current.map { it.vulnerabilityId }).contains("MANUAL-OBSERVATION")
        val counts = vulnerabilities.countLatestVulnerabilitiesBySeverityForAssetIds(setOf(asset.id!!))
        assertThat(counts.single().totalCount).isEqualTo(java.math.BigInteger.valueOf(3))
    }

    @Test
    fun `concurrent identical submissions commit once and replay once`() {
        val gate = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val request = body(1, listOf(evidence()))
            val futures = (1..2).map { executor.submit<IntegrationRunAck> { gate.await(); scans.submit(request, auth) } }
            gate.countDown()
            val results = futures.map { it.get(30, TimeUnit.SECONDS) }
            assertThat(results.map { it.id }.toSet()).hasSize(1)
            assertThat(results.count { it.replayed }).isEqualTo(1)
            assertThat(reads.runs(0, 100, IntegrationRunFilter(scannerId, subjectId), auth).totalElements).isEqualTo(1)
            assertThat(reads.findings(0, 100, IntegrationFindingFilter(scannerId = scannerId), auth).totalElements).isEqualTo(1)
        } finally { executor.shutdownNow() }
    }

    @Test
    fun `all detail and attachment reads enforce asset scope`() {
        val accepted = scans.submit(body(1, listOf(evidence())), auth)
        val finding = reads.findings(0, 100, IntegrationFindingFilter(scannerId = scannerId), auth).content.single()
        val stranger = Authentication.build("unmapped-" + UUID.randomUUID(), listOf("USER"),
            mapOf("userId" to -1L, "email" to "unmapped@example.test"))
        assertThat(reads.findings(0, 100, IntegrationFindingFilter(), stranger).content).isEmpty()
        assertThatThrownBy { reads.finding(finding.id, stranger) }.isInstanceOf(HttpStatusException::class.java)
        assertThatThrownBy { reads.run(accepted.id, stranger) }.isInstanceOf(HttpStatusException::class.java)
        assertThatThrownBy { reads.attachment(finding.id, finding.attachments.single().id, stranger) }.isInstanceOf(HttpStatusException::class.java)
    }
}

@Singleton
open class IntegrationPersistenceCleanup(private val em: EntityManager) {
    /** Puts a source on a stored scanner that the service no longer lets anyone register. */
    @Transactional
    open fun storeSource(scannerId: Long, source: String) {
        em.find(IntegrationScanner::class.java, scannerId).source = source
    }

    @Transactional
    open fun remove(scannerId: Long, assetId: Long, userId: Long) {
        em.createQuery("DELETE FROM WebComponent x WHERE x.subjectId IN (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = :scanner)")
            .setParameter("scanner", scannerId).executeUpdate()
        em.createQuery("DELETE FROM WebExposure x WHERE x.subjectId IN (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = :scanner)")
            .setParameter("scanner", scannerId).executeUpdate()
        em.createQuery("DELETE FROM IntegrationAttachment a WHERE a.runId IN (SELECT r.id FROM IntegrationRun r WHERE r.scannerId = :scanner)")
            .setParameter("scanner", scannerId).executeUpdate()
        em.createQuery("DELETE FROM IntegrationFinding f WHERE f.subjectId IN (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = :scanner)")
            .setParameter("scanner", scannerId).executeUpdate()
        em.createQuery("DELETE FROM IntegrationRun r WHERE r.scannerId = :scanner").setParameter("scanner", scannerId).executeUpdate()
        em.createQuery("DELETE FROM IntegrationSubject s WHERE s.scannerId = :scanner").setParameter("scanner", scannerId).executeUpdate()
        em.createQuery("DELETE FROM IntegrationScanner s WHERE s.id = :scanner").setParameter("scanner", scannerId).executeUpdate()
        em.createQuery("DELETE FROM Vulnerability v WHERE v.asset.id = :asset").setParameter("asset", assetId).executeUpdate()
        em.remove(em.find(Asset::class.java, assetId))
        em.remove(em.find(User::class.java, userId))
    }
}

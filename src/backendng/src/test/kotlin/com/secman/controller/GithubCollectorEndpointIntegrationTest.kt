package com.secman.controller

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.User
import com.secman.dto.IntegrationScannerRequest
import com.secman.repository.GithubRepositoryRepository
import com.secman.repository.UserRepository
import com.secman.service.ContractFiles
import com.secman.service.IntegrationAdminService
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import jakarta.transaction.Transactional
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.time.Instant

/**
 * `POST /api/integrations/v1/dependabot-snapshots` through the real filter chain, security rules and byte binding:
 * the canonical fixture, a byte-identical replay, a two-page run with removal scoped to the run's owner logins and to
 * the collector's own rows, the 401/403/413/422 answers and the ADMIN listing. GitHub is never contacted. Needs the
 * disposable MariaDB of `./scripts/runbackendtests.sh`.
 */
@MicronautTest(environments = ["test"], transactional = false)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GithubCollectorEndpointIntegrationTest : BaseIntegrationTest() {

    @Inject @field:Client("/") lateinit var client: HttpClient
    @Inject lateinit var users: UserRepository
    @Inject lateinit var admin: IntegrationAdminService
    @Inject lateinit var repositories: GithubRepositoryRepository
    @Inject lateinit var cleanup: GithubCollectorCleanup

    private val mapper = ObjectMapper()
    private val instance = "ghe.corp.example.com"
    private val fixture = String(Files.readAllBytes(ContractFiles.locate("dependabot-snapshot-v1.json")))
    private lateinit var service: User
    private lateinit var other: User
    private lateinit var root: User
    private var scannerId = 0L
    private var webScannerId = 0L
    private val suffix = System.nanoTime()
    private val collectedAt = "2026-12-19T05:40:00Z"

    @BeforeEach
    fun setUp() {
        service = users.save(TestDataFactory.createRegularUser("gcol-svc-$suffix", "gcol-svc-$suffix@test.com"))
        other = users.save(TestDataFactory.createRegularUser("gcol-other-$suffix", "gcol-other-$suffix@test.com"))
        root = users.save(TestDataFactory.createAdminUser("gcol-admin-$suffix", "gcol-admin-$suffix@test.com"))
        val auth = Authentication.build(root.username, listOf("ADMIN"))
        scannerId = admin.saveScanner(null, IntegrationScannerRequest("collector $suffix", "DEPENDABOT_COLLECTOR", service.id!!, 24, true, instance), auth).id
        webScannerId = admin.saveScanner(null, IntegrationScannerRequest("web $suffix", "WEB_SECURITY", service.id!!), auth).id
    }

    @AfterEach
    fun tearDown() {
        cleanup.remove(listOf(scannerId, webScannerId), listOf(service.id!!, other.id!!, root.id!!))
    }

    private fun body(scanner: Long = scannerId, at: String = collectedAt, complete: Boolean = true, repos: List<Map<String, Any?>>? = null, instanceName: String = instance): ByteArray {
        val tree = mapper.readTree(fixture) as com.fasterxml.jackson.databind.node.ObjectNode
        tree.put("scannerId", scanner).put("collectedAt", at).put("complete", complete).put("instance", instanceName)
        if (repos != null) tree.set<com.fasterxml.jackson.databind.JsonNode>("repositories", mapper.valueToTree(repos))
        return mapper.writeValueAsBytes(tree)
    }

    private fun repo(id: Long, owner: String, name: String, status: String = "DISABLED"): Map<String, Any?> = mapOf(
        "githubRepoId" to id, "fullName" to "$owner/$name", "archived" to false, "visibility" to "private", "defaultBranch" to "main",
        "pushedAt" to null, "alertsStatus" to status, "counts" to mapOf("critical" to 0, "high" to 0, "medium" to 0, "low" to 0),
        "alerts" to emptyList<Any>(), "ownerEvidence" to null
    )

    private fun post(bytes: ByteArray, username: String = service.username): Pair<HttpStatus, Map<*, *>?> {
        val token = TestAuthHelper.getAuthToken(client, username)
        val request = HttpRequest.POST("/api/integrations/v1/dependabot-snapshots", bytes).contentType(MediaType.APPLICATION_JSON_TYPE).bearerAuth(token)
        return try {
            val response = client.toBlocking().exchange(request, Map::class.java)
            response.status to response.body()
        } catch (e: HttpClientResponseException) {
            e.status to null
        }
    }

    @Test
    fun `the canonical fixture is stored as COLLECTOR rows and the ack has the documented shape`() {
        val (status, ack) = post(body())

        assertThat(status).isEqualTo(HttpStatus.OK)
        assertThat(ack!!["scannerId"]).isEqualTo(scannerId.toInt())
        assertThat(ack["accepted"]).isEqualTo(2)
        assertThat(ack["duplicates"]).isEqualTo(0)
        assertThat(ack["removed"]).isEqualTo(0)
        assertThat(ack["runId"]).isNotNull()
        val payments = repositories.findByGithubInstanceAndGithubRepoId(instance, 4711).get()
        assertThat(payments.source).isEqualTo("COLLECTOR")
        assertThat(payments.collectorScannerId).isEqualTo(scannerId)
        assertThat(listOf(payments.criticalCount, payments.highCount, payments.mediumCount, payments.lowCount)).containsExactly(1, 2, 1, 1)
        assertThat(payments.alertsStatus).isEqualTo("OK")
        assertThat(repositories.findByGithubInstanceAndGithubRepoId(instance, 4712).get().alertsStatus).isEqualTo("DISABLED")
    }

    @Test
    fun `a byte-identical replay is a duplicate and creates no second run or snapshot`() {
        val first = post(body()).second!!
        val replay = post(body()).second!!

        assertThat(replay["accepted"]).isEqualTo(0)
        assertThat(replay["duplicates"]).isEqualTo(2)
        assertThat(replay["runId"]).isEqualTo(first["runId"])
        assertThat(cleanup.snapshotCount(scannerId)).isEqualTo(1L)
    }

    @Test
    fun `a two-page run shares one run and only the complete final page removes unreported repositories of the reported owners`() {
        post(body(at = "2026-12-18T05:00:00Z", repos = listOf(repo(1, "platform", "a"), repo(2, "platform", "gone"), repo(3, "data", "keep"))))

        val page1 = post(body(repos = listOf(repo(1, "platform", "a")), complete = false)).second!!
        assertThat(page1["removed"]).isEqualTo(0)
        val page2 = post(body(repos = listOf(repo(4, "platform", "b")), complete = true)).second!!

        assertThat(page2["runId"]).isEqualTo(page1["runId"])
        assertThat(page2["removed"]).isEqualTo(1)
        assertThat(repositories.findByGithubInstanceAndGithubRepoId(instance, 2).get().removedAt).isNotNull()
        assertThat(repositories.findByGithubInstanceAndGithubRepoId(instance, 1).get().removedAt).isNull()
        assertThat(repositories.findByGithubInstanceAndGithubRepoId(instance, 3).get().removedAt).describedAs("owner login data was not in this run").isNull()
    }

    @Test
    fun `repositories written by the App import are never removed by a collector run`() {
        cleanup.insertAppRepo(instance, 77, "platform", "app-written")

        post(body(repos = listOf(repo(1, "platform", "a")), complete = true))

        assertThat(repositories.findByGithubInstanceAndGithubRepoId(instance, 77).get().removedAt).isNull()
    }

    @Test
    fun `an older snapshot never overwrites newer data`() {
        post(body(at = "2026-12-19T05:40:00Z", repos = listOf(repo(1, "platform", "a", "OK").plus("counts" to mapOf("critical" to 5, "high" to 0, "medium" to 0, "low" to 0)))))

        val older = post(body(at = "2026-12-01T05:40:00Z", repos = listOf(repo(1, "platform", "a", "DISABLED")), complete = false)).second!!

        assertThat(older["duplicates"]).isEqualTo(1)
        assertThat(repositories.findByGithubInstanceAndGithubRepoId(instance, 1).get().criticalCount).isEqualTo(5)
    }

    @Test
    fun `only the assigned service user may submit, an ADMIN without the assignment and a wrong scanner kind get 403`() {
        assertThat(post(body(), other.username).first).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(post(body(), root.username).first).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(post(body(scanner = webScannerId)).first).isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `an anonymous call is 401`() {
        val request = HttpRequest.POST("/api/integrations/v1/dependabot-snapshots", body()).contentType(MediaType.APPLICATION_JSON_TYPE)
        val status = try { client.toBlocking().exchange(request, Map::class.java).status } catch (e: HttpClientResponseException) { e.status }

        assertThat(status).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `another instance, 501 repositories and unreadable JSON are 422, a body over 5 MiB is 413`() {
        assertThat(post(body(instanceName = "github.com")).first).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
        assertThat(post(body(repos = (1..501L).map { repo(it, "platform", "r$it") })).first).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
        assertThat(post("{broken".toByteArray()).first).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
        assertThat(post(ByteArray(5 * 1024 * 1024 + 1) { 0x20 }).first).isEqualTo(HttpStatus.REQUEST_ENTITY_TOO_LARGE)
    }

    @Test
    fun `the collector listing is ADMIN only and shows the last run`() {
        post(body())
        val adminToken = TestAuthHelper.getAuthToken(client, root.username)
        val listing = client.toBlocking().exchange(HttpRequest.GET<Any>("/api/integrations/v1/dependabot-collectors").bearerAuth(adminToken), List::class.java)

        assertThat(listing.status).isEqualTo(HttpStatus.OK)
        val mine = listing.body()!!.map { it as Map<*, *> }.single { it["scannerId"] == scannerId.toInt() }
        assertThat(mine["githubInstance"]).isEqualTo(instance)
        assertThat(mine["lastRunStatus"]).isEqualTo("SUCCESS")
        assertThat(mine["repositories"]).isEqualTo(2)
        val userToken = TestAuthHelper.getAuthToken(client, other.username)
        val denied = try {
            client.toBlocking().exchange(HttpRequest.GET<Any>("/api/integrations/v1/dependabot-collectors").bearerAuth(userToken), List::class.java).status
        } catch (e: HttpClientResponseException) { e.status }
        assertThat(denied).isEqualTo(HttpStatus.FORBIDDEN)
    }
}

/** Test-only fixture removal and reads that the application repositories do not offer. */
@Singleton
open class GithubCollectorCleanup(private val entityManager: EntityManager) {
    /** Removes everything one test created: repositories (and their children), reports, runs, scanners and users. */
    @Transactional
    open fun remove(scannerIds: List<Long>, userIds: List<Long>) {
        entityManager.createQuery("DELETE FROM GithubRepoDependabotAlert a WHERE a.githubRepositoryId IN (SELECT r.id FROM GithubRepository r WHERE r.collectorScannerId IN :scanners OR r.githubRepoId = 77)")
            .setParameter("scanners", scannerIds).executeUpdate()
        entityManager.createQuery("DELETE FROM GithubRepoFindingSnapshot a WHERE a.githubRepositoryId IN (SELECT r.id FROM GithubRepository r WHERE r.collectorScannerId IN :scanners OR r.githubRepoId = 77)")
            .setParameter("scanners", scannerIds).executeUpdate()
        entityManager.createQuery("DELETE FROM GithubRepoContact a WHERE a.githubRepositoryId IN (SELECT r.id FROM GithubRepository r WHERE r.collectorScannerId IN :scanners OR r.githubRepoId = 77)")
            .setParameter("scanners", scannerIds).executeUpdate()
        entityManager.createQuery("DELETE FROM GithubRepository r WHERE r.collectorScannerId IN :scanners OR r.githubRepoId = 77").setParameter("scanners", scannerIds).executeUpdate()
        entityManager.createQuery("DELETE FROM GithubCollectorReport r WHERE r.scannerId IN :scanners").setParameter("scanners", scannerIds).executeUpdate()
        entityManager.createQuery("DELETE FROM GithubImportRun r WHERE r.collectorScannerId IN :scanners").setParameter("scanners", scannerIds).executeUpdate()
        entityManager.createQuery("DELETE FROM IntegrationScanner s WHERE s.id IN :scanners").setParameter("scanners", scannerIds).executeUpdate()
        entityManager.createQuery("DELETE FROM User u WHERE u.id IN :u").setParameter("u", userIds).executeUpdate()
    }

    @Transactional
    open fun snapshotCount(scannerId: Long): Long = entityManager.createQuery(
        "SELECT COUNT(s) FROM GithubRepoFindingSnapshot s WHERE s.githubRepositoryId IN (SELECT r.id FROM GithubRepository r WHERE r.collectorScannerId = :s AND r.githubRepoId = 4711)", Long::class.javaObjectType
    ).setParameter("s", scannerId).singleResult

    /** A repository written by the App import, which a collector run must never remove. */
    @Transactional
    open fun insertApp(instance: String, repoId: Long, owner: String, name: String) {
        entityManager.persist(com.secman.domain.GithubRepository(
            githubRepoId = repoId, githubInstance = instance, name = name, owner = owner, fullName = "$owner/$name",
            lastSeenAt = Instant.parse("2026-12-01T00:00:00Z"), source = "APP"
        ))
    }

    fun insertAppRepo(instance: String, repoId: Long, owner: String, name: String) = insertApp(instance, repoId, owner, name)
}

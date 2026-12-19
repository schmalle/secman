package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.secman.domain.GithubImportRun
import com.secman.domain.IntegrationScanner
import com.secman.domain.User
import com.secman.dto.DependabotSnapshotRequest
import com.secman.repository.UserRepository
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Instant
import java.util.Optional

/** Authorization, limits, idempotent replay, run reuse and removal rules of the collector service (store mocked, no database). */
class GithubCollectorServiceTest {

    private val mapper = ObjectMapper().findAndRegisterModules().registerKotlinModule()
    private val store = mockk<GithubCollectorStore>(relaxed = true)
    private val owners = mockk<GithubCollectorOwners>(relaxed = true)
    private val users = mockk<UserRepository>()
    private val settings = GithubOwnerDiscoverySettings(true, "owner-email", "", 180, 3, "dependabot", 7, 180, 131072, 500)
    private val service = GithubCollectorService(store, DependabotSnapshotValidator(settings), owners, IntegrationAccessService(mockk(), users), mapper)
    private val collectedAt = Instant.parse("2026-12-19T05:40:00Z")
    private val fixtureBytes = Files.readAllBytes(ContractFiles.locate("dependabot-snapshot-v1.json"))
    private val collectorUser = user(7, "collector-svc")
    private val scanner = IntegrationScanner(id = 12, name = "ghe", source = "DEPENDABOT_COLLECTOR", serviceUserId = 7, githubInstance = "ghe.corp.example.com")
    private val run = GithubImportRun(id = 99)

    private fun user(id: Long, name: String) = mockk<User>().also { every { it.id } returns id; every { it.username } returns name }
    private fun auth(name: String, vararg roles: String) = Authentication.build(name, roles.toList())

    @BeforeEach
    fun setUp() {
        every { users.findByUsername("collector-svc") } returns Optional.of(collectorUser)
        every { users.findByUsername("admin") } returns Optional.of(user(1, "admin"))
        every { users.findByUsername("someone") } returns Optional.of(user(2, "someone"))
        every { store.scanner(12) } returns scanner
        every { store.findRun(12, collectedAt) } returns run
        every { store.storeRepo(any(), any()) } answers { CollectedStored(CollectedStatus.ACCEPTED, (secondArg<ValidatedCollectedRepo>().githubRepoId)) }
        every { store.removeUnreported(any(), any(), any()) } returns 0
        every { store.addToRun(any(), any()) } returns run
        every { owners.resolve(any(), any(), any()) } returns 0
    }

    private fun submit(body: ByteArray = fixtureBytes, who: Authentication = auth("collector-svc", "USER")) = service.submit(service.parse(body), who)

    private fun requestWith(edit: (DependabotSnapshotRequest) -> DependabotSnapshotRequest): ByteArray =
        mapper.writeValueAsBytes(edit(mapper.readValue(fixtureBytes, DependabotSnapshotRequest::class.java)))

    private fun status(block: () -> Unit): HttpStatus =
        assertThatThrownBy { block() }.isInstanceOf(HttpStatusException::class.java).let { (it.actual() as HttpStatusException).status }

    @Test
    fun `the assigned service user is accepted and the ack has the documented shape`() {
        val ack = submit()

        assertThat(ack.scannerId).isEqualTo(12)
        assertThat(ack.collectedAt).isEqualTo(collectedAt)
        assertThat(ack.accepted).isEqualTo(2)
        assertThat(ack.duplicates).isZero()
        assertThat(ack.removed).isZero()
        assertThat(ack.runId).isEqualTo(99)
        val json = mapper.writeValueAsString(ack)
        assertThat(json).contains("\"scannerId\":12", "\"accepted\":2", "\"duplicates\":0", "\"removed\":0", "\"runId\":99")
    }

    @Test
    fun `an unassigned user is 403 and an ADMIN without the assignment is 403 too`() {
        assertThat(status { submit(who = auth("someone", "USER")) }).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status { submit(who = auth("admin", "ADMIN", "USER")) }).isEqualTo(HttpStatus.FORBIDDEN)

        verify(exactly = 0) { store.storeRepo(any(), any()) }
    }

    @Test
    fun `a scanner of another kind, a disabled scanner and a system scanner are 403`() {
        every { store.scanner(12) } returns IntegrationScanner(id = 12, source = "WEB_SECURITY", serviceUserId = 7, githubInstance = "ghe.corp.example.com")
        assertThat(status { submit() }).isEqualTo(HttpStatus.FORBIDDEN)

        every { store.scanner(12) } returns IntegrationScanner(id = 12, source = "DEPENDABOT_COLLECTOR", serviceUserId = 7, githubInstance = "ghe.corp.example.com", enabled = false)
        assertThat(status { submit() }).isEqualTo(HttpStatus.FORBIDDEN)

        every { store.scanner(12) } returns IntegrationScanner(id = 12, source = "DEPENDABOT_COLLECTOR", serviceUserId = 7, githubInstance = "ghe.corp.example.com", systemKey = "web-check")
        assertThat(status { submit() }).isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `an unknown scanner is 404 and a missing scanner id is 422`() {
        every { store.scanner(12) } returns null
        assertThat(status { submit() }).isEqualTo(HttpStatus.NOT_FOUND)

        assertThat(status { submit(requestWith { it.copy(scannerId = null) }) }).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
    }

    @Test
    fun `a payload for another instance is 422 and writes nothing`() {
        assertThat(status { submit(requestWith { it.copy(instance = "github.com") }) }).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)

        verify(exactly = 0) { store.createRun(any(), any(), any()) }
        verify(exactly = 0) { store.storeRepo(any(), any()) }
    }

    @Test
    fun `a scanner without an instance cannot accept snapshots`() {
        every { store.scanner(12) } returns IntegrationScanner(id = 12, source = "DEPENDABOT_COLLECTOR", serviceUserId = 7)

        assertThat(status { submit() }).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
    }

    @Test
    fun `a body over 5 MiB is 413 before any parsing and unreadable JSON is 422`() {
        assertThat(status { service.parse(ByteArray(5 * 1024 * 1024 + 1)) }).isEqualTo(HttpStatus.REQUEST_ENTITY_TOO_LARGE)
        assertThat(status { service.parse("{not json".toByteArray()) }).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
        assertThat(status { service.parse(ByteArray(0)) }).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
        assertThat(status { service.parse("""{"schemaVersion":"one"}""".toByteArray()) }).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
    }

    @Test
    fun `501 repositories is 422`() {
        val body = requestWith { r -> r.copy(repositories = (1..501).map { i -> r.repositories!![0].copy(githubRepoId = i.toLong(), fullName = "platform/r$i") }) }

        assertThat(status { submit(body) }).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
    }

    @Test
    fun `a replayed page reports duplicates and neither accepts nor resolves owners again`() {
        every { store.storeRepo(any(), any()) } returns CollectedStored(CollectedStatus.DUPLICATE, null)

        val ack = submit()

        assertThat(ack.accepted).isZero()
        assertThat(ack.duplicates).isEqualTo(2)
        assertThat(ack.runId).isEqualTo(99)
        verify { owners.resolve(any(), any(), match { it.isEmpty() }) }
    }

    @Test
    fun `a later page of the same run reuses the run and never creates another`() {
        submit()
        submit()

        verify(exactly = 0) { store.createRun(any(), any(), any()) }
        verify(exactly = 2) { store.findRun(12, collectedAt) }
    }

    @Test
    fun `the first page creates the run and a lost creation race falls back to the existing run`() {
        every { store.findRun(12, collectedAt) } returnsMany listOf(null, run)
        every { store.createRun(12, collectedAt, any()) } throws IllegalStateException("duplicate key")

        assertThat(submit().runId).isEqualTo(99)
    }

    @Test
    fun `removal runs only on a complete page`() {
        submit(requestWith { it.copy(complete = false) })
        verify(exactly = 0) { store.removeUnreported(any(), any(), any()) }

        every { store.removeUnreported(12, "ghe.corp.example.com", collectedAt) } returns 3
        val ack = submit()

        assertThat(ack.removed).isEqualTo(3)
        verify(exactly = 1) { store.removeUnreported(12, "ghe.corp.example.com", collectedAt) }
    }

    @Test
    fun `removal is skipped when a repository of the run could not be stored`() {
        every { store.storeRepo(any(), match { it.githubRepoId == 4712L }) } throws IllegalStateException("db down")
        every { store.isReported(any(), any()) } returns false

        val ack = submit()

        assertThat(ack.accepted).isEqualTo(1)
        assertThat(ack.failed).isEqualTo(1)
        assertThat(ack.removed).isZero()
        verify(exactly = 0) { store.removeUnreported(any(), any(), any()) }
        val delta = slot<RunDelta>()
        verify { store.addToRun(99, capture(delta)) }
        assertThat(delta.captured.failed).isEqualTo(1)
        assertThat(delta.captured.errors.single()).contains("platform/legacy-batch").doesNotContain("db down")
    }

    @Test
    fun `removal is skipped when an earlier page of the run failed`() {
        every { store.findRun(12, collectedAt) } returns GithubImportRun(id = 99, reposFailed = 1)

        assertThat(submit().removed).isZero()
        verify(exactly = 0) { store.removeUnreported(any(), any(), any()) }
    }

    @Test
    fun `a concurrent identical replay that wins the unique key counts as a duplicate, not a failure`() {
        every { store.storeRepo(any(), match { it.githubRepoId == 4711L }) } throws IllegalStateException("duplicate key")
        every { store.isReported(any(), 4711) } returns true

        val ack = submit()

        assertThat(ack.duplicates).isEqualTo(1)
        assertThat(ack.failed).isZero()
    }

    @Test
    fun `owner resolution gets the accepted repositories with alerts or evidence, and a failure there never fails the page`() {
        every { owners.resolve(any(), any(), any()) } throws IllegalStateException("resolver down")

        val ack = submit()

        assertThat(ack.accepted).isEqualTo(2)
        val delta = slot<RunDelta>()
        verify { store.addToRun(99, capture(delta)) }
        assertThat(delta.captured.errors.single()).contains("owner resolution failed")
    }

    @Test
    fun `the MCP argument path validates like the body path`() {
        val arguments = mapper.readValue(fixtureBytes, Map::class.java).mapKeys { it.key.toString() }.mapValues { it.value!! }

        assertThat(service.submit(service.parse(arguments), auth("collector-svc", "ADMIN")).accepted).isEqualTo(2)
        assertThat(status { service.submit(service.parse(arguments + ("schemaVersion" to 9)), auth("collector-svc", "ADMIN")) }).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
    }
}

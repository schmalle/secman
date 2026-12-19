package com.secman.service

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.secman.dto.*
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Files
import java.time.Instant

/** The DTO validation table of the collector endpoint; no database, the contract fixture is the happy path. */
class DependabotSnapshotValidatorTest {

    private val settings = GithubOwnerDiscoverySettings(true, "owner-email,security-contact", "", 180, 3, "dependabot,renovate", 7, 180, 131072, 500)
    private val validator = DependabotSnapshotValidator(settings)
    private val mapper = ObjectMapper().registerKotlinModule().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    private val instance = "ghe.corp.example.com"
    private val now = Instant.parse("2026-12-19T06:00:00Z")

    private fun fixture(): DependabotSnapshotRequest =
        mapper.readValue(Files.readString(ContractFiles.locate("dependabot-snapshot-v1.json")), DependabotSnapshotRequest::class.java)

    private fun repo(index: Int = 0, block: (DependabotRepositoryInput) -> DependabotRepositoryInput = { it }) = block(
        fixture().repositories!![index]
    )

    private fun withRepo(block: (DependabotRepositoryInput) -> DependabotRepositoryInput): DependabotSnapshotRequest =
        fixture().let { it.copy(repositories = listOf(repo(0, block))) }

    private fun reject(request: DependabotSnapshotRequest, fieldHint: String) {
        assertThatThrownBy { validator.validate(request, instance, now) }
            .isInstanceOfSatisfying(HttpStatusException::class.java) {
                assertThat(it.status).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
                assertThat(it.message).contains(fieldHint)
            }
    }

    @Test
    fun `the canonical fixture validates and keeps its shape`() {
        val snapshot = validator.validate(fixture(), instance, now)

        assertThat(snapshot.scannerId).isEqualTo(12)
        assertThat(snapshot.instance).isEqualTo(instance)
        assertThat(snapshot.complete).isTrue()
        assertThat(snapshot.repositories).hasSize(2)
        val first = snapshot.repositories[0]
        assertThat(first.owner).isEqualTo("platform")
        assertThat(first.htmlUrl).isEqualTo("https://ghe.corp.example.com/platform/payments")
        assertThat(listOf(first.critical, first.high, first.medium, first.low)).containsExactly(1, 2, 1, 1)
        assertThat(first.alerts).hasSize(5)
        assertThat(first.alerts.first().htmlUrl).isEqualTo("https://ghe.corp.example.com/platform/payments/security/dependabot/31")
        assertThat(first.evidence.properties.values).containsEntry("owner-email", "payments-team@corp.example")
        assertThat(first.evidence.codeowners?.path).isEqualTo(".github/CODEOWNERS")
        assertThat(first.evidence.teams).containsKey("platform/payments-maintainers")
        assertThat(first.evidence.admins.map { it.login }).containsExactly("bob")
        assertThat(first.evidence.committers.single().commits).isEqualTo(30)
        assertThat(snapshot.repositories[1].alertsStatus).isEqualTo("DISABLED")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badRequests")
    fun `a core field violation is a 422 naming the field, never the value`(case: Pair<String, Pair<(DependabotSnapshotRequest) -> DependabotSnapshotRequest, String>>) {
        val (mutate, hint) = case.second
        reject(mutate(fixture()), hint)
    }

    @Test
    fun `an instance that is not the scanner's is rejected, also with a different spelling of a valid host`() {
        reject(fixture().copy(instance = "ghe.other.example.com"), "instance")
        assertThat(validator.validate(fixture().copy(instance = "GHE.Corp.Example.Com"), instance, now).instance).isEqualTo(instance)
    }

    @Test
    fun `more than 500 repositories is a 422`() {
        val many = (1..501).map { repo(0) { r -> r.copy(githubRepoId = it.toLong(), fullName = "platform/repo$it") } }

        reject(fixture().copy(repositories = many), "repositories")
        assertThat(validator.validate(fixture().copy(repositories = many.take(500)), instance, now).repositories).hasSize(500)
    }

    @Test
    fun `a duplicate repository id within a page is rejected`() {
        reject(fixture().copy(repositories = listOf(repo(0), repo(0))), "githubRepoId")
    }

    @Test
    fun `an alert link off the instance or not https is dropped and the alert is kept`() {
        val request = withRepo { r ->
            r.copy(alerts = r.alerts!!.mapIndexed { i, a ->
                when (i) {
                    0 -> a.copy(htmlUrl = "https://evil.example.com/platform/payments/security/dependabot/31")
                    1 -> a.copy(htmlUrl = "http://ghe.corp.example.com/platform/payments/security/dependabot/32")
                    2 -> a.copy(htmlUrl = "https://user@ghe.corp.example.com/x")
                    3 -> a.copy(htmlUrl = "https://ghe.corp.example.com:8443/x")
                    else -> a
                }
            })
        }

        val alerts = validator.validate(request, instance, now).repositories.single().alerts

        assertThat(alerts).hasSize(5)
        assertThat(alerts.take(4).map { it.htmlUrl }).containsOnlyNulls()
        assertThat(alerts[4].htmlUrl).startsWith("https://ghe.corp.example.com/")
    }

    @Test
    fun `severity is case-insensitive and stored lower-case`() {
        val request = withRepo { r -> r.copy(alerts = r.alerts!!.map { it.copy(severity = it.severity!!.uppercase()) }) }

        assertThat(validator.validate(request, instance, now).repositories.single().alerts.map { it.severity })
            .containsExactly("critical", "high", "high", "medium", "low")
    }

    @Test
    fun `a count may exceed the alert list but not fall below it`() {
        validator.validate(withRepo { it.copy(counts = DependabotCountsInput(10, 10, 10, 10)) }, instance, now)

        reject(withRepo { it.copy(counts = DependabotCountsInput(0, 2, 1, 1)) }, "counts.critical")
    }

    @Test
    fun `evidence is bounded or dropped, never a reason to reject the page`() {
        val big = "x".repeat(131073)
        val request = withRepo { r ->
            r.copy(ownerEvidence = DependabotOwnerEvidenceInput(
                customProperties = (1..40).associate { "p$it" to "v".repeat(900) },
                codeowners = DependabotCodeownersInput(".github/CODEOWNERS", big),
                teamMaintainers = mapOf("not-a-team" to listOf(DependabotUserInput("alice", 1)), "o/t" to listOf(DependabotUserInput("bad login!", 2), DependabotUserInput("carol", 3))),
                admins = listOf(DependabotUserInput("dave", -4), DependabotUserInput(null, 5)),
                signedCommitters = listOf(
                    DependabotCommitterInput("erin", 6, "not-an-email", 5, "2026-12-01T00:00:00Z"),
                    DependabotCommitterInput("frank", 7, "frank@corp.example", 5, "yesterday"),
                    DependabotCommitterInput("grace", 8, "Grace@Corp.Example", 5, "2026-12-01T00:00:00Z")
                )
            ))
        }

        val evidence = validator.validate(request, instance, now).repositories.single().evidence

        assertThat(evidence.properties.values).hasSize(20)
        assertThat(evidence.properties.values!!.values.first()).hasSize(500)
        assertThat(evidence.codeowners).isNull()
        assertThat(evidence.teams.keys).containsExactly("o/t")
        assertThat(evidence.teams.getValue("o/t").map { it.login }).containsExactly("carol")
        assertThat(evidence.admins).extracting<String> { it.login }.containsExactly("dave")
        assertThat(evidence.admins.single().githubId).isNull()
        assertThat(evidence.committers.map { it.login to it.email }).containsExactly("grace" to "grace@corp.example")
    }

    @Test
    fun `a codeowners file at an unknown path is ignored`() {
        val request = withRepo { r -> r.copy(ownerEvidence = r.ownerEvidence!!.copy(codeowners = DependabotCodeownersInput("src/CODEOWNERS", "* @a/b"))) }

        assertThat(validator.validate(request, instance, now).repositories.single().evidence.codeowners).isNull()
    }

    @Test
    fun `a missing evidence object is empty evidence`() {
        val evidence = validator.validate(withRepo { it.copy(ownerEvidence = null) }, instance, now).repositories.single().evidence

        assertThat(evidence.isEmpty).isTrue()
    }

    @Test
    fun `instance names are normalised and validated`() {
        assertThat(GithubCollectorNames.normalizeInstance(" GitHub.com ")).isEqualTo("github.com")
        assertThat(GithubCollectorNames.normalizeInstance("ghe.corp.example.com:443")).isEqualTo("ghe.corp.example.com")
        assertThat(GithubCollectorNames.normalizeInstance("ghe.corp.example.com:8443")).isEqualTo("ghe.corp.example.com:8443")
        listOf(null, "", "https://github.com", "github.com/x", "-bad.example", "a b", "host:0", "host:70000", "host:", "user@host", "x".repeat(300))
            .forEach { assertThat(GithubCollectorNames.normalizeInstance(it)).describedAs("$it").isNull() }
    }

    companion object {
        private fun case(name: String, hint: String, mutate: (DependabotSnapshotRequest) -> DependabotSnapshotRequest) = name to (mutate to hint)
        private fun repoCase(name: String, hint: String, mutate: (DependabotRepositoryInput) -> DependabotRepositoryInput) =
            case(name, hint) { r -> r.copy(repositories = listOf(mutate(r.repositories!![0]))) }

        @JvmStatic
        fun badRequests() = listOf(
            case("schemaVersion 2", "schemaVersion") { it.copy(schemaVersion = 2) },
            case("schemaVersion missing", "schemaVersion") { it.copy(schemaVersion = null) },
            case("scannerId zero", "scannerId") { it.copy(scannerId = 0) },
            case("instance missing", "instance") { it.copy(instance = null) },
            case("instance with a scheme", "instance") { it.copy(instance = "https://ghe.corp.example.com") },
            case("collectedAt missing", "collectedAt") { it.copy(collectedAt = null) },
            case("collectedAt not a time", "collectedAt") { it.copy(collectedAt = "yesterday") },
            case("collectedAt in the future", "collectedAt") { it.copy(collectedAt = "2026-12-19T06:10:00Z") },
            case("complete missing", "complete") { it.copy(complete = null) },
            case("repositories missing", "repositories") { it.copy(repositories = null) },
            repoCase("repo id zero", "githubRepoId") { it.copy(githubRepoId = 0) },
            repoCase("full name without slash", "fullName") { it.copy(fullName = "payments") },
            repoCase("full name with two slashes", "fullName") { it.copy(fullName = "a/b/c") },
            repoCase("full name with a dot-dot repo", "fullName") { it.copy(fullName = "platform/..") },
            repoCase("full name with a space", "fullName") { it.copy(fullName = "plat form/x") },
            repoCase("status unknown", "alertsStatus") { it.copy(alertsStatus = "GREAT") },
            repoCase("status missing", "alertsStatus") { it.copy(alertsStatus = null) },
            repoCase("counts missing", "counts") { it.copy(counts = null) },
            repoCase("negative count", "counts.high") { it.copy(counts = it.counts!!.copy(high = -1)) },
            repoCase("count too large", "counts.low") { it.copy(counts = it.counts!!.copy(low = 1_000_001)) },
            repoCase("count missing", "counts.medium") { it.copy(counts = it.counts!!.copy(medium = null)) },
            repoCase("pushedAt not a time", "pushedAt") { it.copy(pushedAt = "soon") },
            repoCase("visibility too long", "visibility") { it.copy(visibility = "x".repeat(17)) },
            repoCase("alert severity unknown", "alerts[0].severity") { it.copy(alerts = it.alerts!!.mapIndexed { i, a -> if (i == 0) a.copy(severity = "info") else a }) },
            repoCase("alert number zero", "alerts[0].number") { it.copy(alerts = it.alerts!!.mapIndexed { i, a -> if (i == 0) a.copy(number = 0) else a }) },
            repoCase("alert package missing", "alerts[0].package") { it.copy(alerts = it.alerts!!.mapIndexed { i, a -> if (i == 0) a.copy(packageName = null) else a }) },
            repoCase("alert ecosystem too long", "alerts[0].ecosystem") { it.copy(alerts = it.alerts!!.mapIndexed { i, a -> if (i == 0) a.copy(ecosystem = "e".repeat(51)) else a }) },
            repoCase("alert text with a control character", "alerts[0].manifestPath") { it.copy(alerts = it.alerts!!.mapIndexed { i, a -> if (i == 0) a.copy(manifestPath = "a\nb") else a }) },
            repoCase("duplicate alert numbers", "alerts") { it.copy(alerts = it.alerts!!.map { a -> a.copy(number = 1) }) },
            repoCase("alert createdAt not a time", "alerts[0].createdAt") { it.copy(alerts = it.alerts!!.mapIndexed { i, a -> if (i == 0) a.copy(createdAt = "x") else a }) }
        ).map { arrayOf<Any>(it) }
    }
}

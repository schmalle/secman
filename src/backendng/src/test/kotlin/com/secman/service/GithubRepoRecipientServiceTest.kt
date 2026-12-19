package com.secman.service

import com.secman.domain.GithubContactConfidence
import com.secman.domain.GithubContactSource
import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepository
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepositoryRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional

/** Effective recipients from the stored contacts: manual, confirmed, current suggestions, domain filters. */
class GithubRepoRecipientServiceTest {

    private val repositories = mockk<GithubRepositoryRepository>()
    private val contacts = mockk<GithubRepoContactRepository>()
    private val settings = GithubOwnerDiscoverySettings(true, "owner-email", "", 180, 3, "", 7, 180, 131072, 500)
    private val service = GithubRepoRecipientService(repositories, contacts, settings)
    private val discovered = Instant.parse("2026-12-19T06:00:00Z")

    private fun repo(ownerEmail: String? = null, recipients: String? = null, discoveredAt: Instant? = discovered) = GithubRepository(
        id = 1, githubRepoId = 1, name = "payments", owner = "acme", fullName = "acme/payments",
        ownerEmail = ownerEmail, recipients = recipients, unowned = recipients == null, ownerDiscoveredAt = discoveredAt
    )

    private fun row(id: Long, email: String, status: GithubContactStatus, confidence: GithubContactConfidence = GithubContactConfidence.MEDIUM,
                    source: GithubContactSource = GithubContactSource.COMMIT_ACTIVITY, lastSeen: Instant = discovered) =
        GithubRepoContact(id, 1, email, "", null, source, confidence, "k$id", null, status, null, null, lastSeen, lastSeen)

    @Test
    fun `the manual owner beats everything and a confirmed contact joins it`() {
        val target = repo(ownerEmail = "Manual@Corp.Example")
        val rows = listOf(row(1, "high@corp.example", GithubContactStatus.SUGGESTED, GithubContactConfidence.HIGH),
            row(2, "boss@corp.example", GithubContactStatus.CONFIRMED))
        assertThat(service.select(target, rows).recipients).containsExactly("manual@corp.example", "boss@corp.example")
    }

    @Test
    fun `suggestions not seen in the latest discovery do not count but a confirmed one always does`() {
        val target = repo()
        val old = discovered.minus(10, ChronoUnit.DAYS)
        val rows = listOf(row(1, "stale@corp.example", GithubContactStatus.SUGGESTED, lastSeen = old),
            row(2, "kept@corp.example", GithubContactStatus.CONFIRMED, lastSeen = old),
            row(3, "current@corp.example", GithubContactStatus.SUGGESTED))
        assertThat(service.select(target, rows).recipients).containsExactly("kept@corp.example")
        assertThat(service.select(target, rows.filter { it.status != GithubContactStatus.CONFIRMED }).recipients).containsExactly("current@corp.example")
    }

    @Test
    fun `rejected contacts are never recipients and the next level steps in`() {
        val target = repo()
        val rows = listOf(row(1, "no@corp.example", GithubContactStatus.REJECTED, GithubContactConfidence.HIGH),
            row(2, "med@corp.example", GithubContactStatus.SUGGESTED))
        assertThat(service.select(target, rows).recipients).containsExactly("med@corp.example")
    }

    @Test
    fun `at most three recipients are kept at the highest level`() {
        val rows = (1..5).map { row(it.toLong(), "p$it@corp.example", GithubContactStatus.SUGGESTED, GithubContactConfidence.HIGH, GithubContactSource.CODEOWNERS) } +
            row(9, "low@corp.example", GithubContactStatus.SUGGESTED)
        assertThat(service.select(repo(), rows).recipients).containsExactly("p1@corp.example", "p2@corp.example", "p3@corp.example")
    }

    @Test
    fun `the per call domain filter narrows the stored recipients and names what it removed`() {
        val target = repo(recipients = "a@corp.example,b@partner.example")
        val view = service.viewOf(target, RecipientCall(allowedDomains = listOf("corp.example")))
        assertThat(view.recipients).containsExactly("a@corp.example")
        assertThat(view.rejectedByDomain).containsExactly("partner.example")
        assertThat(view.unowned).isFalse()
        assertThat(service.viewOf(target, RecipientCall(allowedDomains = emptyList())).unowned).isTrue()
        assertThat(service.viewOf(target, RecipientCall(serverCeilingDomains = listOf("partner.example"))).recipients).containsExactly("b@partner.example")
    }

    @Test
    fun `details label the source of each recipient`() {
        val target = repo(ownerEmail = "m@corp.example", recipients = "m@corp.example,x@corp.example,legacy@corp.example")
        val rows = listOf(GithubRepoContact(1, 1, "x@corp.example", "", null, GithubContactSource.CODEOWNERS, GithubContactConfidence.HIGH, "codeowners.catch_all", null, GithubContactStatus.SUGGESTED, null, null, discovered, discovered))
        assertThat(service.detailsOf(target, rows)).containsExactly(
            RecipientDetail("m@corp.example", "MANUAL", "AUTHORITATIVE"),
            RecipientDetail("x@corp.example", "CODEOWNERS", "HIGH"),
            RecipientDetail("legacy@corp.example", "ORG_MAPPING", "MEDIUM")
        )
    }

    @Test
    fun `recompute keeps the carried over recipients when nothing was ever resolved`() {
        val target = repo(recipients = "legacy@corp.example", discoveredAt = null)
        every { repositories.findById(1) } returns Optional.of(target)
        every { contacts.findByGithubRepositoryId(1) } returns emptyList()

        assertThat(service.recompute(1)).isFalse()
        assertThat(target.recipients).isEqualTo("legacy@corp.example")
        verify(exactly = 0) { repositories.update(any<GithubRepository>()) }
    }

    @Test
    fun `recompute rebuilds the stored recipients after a decision`() {
        val target = repo(recipients = "old@corp.example")
        every { repositories.findById(1) } returns Optional.of(target)
        every { contacts.findByGithubRepositoryId(1) } returns listOf(row(1, "new@corp.example", GithubContactStatus.CONFIRMED))
        every { repositories.update(any<GithubRepository>()) } answers { firstArg() }

        assertThat(service.recompute(1)).isTrue()
        assertThat(target.recipients).isEqualTo("new@corp.example")
        assertThat(target.unowned).isFalse()
        assertThat(target.recipientsResolvedAt).isNotNull()
    }

    @Test
    fun `setting the manual owner validates, stores lower case and clears with null`() {
        val target = repo(discoveredAt = null)
        every { repositories.findById(1) } returns Optional.of(target)
        every { repositories.update(any<GithubRepository>()) } answers { firstArg() }
        every { contacts.findByGithubRepositoryId(1) } returns emptyList()

        service.setManualOwner(1, " Boss@Corp.Example ", "admin")
        assertThat(target.ownerEmail).isEqualTo("boss@corp.example")
        assertThat(target.recipients).isEqualTo("boss@corp.example")

        service.setManualOwner(1, null, "admin")
        assertThat(target.ownerEmail).isNull()
        assertThat(target.unowned).isTrue()

        assertThatThrownBy { service.setManualOwner(1, "a@b.example,c@d.example", "admin") }.isInstanceOf(IllegalArgumentException::class.java)
        every { repositories.findById(2) } returns Optional.empty()
        assertThat(service.setManualOwner(2, "a@corp.example", "admin")).isNull()
    }
}

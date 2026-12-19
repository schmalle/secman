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
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Optional

/** Confirm, reject, ordering and not-found handling of the contact review. */
class GithubRepoContactServiceTest {

    private val repositories = mockk<GithubRepositoryRepository>()
    private val contacts = mockk<GithubRepoContactRepository>()
    private val recipients = mockk<GithubRepoRecipientService>(relaxed = true)
    private val service = GithubRepoContactService(repositories, contacts, recipients)
    private val discoveredAt = Instant.parse("2026-12-19T06:00:00Z")
    private val repo = GithubRepository(id = 1, githubRepoId = 1, name = "payments", owner = "acme", fullName = "acme/payments", ownerDiscoveredAt = discoveredAt)

    private fun row(id: Long, email: String, status: GithubContactStatus = GithubContactStatus.SUGGESTED,
                    confidence: GithubContactConfidence = GithubContactConfidence.MEDIUM, lastSeen: Instant = discoveredAt) =
        GithubRepoContact(id, 1, email, "", null, GithubContactSource.CODEOWNERS, confidence, "codeowners.catch_all", "CODEOWNERS", status, null, null, lastSeen, lastSeen)

    @Test
    fun `confirm marks the contact, records who decided and recomputes the recipients`() {
        val contact = row(5, "dev@corp.example")
        every { repositories.findById(1) } returns Optional.of(repo)
        every { contacts.findByIdAndGithubRepositoryId(5, 1) } returns contact
        every { contacts.update(any<GithubRepoContact>()) } answers { firstArg() }

        val dto = service.decide(1, 5, confirm = true, actor = "jane@corp.example")

        assertThat(dto?.status).isEqualTo("CONFIRMED")
        assertThat(contact.decidedBy).isEqualTo("jane@corp.example")
        assertThat(contact.decidedAt).isNotNull()
        verify { recipients.recompute(1) }
    }

    @Test
    fun `reject keeps the row as a rejection`() {
        val contact = row(5, "dev@corp.example")
        every { repositories.findById(1) } returns Optional.of(repo)
        every { contacts.findByIdAndGithubRepositoryId(5, 1) } returns contact
        every { contacts.update(any<GithubRepoContact>()) } answers { firstArg() }

        assertThat(service.decide(1, 5, confirm = false, actor = "jane@corp.example")?.status).isEqualTo("REJECTED")
        verify(exactly = 0) { contacts.delete(any()) }
    }

    @Test
    fun `a contact of another repository or a missing repository is not found and changes nothing`() {
        every { repositories.findById(1) } returns Optional.of(repo)
        every { contacts.findByIdAndGithubRepositoryId(5, 1) } returns null
        assertThat(service.decide(1, 5, true, "jane")).isNull()
        every { repositories.findById(2) } returns Optional.empty()
        every { contacts.findByIdAndGithubRepositoryId(5, 2) } returns row(5, "x@corp.example")
        assertThat(service.decide(2, 5, true, "jane")).isNull()
        verify(exactly = 0) { contacts.update(any<GithubRepoContact>()) }
        verify(exactly = 0) { recipients.recompute(any(), any()) }
    }

    @Test
    fun `the list is best first with rejected last and marks stale suggestions as not current`() {
        every { repositories.findById(1) } returns Optional.of(repo)
        every { contacts.findByGithubRepositoryId(1) } returns listOf(
            row(1, "rejected@corp.example", GithubContactStatus.REJECTED, GithubContactConfidence.HIGH),
            row(2, "medium@corp.example"),
            row(3, "high@corp.example", confidence = GithubContactConfidence.HIGH),
            row(4, "stale@corp.example", lastSeen = discoveredAt.minusSeconds(86400))
        )

        val list = service.list(1)!!

        assertThat(list.map { it.email }).containsExactly("high@corp.example", "medium@corp.example", "stale@corp.example", "rejected@corp.example")
        assertThat(list.first { it.email == "stale@corp.example" }.current).isFalse()
        assertThat(list.first { it.email == "high@corp.example" }.current).isTrue()
    }

    @Test
    fun `an unknown repository lists as null`() {
        every { repositories.findById(9) } returns Optional.empty()
        assertThat(service.list(9)).isNull()
    }
}

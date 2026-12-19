package com.secman.service

import com.secman.domain.GithubContactConfidence
import com.secman.domain.GithubContactSource
import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepository
import com.secman.repository.ApplicationRegisterRepository
import com.secman.repository.GithubOwnerEmailMappingRepository
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepositoryRepository
import com.secman.repository.UserRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit

/** What the discovery writes: new suggestions, refreshed suggestions, untouched decisions, retention. */
class GithubOwnerDiscoveryStoreTest {

    private val repositories = mockk<GithubRepositoryRepository>()
    private val contacts = mockk<GithubRepoContactRepository>()
    private val settings = GithubOwnerDiscoverySettings(true, "owner-email", "", 180, 3, "", 7, 180, 131072, 500)
    private val recipients = GithubRepoRecipientService(repositories, contacts, settings)
    private val store = GithubOwnerDiscoveryStore(repositories, contacts, mockk<ApplicationRegisterRepository>(), mockk<GithubOwnerEmailMappingRepository>(), mockk<UserRepository>(), recipients)

    private val start = Instant.parse("2026-12-19T06:00:00Z")
    private val repo = GithubRepository(id = 1, githubRepoId = 1, name = "payments", owner = "acme", fullName = "acme/payments")

    private fun resolved(vararg contact: ResolvedContact, recipientList: List<String> = emptyList(), propertyInvalid: Boolean = false) =
        ResolvedRepo(repo, OwnerResolution(contact.toList(), recipientList, recipientList.isEmpty(), propertyInvalid, emptyList()), mapOf("alice" to 1001L))

    private fun row(id: Long, email: String, status: GithubContactStatus, login: String = "", lastSeen: Instant = start.minus(30, ChronoUnit.DAYS)) =
        GithubRepoContact(id, 1, email, login, null, GithubContactSource.CODEOWNERS, GithubContactConfidence.MEDIUM, "old.key", "old", status, null, null, lastSeen, lastSeen)

    @Test
    fun `new suggestions are inserted with the evidence text and the repository is marked discovered`() {
        every { contacts.findByGithubRepositoryIdIn(listOf(1L)) } returns emptyList()
        val saved = slot<Iterable<GithubRepoContact>>()
        every { contacts.saveAll(capture(saved)) } answers { firstArg() }
        every { repositories.updateAll(any<Iterable<GithubRepository>>()) } answers { firstArg() }

        val written = store.persist(
            listOf(resolved(ResolvedContact("COMMIT_ACTIVITY", "MEDIUM", "alice@corp.example", "alice", "commit_activity.signed"), recipientList = listOf("alice@corp.example"), propertyInvalid = true)),
            start
        )

        assertThat(written).isEqualTo(1)
        val row = saved.captured.single()
        assertThat(row.status).isEqualTo(GithubContactStatus.SUGGESTED)
        assertThat(row.githubUserId).isEqualTo(1001L)
        assertThat(row.evidence).isEqualTo("Recent committer with a verified identity (@alice)")
        assertThat(row.firstSeenAt).isEqualTo(start)
        assertThat(repo.ownerDiscoveredAt).isEqualTo(start)
        assertThat(repo.recipients).isEqualTo("alice@corp.example")
        assertThat(repo.unowned).isFalse()
        assertThat(repo.ownerPropertyInvalid).isTrue()
    }

    @Test
    fun `a seen suggestion is refreshed and keeps its first seen time while decisions are never touched`() {
        val suggested = row(10, "dev@corp.example", GithubContactStatus.SUGGESTED)
        val confirmed = row(11, "boss@corp.example", GithubContactStatus.CONFIRMED)
        val rejected = row(12, "gone@corp.example", GithubContactStatus.REJECTED)
        every { contacts.findByGithubRepositoryIdIn(any()) } returns listOf(suggested, confirmed, rejected)
        val updated = slot<Iterable<GithubRepoContact>>()
        every { contacts.updateAll(capture(updated)) } answers { firstArg() }
        every { repositories.updateAll(any<Iterable<GithubRepository>>()) } answers { firstArg() }

        store.persist(
            listOf(resolved(
                ResolvedContact("CODEOWNERS", "HIGH", "dev@corp.example", "", "codeowners.catch_all"),
                ResolvedContact("CODEOWNERS", "AUTHORITATIVE", "boss@corp.example", "", "confirmed"),
                recipientList = listOf("boss@corp.example")
            )),
            start
        )

        assertThat(updated.captured.map { it.id }).containsExactly(10L)
        assertThat(suggested.lastSeenAt).isEqualTo(start)
        assertThat(suggested.firstSeenAt).isEqualTo(start.minus(30, ChronoUnit.DAYS))
        assertThat(suggested.confidence).isEqualTo(GithubContactConfidence.HIGH)
        assertThat(confirmed.status).isEqualTo(GithubContactStatus.CONFIRMED)
        assertThat(confirmed.lastSeenAt).isEqualTo(start.minus(30, ChronoUnit.DAYS))
        assertThat(rejected.status).isEqualTo(GithubContactStatus.REJECTED)
        verify(exactly = 0) { contacts.saveAll(any<Iterable<GithubRepoContact>>()) }
    }

    @Test
    fun `retention deletes only suggestions`() {
        val status = slot<GithubContactStatus>()
        every { contacts.deleteByStatusAndLastSeenBefore(capture(status), any()) } returns 4
        assertThat(store.purgeStale(start)).isEqualTo(4)
        assertThat(status.captured).isEqualTo(GithubContactStatus.SUGGESTED)
    }

    @Test
    fun `evidence texts name the property and the login`() {
        assertThat(GithubOwnerDiscoveryStore.evidenceText(ResolvedContact("CUSTOM_PROPERTY", "AUTHORITATIVE", "a@corp.example", "", "custom_property:owner-email")))
            .isEqualTo("Custom property owner-email")
        assertThat(GithubOwnerDiscoveryStore.evidenceText(ResolvedContact("ORG_MAPPING", "MEDIUM", "a@corp.example", "", "org_mapping")))
            .isEqualTo("Owner e-mail mapping for the organisation")
    }
}

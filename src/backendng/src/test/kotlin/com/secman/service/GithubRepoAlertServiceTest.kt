package com.secman.service

import com.secman.domain.ExecutionStatus
import com.secman.domain.GithubRepoAlertException
import com.secman.domain.GithubRepoFindingSnapshot
import com.secman.domain.GithubRepository
import com.secman.repository.GithubRepoAlertExceptionRepository
import com.secman.repository.GithubRepoFindingSnapshotRepository
import com.secman.repository.GithubRepositoryRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CompletableFuture

/** Non-decrease rule, exceptions, paging with batch loads, and mail rendering of the repo alert run. */
class GithubRepoAlertServiceTest {

    private lateinit var repoRepository: GithubRepositoryRepository
    private lateinit var snapshotRepository: GithubRepoFindingSnapshotRepository
    private lateinit var exceptionRepository: GithubRepoAlertExceptionRepository
    private lateinit var emailService: EmailService
    private lateinit var service: GithubRepoAlertService

    private val now: Instant = Instant.now()
    private val exceptions = mutableListOf<GithubRepoAlertException>()
    private val baselines = mutableMapOf<Long, GithubRepoFindingSnapshot>()

    private fun stubRepos(vararg repos: GithubRepository) {
        every { repoRepository.findAll(any<Pageable>()) } answers {
            Page.of(repos.toList(), firstArg<Pageable>(), repos.size.toLong())
        }
    }

    @BeforeEach
    fun setUp() {
        repoRepository = mockk()
        snapshotRepository = mockk()
        exceptionRepository = mockk()
        emailService = mockk()
        val settings = GithubOwnerDiscoverySettings(false, "owner-email", "", 180, 3, "", 7, 180, 131072, 500)
        val recipients = GithubRepoRecipientService(repoRepository, mockk(), settings)
        val outbox = GithubNotificationOutbox(FakeNotificationStore().repository, emailService, EmailTemplateRenderer())
        service = GithubRepoAlertService(repoRepository, snapshotRepository, exceptionRepository, outbox, recipients, GithubNotifySettings("", "HIGH", 30, 60, 100))

        every { exceptionRepository.findByGithubRepositoryIdIn(any()) } answers {
            val ids = firstArg<List<Long>>()
            exceptions.filter { it.githubRepositoryId in ids }
        }
        every { snapshotRepository.findBaselines(any(), any()) } answers {
            val ids = firstArg<Collection<Long>>()
            baselines.filterKeys { it in ids }.values.toList()
        }
        every { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) } returns
            CompletableFuture.completedFuture(true)
    }

    private fun repo(
        id: Long,
        fullName: String = "org/repo$id",
        critical: Int = 0,
        high: Int = 0,
        ownerEmail: String? = "owner@example.com"
    ) = GithubRepository(
        id = id,
        githubRepoId = id * 100,
        name = fullName.substringAfter('/'),
        owner = fullName.substringBefore('/'),
        fullName = fullName,
        ownerEmail = ownerEmail,
        recipients = ownerEmail?.lowercase(),
        unowned = ownerEmail == null,
        criticalCount = critical,
        highCount = high,
        alertsStatus = com.secman.domain.AlertsStatus.READ_OK
    )

    private fun baseline(repoId: Long, critical: Int, high: Int, daysAgo: Long = 35) =
        GithubRepoFindingSnapshot(
            id = repoId * 10,
            githubRepositoryId = repoId,
            snapshotAt = now.minus(daysAgo, ChronoUnit.DAYS),
            criticalCount = critical,
            highCount = high
        )

    private fun stubBaseline(repoId: Long, snapshot: GithubRepoFindingSnapshot?) {
        if (snapshot == null) baselines.remove(repoId) else baselines[repoId] = snapshot
    }

    @Test
    fun `alerts when count has not decreased`() {
        val single = repo(1, critical = 2, high = 3)
        stubRepos(single)
        stubBaseline(1, baseline(1, critical = 2, high = 3))

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.reposAlerted).isEqualTo(1)
        assertThat(result.status).isEqualTo(ExecutionStatus.SUCCESS)
        assertThat(result.emailsSent).isEqualTo(1)
        assertThat(result.recipients).containsExactly("owner@example.com")
    }

    @Test
    fun `alerts when count increased`() {
        val single = repo(1, critical = 5, high = 1)
        stubRepos(single)
        stubBaseline(1, baseline(1, critical = 1, high = 1))

        val result = service.sendGithubRepoAlerts(dryRun = true)

        assertThat(result.reposAlerted).isEqualTo(1)
    }

    @Test
    fun `does not alert when count decreased`() {
        val single = repo(1, critical = 1, high = 1)
        stubRepos(single)
        stubBaseline(1, baseline(1, critical = 3, high = 3))

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.reposAlerted).isEqualTo(0)
        verify(exactly = 0) { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `does not alert when current count is zero`() {
        val single = repo(1, critical = 0, high = 0)
        stubRepos(single)

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.reposAlerted).isEqualTo(0)
        assertThat(result.reposSkippedInsufficientHistory).isEmpty()
    }

    @Test
    fun `skips and reports repos without a 30-day-old snapshot`() {
        val single = repo(1, critical = 4, high = 0)
        stubRepos(single)
        stubBaseline(1, null)

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.reposAlerted).isEqualTo(0)
        assertThat(result.reposSkippedInsufficientHistory).containsExactly("org/repo1")
    }

    @Test
    fun `skips repos with an active exception`() {
        val single = repo(1, critical = 4, high = 0)
        stubRepos(single)
        exceptions.add(
            GithubRepoAlertException(id = 1, githubRepositoryId = 1, reason = "accepted risk", expirationDate = null)
        )

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.reposAlerted).isEqualTo(0)
        assertThat(result.reposExcepted).containsExactly("org/repo1")
        verify(exactly = 0) { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `expired exception does not suppress the alert`() {
        val single = repo(1, critical = 4, high = 0)
        stubRepos(single)
        exceptions.add(
            GithubRepoAlertException(
                id = 1, githubRepositoryId = 1, reason = "expired",
                expirationDate = now.minus(1, ChronoUnit.DAYS)
            )
        )
        stubBaseline(1, baseline(1, critical = 4, high = 0))

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.reposExcepted).isEmpty()
        assertThat(result.reposAlerted).isEqualTo(1)
    }

    @Test
    fun `repo without ownerEmail is reported as unmapped and gets no email`() {
        val single = repo(1, critical = 4, high = 0, ownerEmail = null)
        stubRepos(single)
        stubBaseline(1, baseline(1, critical = 4, high = 0))

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.reposAlerted).isEqualTo(1)
        assertThat(result.unmappedRepos).containsExactly("org/repo1")
        verify(exactly = 0) { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `dry run computes results without sending`() {
        val single = repo(1, critical = 2, high = 2)
        stubRepos(single)
        stubBaseline(1, baseline(1, critical = 2, high = 2))

        val result = service.sendGithubRepoAlerts(dryRun = true)

        assertThat(result.status).isEqualTo(ExecutionStatus.DRY_RUN)
        assertThat(result.reposAlerted).isEqualTo(1)
        assertThat(result.emailsSent).isEqualTo(0)
        verify(exactly = 0) { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `one email per owner covering all their repos`() {
        val first = repo(1, fullName = "org/a", critical = 1, high = 0)
        val second = repo(2, fullName = "org/b", critical = 0, high = 2)
        stubRepos(first, second)
        stubBaseline(1, baseline(1, critical = 1, high = 0))
        stubBaseline(2, baseline(2, critical = 0, high = 2))

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.reposAlerted).isEqualTo(2)
        assertThat(result.emailsSent).isEqualTo(1)
        verify(exactly = 1) { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `email failure yields FAILURE status and failedRecipients`() {
        val single = repo(1, critical = 2, high = 2)
        stubRepos(single)
        stubBaseline(1, baseline(1, critical = 2, high = 2))
        every { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) } returns
            CompletableFuture.completedFuture(false)

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.status).isEqualTo(ExecutionStatus.FAILURE)
        assertThat(result.failedRecipients).containsExactly("owner@example.com")
    }

    @Test
    fun `force alerts even when count decreased`() {
        val single = repo(1, critical = 1, high = 1)
        stubRepos(single)
        stubBaseline(1, baseline(1, critical = 3, high = 3))

        val result = service.sendGithubRepoAlerts(dryRun = false, force = true)

        assertThat(result.reposAlerted).isEqualTo(1)
        assertThat(result.emailsSent).isEqualTo(1)
    }

    @Test
    fun `force alerts repos with no baseline snapshot yet`() {
        val single = repo(1, critical = 2, high = 0)
        stubRepos(single)
        stubBaseline(1, null)

        val result = service.sendGithubRepoAlerts(dryRun = false, force = true)

        assertThat(result.reposAlerted).isEqualTo(1)
        assertThat(result.reposSkippedInsufficientHistory).isEmpty()
    }

    @Test
    fun `force does not alert repos with zero current count`() {
        val single = repo(1, critical = 0, high = 0)
        stubRepos(single)

        val result = service.sendGithubRepoAlerts(dryRun = false, force = true)

        assertThat(result.reposAlerted).isEqualTo(0)
    }

    @Test
    fun `onlyEmail restricts alerts to the matching owner`() {
        val first = repo(1, fullName = "org/a", critical = 1, high = 0, ownerEmail = "target@example.com")
        val second = repo(2, fullName = "org/b", critical = 1, high = 0, ownerEmail = "other@example.com")
        stubRepos(first, second)
        stubBaseline(1, baseline(1, critical = 1, high = 0))
        stubBaseline(2, baseline(2, critical = 1, high = 0))

        val result = service.sendGithubRepoAlerts(dryRun = false, onlyEmail = "TARGET@example.com")

        assertThat(result.reposAlerted).isEqualTo(1)
        assertThat(result.recipients).containsExactly("target@example.com")
        verify(exactly = 1) { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `partial failure when some emails succeed`() {
        val first = repo(1, fullName = "org/a", critical = 1, high = 0, ownerEmail = "good@example.com")
        val second = repo(2, fullName = "org/b", critical = 1, high = 0, ownerEmail = "bad@example.com")
        stubRepos(first, second)
        stubBaseline(1, baseline(1, critical = 1, high = 0))
        stubBaseline(2, baseline(2, critical = 1, high = 0))
        every { emailService.sendEmailWithInlineImages("good@example.com", any(), any(), any(), any()) } returns
            CompletableFuture.completedFuture(true)
        every { emailService.sendEmailWithInlineImages("bad@example.com", any(), any(), any(), any()) } returns
            CompletableFuture.completedFuture(false)

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.status).isEqualTo(ExecutionStatus.PARTIAL_FAILURE)
        assertThat(result.recipients).containsExactly("good@example.com")
        assertThat(result.failedRecipients).containsExactly("bad@example.com")
    }

    @Test
    fun `pages the repo query and batch loads exceptions and baselines without per-repo queries`() {
        val total = 450L
        val all = (1..total).map { repo(it, critical = 1, high = 0) }
        every { repoRepository.findAll(any<Pageable>()) } answers {
            val pageable = firstArg<Pageable>()
            val from = pageable.number * pageable.size
            Page.of(all.drop(from).take(pageable.size), pageable, total)
        }
        all.forEach { stubBaseline(it.id!!, baseline(it.id!!, critical = 1, high = 0)) }

        val result = service.sendGithubRepoAlerts(dryRun = true)

        assertThat(result.reposEvaluated).isEqualTo(450)
        assertThat(result.reposAlerted).isEqualTo(450)
        verify(exactly = 3) { repoRepository.findAll(any<Pageable>()) }
        verify(exactly = 3) { exceptionRepository.findByGithubRepositoryIdIn(any()) }
        verify(exactly = 3) { snapshotRepository.findBaselines(any(), any()) }
        verify(exactly = 0) { exceptionRepository.findByGithubRepositoryId(any()) }
        verify(exactly = 0) {
            snapshotRepository.findFirstByGithubRepositoryIdAndSnapshotAtLessThanEqualOrderBySnapshotAtDesc(any(), any())
        }
    }

    @Test
    fun `html email escapes the repo url and renders links only for https`() {
        val evil = AlertedRepoFixture.repo("org/a", "https://github.com/org/a\"><script>alert(1)</script>")
        val plain = AlertedRepoFixture.repo("org/b", "javascript:alert(1)")

        val html = service.renderHtmlEmail("owner@example.com", listOf(evil, plain), 30)

        assertThat(html).doesNotContain("<script>")
        assertThat(html).contains("href=\"https://github.com/org/a&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;\"")
        assertThat(html).doesNotContain("javascript:")
        assertThat(html).contains("org/b")
    }

    @Test
    fun `a repo with several effective recipients mails each of them once with all their repos`() {
        val twoRecipients = repo(1, fullName = "org/a", critical = 1).also { it.recipients = "one@example.com,two@example.com"; it.ownerEmail = null }
        val oneRecipient = repo(2, fullName = "org/b", critical = 1).also { it.recipients = "two@example.com"; it.ownerEmail = null }
        stubRepos(twoRecipients, oneRecipient)
        stubBaseline(1, baseline(1, critical = 1, high = 0))
        stubBaseline(2, baseline(2, critical = 1, high = 0))

        val result = service.sendGithubRepoAlerts(dryRun = false)

        assertThat(result.recipients).containsExactlyInAnyOrder("one@example.com", "two@example.com")
        assertThat(result.alertedRepos.first { it.fullName == "org/a" }.recipients).containsExactly("one@example.com", "two@example.com")
        assertThat(result.alertedRepos.first { it.fullName == "org/a" }.ownerEmail).isEqualTo("one@example.com")
        verify(exactly = 2) { emailService.sendEmailWithInlineImages(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an inferred recipient without a manual owner is used and a repo with none is unmapped`() {
        val inferred = repo(1, fullName = "org/a", critical = 1, ownerEmail = null).also { it.recipients = "dev@example.com"; it.unowned = false }
        val none = repo(2, fullName = "org/b", critical = 1, ownerEmail = null)
        stubRepos(inferred, none)
        stubBaseline(1, baseline(1, critical = 1, high = 0))
        stubBaseline(2, baseline(2, critical = 1, high = 0))

        val result = service.sendGithubRepoAlerts(dryRun = true)

        assertThat(result.unmappedRepos).containsExactly("org/b")
        assertThat(result.alertedRepos.first { it.fullName == "org/a" }.ownerEmail).isEqualTo("dev@example.com")
    }

    /** Builds [GithubRepoAlertService.AlertedRepo] rows for the rendering tests. */
    private object AlertedRepoFixture {
        fun repo(fullName: String, url: String?) = GithubRepoAlertService.AlertedRepo(
            fullName = fullName, htmlUrl = url, ownerEmail = "owner@example.com",
            currentCritical = 1, currentHigh = 0, baselineCritical = null, baselineHigh = null, baselineDate = null
        )
    }
}

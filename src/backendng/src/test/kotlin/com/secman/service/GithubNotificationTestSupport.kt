package com.secman.service

import com.secman.config.AppConfig
import com.secman.domain.AlertsStatus
import com.secman.domain.GithubRepoAlertException
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepoDependabotAlert
import com.secman.domain.GithubRepoFindingSnapshot
import com.secman.domain.GithubRepoNotification
import com.secman.domain.GithubRepository
import com.secman.domain.User
import com.secman.repository.GithubRepoAlertExceptionRepository
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepoDependabotAlertRepository
import com.secman.repository.GithubRepoFindingSnapshotRepository
import com.secman.repository.GithubRepoNotificationRepository
import com.secman.repository.GithubRepositoryRepository
import com.secman.repository.UserRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.concurrent.CompletableFuture

/** An in-memory outbox table: the unique event key, INSERT IGNORE, the conditional claim and the marks. */
class FakeNotificationStore {
    val rows = LinkedHashMap<String, GithubRepoNotification>()
    private var nextId = 1L
    val repository: GithubRepoNotificationRepository = mockk()

    init {
        every { repository.reserve(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            val key = arg<String>(0)
            if (rows.containsKey(key)) 0 else {
                rows[key] = GithubRepoNotification(
                    id = nextId++, eventKey = key, policy = arg(1), period = arg(2), recipient = arg(3), kind = arg(4), repoIds = arg(5),
                    status = "PENDING", attempts = 0, actor = arg(6), sendId = arg(7), subject = arg(8), bodyText = arg(9), bodyHtml = arg(10)
                )
                1
            }
        }
        every { repository.findByEventKey(any()) } answers { Optional.ofNullable(rows[arg(0)]) }
        every { repository.claim(any(), any(), any(), any(), any(), any()) } answers {
            val row = rows.values.first { it.id == arg<Long>(0) }
            val retry = arg<Boolean>(1)
            val claimable = row.attempts < arg<Int>(2) && ((!retry && row.status == "PENDING" && row.attempts == 0) || (retry && row.status == "FAILED"))
            if (claimable) { row.status = "PENDING"; row.attempts++; row.lastAttemptAt = arg(5); 1 } else 0
        }
        every { repository.markSent(any(), any()) } answers {
            val row = rows.values.first { it.id == arg<Long>(0) }
            if (row.status == "PENDING") { row.status = "SENT"; row.sentAt = arg(1); row.bodyText = null; row.bodyHtml = null; 1 } else 0
        }
        every { repository.markFailed(any(), any()) } answers {
            val row = rows.values.first { it.id == arg<Long>(0) }
            if (row.status == "PENDING") { row.status = "FAILED"; row.detail = arg(1); 1 } else 0
        }
        every { repository.findRetryable(any(), any(), any(), any()) } answers {
            rows.values.filter { it.policy == arg<String>(0) && it.period == arg<String>(1) && it.status == "FAILED" && it.attempts < arg<Int>(2) }
        }
        every { repository.findNewestPeriods(any(), any()) } answers {
            rows.values.filter { it.policy == arg<String>(0) && it.kind == "OWNER" }.sortedByDescending { it.id }.map { it.period }
        }
        every { repository.lastSentAt(any()) } answers {
            rows.values.filter { it.policy == arg<String>(0) && it.kind == "OWNER" && it.status == "SENT" }.mapNotNull { it.sentAt }.maxOrNull()
        }
        every { repository.search(any(), any(), any()) } answers {
            val matching = rows.values.filter { (arg<String>(0).isEmpty() || it.policy == arg<String>(0)) && (arg<String>(1).isEmpty() || it.status == arg<String>(1)) }
            Page.of(matching.sortedByDescending { it.id }, arg<Pageable>(2), matching.size.toLong())
        }
    }

    /** Marks every row of [status] as FAILED, as an SMTP outage would have. */
    fun fail(status: String = "SENT") = rows.values.filter { it.status == status }.forEach { it.status = "FAILED"; it.attempts = 1 }
}

/** Everything the notification services need, wired with mocks and the in-memory outbox. */
class NotificationFixture(ceiling: String = "") {
    val now: Instant = Instant.now()
    val repos = mutableListOf<GithubRepository>()
    val exceptions = mutableListOf<GithubRepoAlertException>()
    val snapshots = mutableListOf<GithubRepoFindingSnapshot>()
    val alerts = mutableListOf<GithubRepoDependabotAlert>()
    val contactRows = mutableListOf<GithubRepoContact>()
    val staff = mutableListOf<User>()
    val sent = mutableListOf<String>()
    var accept = true
    val store = FakeNotificationStore()

    val repositoryRepository: GithubRepositoryRepository = mockk()
    val exceptionRepository: GithubRepoAlertExceptionRepository = mockk()
    val snapshotRepository: GithubRepoFindingSnapshotRepository = mockk()
    val alertRepository: GithubRepoDependabotAlertRepository = mockk()
    val contactRepository: GithubRepoContactRepository = mockk()
    val userRepository: UserRepository = mockk()
    val email: EmailService = mockk()

    val settings = GithubNotifySettings(ceiling, "HIGH", 30, 60, 100)
    val recipients = GithubRepoRecipientService(repositoryRepository, contactRepository, GithubOwnerDiscoverySettings(false, "owner-email", "", 180, 3, "", 7, 180, 131072, 500))
    val templates = EmailTemplateRenderer()
    val outbox = GithubNotificationOutbox(store.repository, email, templates)
    val alertService = GithubRepoAlertService(repositoryRepository, snapshotRepository, exceptionRepository, outbox, recipients, settings)
    val builder = GithubNotificationMailBuilder(templates, AppConfig())
    val planner = GithubNotificationPlanner(repositoryRepository, alertRepository, snapshotRepository, exceptionRepository, contactRepository, recipients, alertService, builder, outbox, settings)
    val service = GithubNotificationService(planner, outbox, builder, userRepository, store.repository, settings)

    init {
        every { repositoryRepository.findAll(any<Pageable>()) } answers { Page.of(repos.toList(), arg<Pageable>(0), repos.size.toLong()) }
        every { repositoryRepository.findById(any<Long>()) } answers { Optional.ofNullable(repos.firstOrNull { it.id == arg<Long>(0) }) }
        every { exceptionRepository.findByGithubRepositoryIdIn(any()) } answers { exceptions.filter { it.githubRepositoryId in arg<List<Long>>(0) } }
        every { snapshotRepository.findBaselines(any(), any()) } answers {
            val cutoff = arg<Instant>(1)
            val ids = arg<Collection<Long>>(0)
            snapshots.filter { it.githubRepositoryId in ids && !it.snapshotAt.isAfter(cutoff) }
                .groupBy { it.githubRepositoryId }.values.map { rows -> rows.maxBy { it.snapshotAt } }
        }
        every { alertRepository.findByGithubRepositoryIdInAndSeverityIn(any(), any()) } answers {
            alerts.filter { it.githubRepositoryId in arg<Collection<Long>>(0) && it.severity in arg<Collection<String>>(1) }
        }
        every { contactRepository.findByGithubRepositoryIdIn(any()) } answers { contactRows.filter { it.githubRepositoryId in arg<Collection<Long>>(0) } }
        every { userRepository.findByRolesContainingAny(any()) } answers { staff.filter { u -> u.roles.any { it in arg<Collection<User.Role>>(0) } } }
        every { email.sendEmailWithInlineImages(any(), any(), any(), any(), any()) } answers {
            if (accept) sent.add(arg(0))
            CompletableFuture.completedFuture(accept)
        }
    }

    fun repo(
        id: Long, fullName: String = "org/repo$id", critical: Int = 0, high: Int = 0, medium: Int = 0,
        recipients: String? = "owner@corp.example", status: String = AlertsStatus.READ_OK, instance: String = "github.com"
    ) = GithubRepository(
        id = id, githubRepoId = id * 100, githubInstance = instance, name = fullName.substringAfter('/'), owner = fullName.substringBefore('/'),
        fullName = fullName, htmlUrl = "https://$instance/$fullName", criticalCount = critical, highCount = high, mediumCount = medium,
        alertsStatus = status, recipients = recipients, unowned = recipients == null
    ).also { repos.add(it) }

    fun alert(repoId: Long, number: Int, severity: String, firstSeenDaysAgo: Long = 1, createdDaysAgo: Long = 10) =
        GithubRepoDependabotAlert(
            id = repoId * 1000L + number, githubRepositoryId = repoId, alertNumber = number, packageName = "pkg$number", ecosystem = "npm",
            severity = severity, firstPatchedVersion = "1.$number.0", htmlUrl = "https://github.com/org/repo$repoId/security/dependabot/$number",
            alertCreatedAt = now.minus(createdDaysAgo, ChronoUnit.DAYS), firstSeenAt = now.minus(firstSeenDaysAgo, ChronoUnit.DAYS)
        ).also { alerts.add(it) }

    fun snapshot(repoId: Long, critical: Int, high: Int, medium: Int = 0, daysAgo: Long) =
        GithubRepoFindingSnapshot(
            id = repoId * 10 + daysAgo, githubRepositoryId = repoId, snapshotAt = now.minus(daysAgo, ChronoUnit.DAYS),
            criticalCount = critical, highCount = high, mediumCount = medium
        ).also { snapshots.add(it) }

    fun staffMember(email: String, vararg roles: User.Role, enabled: Boolean = true) =
        User(id = staff.size + 1L, username = email.substringBefore('@'), email = email, passwordHash = "x", enabled = enabled, roles = roles.toMutableSet())
            .also { staff.add(it) }

    fun request(policy: String, allowedDomains: List<String>? = null, minSeverity: String? = null, force: Boolean = false) =
        NotificationRequest(policy = policy, allowedDomains = allowedDomains, minSeverity = minSeverity, force = force)
}

package com.secman.service

import com.secman.domain.GithubRepoAlertException
import com.secman.domain.GithubRepoNotification
import com.secman.domain.User
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** Selection of every policy, the oversight mail, the domain filter, the outbox and the dry run. */
class GithubNotificationServiceTest {

    private val fixture = NotificationFixture()

    private fun admin(email: String = "admin@corp.example") = fixture.staffMember(email, User.Role.ADMIN)

    // ------------------------------------------------------------------ DIGEST

    @Test
    fun `digest mails repos with open alerts at or above the minimum severity and skips the rest`() {
        fixture.repo(1, critical = 1, high = 2)
        fixture.repo(2, medium = 4)
        fixture.repo(3)
        fixture.alert(1, 1, "critical"); fixture.alert(1, 2, "high"); fixture.alert(1, 3, "high")
        fixture.alert(2, 1, "medium")
        admin()

        val high = fixture.service.preview(fixture.request("digest"), "tester")
        assertThat(high.mails.filter { it.kind == "OWNER" }.map { it.repositories }).containsExactly(listOf("org/repo1"))

        val medium = fixture.service.preview(fixture.request("digest", minSeverity = "medium"), "tester")
        assertThat(medium.mails.filter { it.kind == "OWNER" }.flatMap { it.repositories }).containsExactlyInAnyOrder("org/repo1", "org/repo2")
    }

    @Test
    fun `low is never notified and an unknown policy or severity is refused`() {
        assertThatThrownBy { fixture.service.preview(fixture.request("digest", minSeverity = "low"), "t") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { fixture.service.preview(fixture.request("weekly"), "t") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { fixture.service.preview(NotificationRequest(), "t") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `digest text carries the counts, the top alerts and the change since the last digest`() {
        fixture.repo(1, critical = 2, high = 1)
        fixture.alert(1, 1, "critical", createdDaysAgo = 40); fixture.alert(1, 2, "critical"); fixture.alert(1, 3, "high")
        fixture.snapshot(1, critical = 1, high = 1, daysAgo = 10)
        fixture.store.rows["k"] = GithubRepoNotification(
            id = 99, eventKey = "k", policy = "DIGEST", period = "x", recipient = "a@corp.example", kind = "OWNER", status = "SENT",
            sentAt = LocalDateTime.now(ZoneOffset.UTC).minusDays(7)
        )

        val plan = fixture.planner.plan(fixture.service.query(fixture.request("digest")), fixture.now)
        val text = plan.ownerMails.single().text

        assertThat(text).contains("Dependabot alerts for org/repo1")
        assertThat(text).contains("Critical: 2").contains("High:     1")
        assertThat(text).contains("critical +1")
        assertThat(text).contains("Oldest open critical alert: 40 days")
        assertThat(text).contains("pkg1 (npm), fixed in 1.1.0")
    }

    // --------------------------------------------------------------- exclusions

    @Test
    fun `archived, removed, excepted and unreadable repos are never mailed and the unreadable go to oversight`() {
        fixture.repo(1, critical = 1)
        fixture.repo(2, critical = 1).archived = true
        fixture.repo(3, critical = 1).removedAt = Instant.now()
        fixture.repo(4, critical = 1)
        fixture.repo(5, critical = 1, status = "FORBIDDEN")
        fixture.repo(6, critical = 1, status = "DISABLED")
        fixture.exceptions.add(GithubRepoAlertException(id = 1, githubRepositoryId = 4, reason = "retired", createdBy = "a"))
        admin()

        val result = fixture.service.preview(fixture.request("digest"), "tester")

        assertThat(result.mails.filter { it.kind == "OWNER" }.flatMap { it.repositories }).containsExactly("org/repo1")
        assertThat(result.exceptedRepos).containsExactly("org/repo4")
        assertThat(result.oversight[OversightSections.UNREADABLE]).containsExactly("org/repo5 (github.com): FORBIDDEN", "org/repo6 (github.com): DISABLED")
    }

    @Test
    fun `an expired exception does not suppress the mail`() {
        fixture.repo(1, critical = 1)
        fixture.exceptions.add(GithubRepoAlertException(id = 1, githubRepositoryId = 1, reason = "old", expirationDate = Instant.now().minusSeconds(60), createdBy = "a"))

        val result = fixture.service.preview(fixture.request("digest"), "tester")

        assertThat(result.exceptedRepos).isEmpty()
        assertThat(result.ownerMails).isEqualTo(1)
    }

    // ------------------------------------------------------------ NON_DECREASE

    @Test
    fun `non-decrease uses the 30-day baseline and skips improving and history-less repos`() {
        fixture.repo(1, critical = 2, high = 2)
        fixture.repo(2, critical = 1, high = 0)
        fixture.repo(3, critical = 1, high = 0)
        fixture.snapshot(1, critical = 2, high = 2, daysAgo = 35)
        fixture.snapshot(2, critical = 5, high = 5, daysAgo = 35)
        admin()

        val result = fixture.service.preview(fixture.request("non-decrease"), "tester")

        assertThat(result.mails.filter { it.kind == "OWNER" }.flatMap { it.repositories }).containsExactly("org/repo1")
        val forced = fixture.service.preview(fixture.request("non-decrease", force = true), "tester")
        assertThat(forced.mails.filter { it.kind == "OWNER" }.flatMap { it.repositories }).containsExactlyInAnyOrder("org/repo1", "org/repo2", "org/repo3")
    }

    @Test
    fun `non-decrease sends one mail per owner covering all their repos`() {
        fixture.repo(1, critical = 1, recipients = "one@corp.example,two@corp.example")
        fixture.repo(2, critical = 1, recipients = "two@corp.example")
        fixture.snapshot(1, critical = 1, high = 0, daysAgo = 40); fixture.snapshot(2, critical = 1, high = 0, daysAgo = 40)

        val result = fixture.service.send(fixture.request("non-decrease"), "tester")

        assertThat(result.sent).isEqualTo(2)
        assertThat(fixture.sent).containsExactlyInAnyOrder("one@corp.example", "two@corp.example")
        assertThat(fixture.store.rows.values.first { it.recipient == "two@corp.example" }.repoIds).isEqualTo("1,2")
    }

    // ------------------------------------------------------------- NEW_CRITICAL

    @Test
    fun `new-critical lists only critical alerts first seen after the previous successful send`() {
        fixture.repo(1, critical = 2, high = 1)
        fixture.alert(1, 1, "critical", firstSeenDaysAgo = 10)
        fixture.alert(1, 2, "critical", firstSeenDaysAgo = 2)
        fixture.alert(1, 3, "high", firstSeenDaysAgo = 1)
        fixture.store.rows["prev"] = GithubRepoNotification(
            id = 50, eventKey = "prev", policy = "NEW_CRITICAL", period = "old", recipient = "a@corp.example", kind = "OWNER",
            status = "SENT", sentAt = LocalDateTime.now(ZoneOffset.UTC).minusDays(5)
        )

        val text = fixture.planner.plan(fixture.service.query(fixture.request("new-critical")), fixture.now).ownerMails.single().text

        assertThat(text).contains("1 critical alert(s) appeared").contains("pkg2").doesNotContain("pkg1 ").doesNotContain("pkg3")
    }

    @Test
    fun `new-critical without an earlier send takes every open critical alert and its period is the send id`() {
        fixture.repo(1, critical = 1)
        fixture.alert(1, 1, "critical", firstSeenDaysAgo = 100)

        val result = fixture.service.send(fixture.request("new-critical"), "tester")

        assertThat(result.sent).isEqualTo(1)
        assertThat(result.period).isEqualTo(result.sendId)
        val again = fixture.service.send(fixture.request("new-critical"), "tester")
        assertThat(again.period).isNotEqualTo(result.period)
    }

    // ---------------------------------------------------------------- oversight

    @Test
    fun `oversight goes to enabled ADMIN and SECCHAMPION users whose domain passes and to nobody else`() {
        fixture.repo(1, critical = 1, recipients = null)
        admin("root@corp.example")
        fixture.staffMember("champ@corp.example", User.Role.SECCHAMPION)
        fixture.staffMember("both@corp.example", User.Role.ADMIN, User.Role.SECCHAMPION)
        fixture.staffMember("gone@corp.example", User.Role.ADMIN, enabled = false)
        fixture.staffMember("user@corp.example", User.Role.USER)
        fixture.staffMember("outsider@other.example", User.Role.ADMIN)

        val result = fixture.service.send(fixture.request("digest", allowedDomains = listOf("corp.example")), "tester")

        assertThat(result.oversightRecipients).containsExactly("both@corp.example", "champ@corp.example", "root@corp.example")
        assertThat(result.oversightUndeliverable).isFalse()
        assertThat(result.unownedRepos).containsExactly("org/repo1")
        assertThat(fixture.sent).containsExactlyInAnyOrder("both@corp.example", "champ@corp.example", "root@corp.example")
    }

    @Test
    fun `oversight is undeliverable when no admin address passes the filter`() {
        fixture.repo(1, critical = 1, recipients = null)
        admin("root@other.example")

        val result = fixture.service.send(fixture.request("digest", allowedDomains = listOf("corp.example")), "tester")

        assertThat(result.oversightUndeliverable).isTrue()
        assertThat(result.oversightMails).isZero()
        assertThat(fixture.sent).isEmpty()
    }

    @Test
    fun `oversight mentions the best suggestion and rejected domains name only the domains`() {
        fixture.repo(1, critical = 1, recipients = null)
        fixture.contactRows.add(
            com.secman.domain.GithubRepoContact(
                id = 1, githubRepositoryId = 1, email = "dev@corp.example", source = com.secman.domain.GithubContactSource.CODEOWNERS,
                confidence = com.secman.domain.GithubContactConfidence.HIGH, evidenceKey = "codeowners.catch_all",
                lastSeenAt = Instant.now(), firstSeenAt = Instant.now()
            )
        )
        fixture.repos[0].ownerDiscoveredAt = Instant.now().minusSeconds(60)
        fixture.repo(2, critical = 1, recipients = "x@gone.example")
        admin()

        val result = fixture.service.preview(fixture.request("digest", allowedDomains = listOf("corp.example")), "tester")

        assertThat(result.oversight[OversightSections.UNOWNED]!!.single()).contains("org/repo1").contains("best candidate dev@corp.example, CODEOWNERS, HIGH")
        assertThat(result.oversight[OversightSections.REJECTED]).containsExactly("org/repo2 (github.com): gone.example")
        assertThat(result.oversight.values.flatten().joinToString()).doesNotContain("x@gone.example")
    }

    @Test
    fun `an invalid owner property and a stagnating repo reach oversight`() {
        fixture.repo(1, critical = 1).ownerPropertyInvalid = true
        fixture.snapshot(1, critical = 1, high = 0, daysAgo = 70)
        admin()

        val result = fixture.service.preview(fixture.request("digest"), "tester")

        assertThat(result.oversight[OversightSections.INVALID_PROPERTY]).containsExactly("org/repo1 (github.com)")
        assertThat(result.oversight[OversightSections.NOT_IMPROVING]).containsExactly("org/repo1 (github.com): 1 open now, 1 60+ days ago")
    }

    // ------------------------------------------------------------ domain filter

    @Test
    fun `the per-call list and the server ceiling intersect and an empty list allows nothing`() {
        val capped = NotificationFixture(ceiling = "b.example, c.example")
        capped.repo(1, critical = 1, recipients = "x@a.example,y@b.example,z@c.example")
        capped.staffMember("root@b.example", User.Role.ADMIN)

        val result = capped.service.preview(capped.request("digest", allowedDomains = listOf("A.example", "b.example")), "tester")
        assertThat(result.mails.filter { it.kind == "OWNER" }.map { it.recipient }).containsExactly("y@b.example")

        val none = capped.service.preview(capped.request("digest", allowedDomains = emptyList()), "tester")
        assertThat(none.ownerMails).isZero()
        assertThat(none.unownedRepos).containsExactly("org/repo1")
        assertThat(none.oversightUndeliverable).isTrue()

        val ceilingOnly = capped.service.preview(capped.request("digest"), "tester")
        assertThat(ceilingOnly.mails.filter { it.kind == "OWNER" }.map { it.recipient }).containsExactlyInAnyOrder("y@b.example", "z@c.example")
    }

    @Test
    fun `subdomains are not implied and a malformed domain is refused`() {
        fixture.repo(1, critical = 1, recipients = "x@mail.corp.example")
        assertThat(fixture.service.preview(fixture.request("digest", allowedDomains = listOf("corp.example")), "t").ownerMails).isZero()
        assertThatThrownBy { fixture.service.preview(fixture.request("digest", allowedDomains = listOf("corp.example/evil")), "t") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    // ------------------------------------------------------------------- outbox

    @Test
    fun `an identical second send in the same period sends nothing`() {
        fixture.repo(1, critical = 1)
        fixture.alert(1, 1, "critical")

        val first = fixture.service.send(fixture.request("digest"), "tester")
        val second = fixture.service.send(fixture.request("digest"), "tester")

        assertThat(first.sent).isEqualTo(1)
        assertThat(second.sent).isZero()
        assertThat(second.alreadySent).isEqualTo(1)
        assertThat(fixture.sent).hasSize(1)
        assertThat(fixture.store.rows.values.single().bodyText).isNull()
    }

    @Test
    fun `changed content in the same week is a new event`() {
        fixture.repo(1, critical = 1).also { fixture.alert(1, 1, "critical") }
        fixture.service.send(fixture.request("digest"), "tester")
        fixture.repos[0].criticalCount = 2
        fixture.alert(1, 2, "critical")

        assertThat(fixture.service.send(fixture.request("digest"), "tester").sent).isEqualTo(1)
        assertThat(fixture.sent).hasSize(2)
    }

    @Test
    fun `event keys are stable, order independent and differ by recipient period and content`() {
        val base = GithubNotificationOutbox.eventKey(NotificationPolicy.DIGEST, "a@corp.example", "2026-W51", listOf(2, 1), "fp")
        assertThat(base).hasSize(64)
        assertThat(GithubNotificationOutbox.eventKey(NotificationPolicy.DIGEST, "A@corp.example", "2026-W51", listOf(1, 2), "fp")).isEqualTo(base)
        assertThat(GithubNotificationOutbox.eventKey(NotificationPolicy.DIGEST, "b@corp.example", "2026-W51", listOf(1, 2), "fp")).isNotEqualTo(base)
        assertThat(GithubNotificationOutbox.eventKey(NotificationPolicy.DIGEST, "a@corp.example", "2026-W52", listOf(1, 2), "fp")).isNotEqualTo(base)
        assertThat(GithubNotificationOutbox.eventKey(NotificationPolicy.DIGEST, "a@corp.example", "2026-W51", listOf(1, 2), "other")).isNotEqualTo(base)
        assertThat(GithubNotificationOutbox.eventKey(NotificationPolicy.NEW_CRITICAL, "a@corp.example", "2026-W51", listOf(1, 2), "fp")).isNotEqualTo(base)
    }

    @Test
    fun `the iso week period uses the week based year`() {
        assertThat(isoWeekPeriod(Instant.parse("2026-12-21T10:00:00Z"))).isEqualTo("2026-W52")
        assertThat(isoWeekPeriod(Instant.parse("2027-01-01T10:00:00Z"))).isEqualTo("2026-W53")
    }

    @Test
    fun `a failed send is marked FAILED and retryFailed resends it within the attempt cap`() {
        fixture.repo(1, critical = 1).also { fixture.alert(1, 1, "critical") }
        fixture.accept = false

        val first = fixture.service.send(fixture.request("digest"), "tester")
        assertThat(first.failed).isEqualTo(1)
        assertThat(first.status).isEqualTo("FAILURE")
        assertThat(fixture.store.rows.values.single().status).isEqualTo("FAILED")
        assertThat(fixture.store.rows.values.single().detail).isEqualTo("NOT_ACCEPTED")
        assertThat(fixture.service.send(fixture.request("digest"), "tester").skippedFailed).isEqualTo(1)

        fixture.accept = true
        val retried = fixture.service.send(NotificationRequest(policy = "digest", retryFailed = true), "tester")
        assertThat(retried.sent).isEqualTo(1)
        assertThat(retried.retried).isEqualTo(1)
        assertThat(fixture.store.rows.values.single().status).isEqualTo("SENT")
        assertThat(fixture.store.rows.values.single().bodyHtml).isNull()
    }

    @Test
    fun `retryFailed stops after five attempts and respects the domain filter`() {
        fixture.repo(1, critical = 1).also { fixture.alert(1, 1, "critical") }
        fixture.accept = false
        fixture.service.send(fixture.request("digest"), "tester")
        repeat(4) { fixture.service.send(NotificationRequest(policy = "digest", retryFailed = true), "tester") }
        assertThat(fixture.store.rows.values.single().attempts).isEqualTo(5)

        fixture.accept = true
        val capped = fixture.service.send(NotificationRequest(policy = "digest", retryFailed = true), "tester")
        assertThat(capped.sent).isZero()
        assertThat(fixture.sent).isEmpty()

        val other = NotificationFixture()
        other.repo(1, critical = 1).also { other.alert(1, 1, "critical") }
        other.accept = false
        other.service.send(other.request("digest"), "tester")
        other.accept = true
        val filtered = other.service.send(NotificationRequest(policy = "digest", retryFailed = true, allowedDomains = listOf("other.example")), "tester")
        assertThat(filtered.sent).isZero()
        assertThat(filtered.skippedFailed).isEqualTo(1)
    }

    @Test
    fun `a dry run writes nothing and plans exactly what the send mails`() {
        fixture.repo(1, critical = 1).also { fixture.alert(1, 1, "critical") }
        fixture.repo(2, critical = 1, recipients = null)
        admin()

        val preview = fixture.service.preview(fixture.request("digest"), "tester")
        assertThat(fixture.store.rows).isEmpty()
        assertThat(fixture.sent).isEmpty()

        val send = fixture.service.send(fixture.request("digest"), "tester")
        assertThat(send.mails.map { it.recipient to it.subject }).isEqualTo(preview.mails.map { it.recipient to it.subject })
        assertThat(send.reposSelected).isEqualTo(preview.reposSelected)
        assertThat(preview.status).isEqualTo("DRY_RUN")
        assertThat(preview.mails.map { it.status }.toSet()).containsExactly("WOULD_SEND")
    }

    @Test
    fun `only one repository can be selected`() {
        fixture.repo(1, critical = 1); fixture.repo(2, critical = 1, recipients = "two@corp.example")
        val result = fixture.service.preview(NotificationRequest(policy = "digest", onlyRepositoryId = 2), "t")
        assertThat(result.mails.map { it.recipient }).containsExactly("two@corp.example")
    }

    @Test
    fun `the log lists rows newest first and filters by policy and status`() {
        fixture.repo(1, critical = 1).also { fixture.alert(1, 1, "critical") }
        fixture.service.send(fixture.request("digest"), "tester")

        assertThat(fixture.service.list("digest", "SENT", 0, 50).content.single().recipient).isEqualTo("owner@corp.example")
        assertThat(fixture.service.list(null, "FAILED", 0, 50).content).isEmpty()
        assertThatThrownBy { fixture.service.list("nope", null, 0, 50) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { fixture.service.list(null, null, 0, 5000) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `selection pages the repositories and batches the per-page reads`() {
        (1L..30L).forEach { fixture.repo(it, critical = 1).also { _ -> fixture.alert(it, 1, "critical") } }
        fixture.service.preview(fixture.request("digest"), "t")
        io.mockk.verify(exactly = 1) { fixture.exceptionRepository.findByGithubRepositoryIdIn(any()) }
        io.mockk.verify(exactly = 1) { fixture.alertRepository.findByGithubRepositoryIdInAndSeverityIn(any(), any()) }
        io.mockk.verify(exactly = 1) { fixture.contactRepository.findByGithubRepositoryIdIn(any()) }
        io.mockk.verify(exactly = 0) { fixture.repositoryRepository.findAll() }
    }

    @Test
    fun `an old window of snapshots is read with the 30 and 60 day cutoffs`() {
        fixture.repo(1, critical = 1)
        fixture.snapshot(1, 1, 0, daysAgo = 31)
        val cutoffs = mutableListOf<Instant>()
        io.mockk.every { fixture.snapshotRepository.findBaselines(any(), capture(cutoffs)) } returns emptyList()
        fixture.planner.plan(fixture.service.query(fixture.request("digest")), fixture.now)
        assertThat(cutoffs.map { ChronoUnit.DAYS.between(it, fixture.now) }).contains(30L, 60L)
    }
}

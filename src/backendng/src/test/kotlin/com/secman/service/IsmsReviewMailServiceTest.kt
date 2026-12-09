package com.secman.service

import com.secman.domain.IsmsManagementReview
import com.secman.domain.IsmsReviewDecision
import com.secman.domain.IsmsReviewMailKind
import com.secman.domain.IsmsReviewParticipant
import com.secman.domain.IsmsReviewStatus
import com.secman.domain.User
import com.secman.dto.IsmsDashboardDto
import com.secman.dto.IsmsReviewEmailRequest
import com.secman.dto.IsmsReviewResponseRequest
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsManagementReviewRepository
import com.secman.repository.IsmsReviewParticipantRepository
import com.secman.repository.UserRepository
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.json.JsonMapper
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.Optional
import java.util.concurrent.CompletableFuture

/** Recipient validation, state rules, template escaping and response authorization of the review mail. */
class IsmsReviewMailServiceTest {

    private val reviews = mockk<IsmsManagementReviewRepository>()
    private val participants = mockk<IsmsReviewParticipantRepository>()
    private val users = mockk<UserRepository>()
    private val dashboard = mockk<IsmsDashboardService>()
    private val email = mockk<EmailService>()
    private val json = mockk<JsonMapper>(relaxed = true)
    private val service = IsmsReviewMailService(reviews, participants, users, dashboard, json, email, EmailTemplateRenderer(), "https://secman.example")

    private val manager = User(id = 10, username = "mgr", email = "mgr@example.test", passwordHash = "x", roles = mutableSetOf(User.Role.ISMS_MANAGER))
    private val admin = User(id = 11, username = "adm", email = "adm@example.test", passwordHash = "x", roles = mutableSetOf(User.Role.ADMIN))
    private val disabledManager = User(id = 13, username = "gone", email = "gone@example.test", passwordHash = "x", roles = mutableSetOf(User.Role.ISMS_MANAGER), enabled = false)
    private lateinit var review: IsmsManagementReview

    @BeforeEach
    fun setUp() {
        review = IsmsManagementReview(id = 5, title = "Q4 <script>alert(1)</script>", reviewDate = LocalDate.of(2026, 12, 1), decisions = "Approve budget")
        every { reviews.findById(5) } returns Optional.of(review)
        every { users.findByRolesContaining(User.Role.ISMS_MANAGER) } returns listOf(manager)
        every { dashboard.dashboard() } returns emptyDashboard()
        every { users.findByIdIn(any()) } answers { listOf(manager, admin, disabledManager).filter { it.id in firstArg<Collection<Long>>() } }
        every { participants.findByReviewIdAndUserId(any(), any()) } returns Optional.empty()
        every { participants.findByReviewIdAndUserIdIn(any(), any()) } returns emptyList()
        every { participants.saveAll(any<Iterable<IsmsReviewParticipant>>()) } answers {
            firstArg<Iterable<IsmsReviewParticipant>>().onEach { it.id = 100L + it.userId }.toList()
        }
        every { participants.updateAll(any<Iterable<IsmsReviewParticipant>>()) } answers { firstArg<Iterable<IsmsReviewParticipant>>().toList() }
        every { participants.findByIdIn(any()) } answers {
            firstArg<Collection<Long>>().map { IsmsReviewParticipant(id = it, reviewId = 5, userId = it - 100) }
        }
        every { participants.update(any()) } answers { firstArg() }
    }

    @Test
    fun `a recipient without the ISMS_MANAGER role is refused`() {
        assertThatThrownBy { service.send(5, IsmsReviewEmailRequest(IsmsReviewMailKind.INVITATION, listOf(10, 11)), "champ") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageNotContaining("adm")
        verify(exactly = 0) { email.sendEmailWithInlineImages(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a disabled ISMS manager is refused like in the default list`() {
        assertThatThrownBy { service.send(5, IsmsReviewEmailRequest(IsmsReviewMailKind.INVITATION, listOf(10, 13)), "champ") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageNotContaining("gone")
        verify(exactly = 0) { email.sendEmailWithInlineImages(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an unknown recipient id is refused`() {
        assertThatThrownBy { service.send(5, IsmsReviewEmailRequest(IsmsReviewMailKind.INVITATION, listOf(10, 999)), "champ") }
            .isInstanceOf(IsmsValidationException::class.java)
    }

    @Test
    fun `more than 200 recipients are refused`() {
        val ids = (1L..201L).toList()
        assertThatThrownBy { service.send(5, IsmsReviewEmailRequest(IsmsReviewMailKind.INVITATION, ids), "champ") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("200")
    }

    @Test
    fun `invitations need a draft and minutes need a final review`() {
        review.status = IsmsReviewStatus.FINAL
        assertThatThrownBy { service.send(5, IsmsReviewEmailRequest(IsmsReviewMailKind.INVITATION, listOf(10)), "champ") }
            .isInstanceOf(IsmsValidationException::class.java)
        review.status = IsmsReviewStatus.DRAFT
        assertThatThrownBy { service.send(5, IsmsReviewEmailRequest(IsmsReviewMailKind.MINUTES, listOf(10)), "champ") }
            .isInstanceOf(IsmsValidationException::class.java)
    }

    @Test
    fun `the HTML part escapes user text while the plain text part does not`() {
        val html = slot<String>()
        val text = slot<String>()
        every { email.sendEmailWithInlineImages(any(), any(), capture(text), capture(html), any(), any(), any()) } returns CompletableFuture.completedFuture(true)

        val result = service.send(5, IsmsReviewEmailRequest(IsmsReviewMailKind.INVITATION, listOf(10), "Please <b>read</b>"), "champ")

        assertThat(result.sent).isEqualTo(1)
        assertThat(html.captured).doesNotContain("<script>").contains("&lt;script&gt;")
        assertThat(html.captured).contains("Please &lt;b&gt;read&lt;/b&gt;").contains("https://secman.example/isms/management-reviews?review=5")
        assertThat(text.captured).contains("<script>alert(1)</script>")
        assertThat(html.captured).contains("Agenda").doesNotContain("{agenda").doesNotContain("{messageBlock}")
    }

    @Test
    fun `a failed delivery is recorded as not delivered`() {
        every { email.sendEmailWithInlineImages(any(), any(), any(), any(), any(), any(), any()) } returns CompletableFuture.completedFuture(false)
        val result = service.send(5, IsmsReviewEmailRequest(IsmsReviewMailKind.INVITATION, null), "champ")
        assertThat(result.sent).isZero()
        assertThat(result.failed).isEqualTo(1)
        assertThat(result.recipients).allMatch { !it.delivered }
    }

    @Test
    fun `a response from a non participant is forbidden`() {
        every { users.findByUsername("mgr") } returns Optional.of(manager)
        assertThatThrownBy { service.respond(5, IsmsReviewResponseRequest(IsmsReviewDecision.ACKNOWLEDGED), "mgr") }
            .isInstanceOf(HttpStatusException::class.java).extracting { (it as HttpStatusException).status }.isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `a participant who lost the role is forbidden`() {
        val former = User(id = 12, username = "former", email = "f@example.test", passwordHash = "x", roles = mutableSetOf(User.Role.USER))
        every { users.findByUsername("former") } returns Optional.of(former)
        every { participants.findByReviewIdAndUserId(5, 12) } returns Optional.of(IsmsReviewParticipant(id = 1, reviewId = 5, userId = 12))
        assertThatThrownBy { service.respond(5, IsmsReviewResponseRequest(IsmsReviewDecision.ACKNOWLEDGED), "former") }
            .isInstanceOf(HttpStatusException::class.java)
    }

    @Test
    fun `a participant answers a draft but not a final review`() {
        val row = IsmsReviewParticipant(id = 1, reviewId = 5, userId = 10)
        every { users.findByUsername("mgr") } returns Optional.of(manager)
        every { participants.findByReviewIdAndUserId(5, 10) } returns Optional.of(row)

        service.respond(5, IsmsReviewResponseRequest(IsmsReviewDecision.CHANGES_REQUESTED, " more detail "), "mgr")
        assertThat(row.decision).isEqualTo(IsmsReviewDecision.CHANGES_REQUESTED)
        assertThat(row.comment).isEqualTo("more detail")
        assertThat(row.respondedAt).isNotNull()

        review.status = IsmsReviewStatus.FINAL
        assertThatThrownBy { service.respond(5, IsmsReviewResponseRequest(IsmsReviewDecision.ACKNOWLEDGED), "mgr") }
            .isInstanceOf(IsmsValidationException::class.java)
    }

    private fun emptyDashboard() = IsmsDashboardDto(
        scope = IsmsDashboardDto.ScopeSummary("APPROVED", null),
        soa = IsmsDashboardDto.SoaSummary(93, 90, 3, 10, 5, 5, 70, 11.1),
        documents = IsmsDashboardDto.DocumentSummary(4, 1, 1, 2, 0, 0),
        correctiveActions = IsmsDashboardDto.CorrectiveSummary(2, 1, 0, emptyMap()),
        audits = IsmsDashboardDto.AuditSummary(1, 0, 0, 0, null),
        objectives = IsmsDashboardDto.ObjectiveSummary(3, 2, 1, 0),
        awareness = IsmsDashboardDto.AwarenessSummary(2, 1, 50.0),
        riskTreatments = IsmsDashboardDto.TreatmentSummary(3, 1, 0),
        lastManagementReview = null,
        overdueItems = 2
    )
}

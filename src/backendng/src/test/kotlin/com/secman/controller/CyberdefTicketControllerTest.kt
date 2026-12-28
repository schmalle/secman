package com.secman.controller

import com.secman.domain.CyberdefSeverity
import com.secman.domain.CyberdefTicketStatus
import com.secman.dto.CyberdefCommentRequest
import com.secman.dto.CyberdefCreateResultDto
import com.secman.dto.CyberdefTicketPageDto
import com.secman.dto.CyberdefTransitionRequest
import com.secman.service.cyberdef.CyberdefAccountDirectory
import com.secman.service.cyberdef.CyberdefBatchCreateRequest
import com.secman.service.cyberdef.CyberdefFieldError
import com.secman.service.cyberdef.CyberdefTicketActor
import com.secman.service.cyberdef.CyberdefTicketCreateRequest
import com.secman.service.cyberdef.CyberdefTicketFields
import com.secman.service.cyberdef.CyberdefTicketFilter
import com.secman.service.cyberdef.CyberdefTicketMeta
import com.secman.service.cyberdef.CyberdefTicketQueryService
import com.secman.service.cyberdef.CyberdefTicketResult
import com.secman.service.cyberdef.CyberdefTicketService
import com.secman.service.cyberdef.CyberdefTicketSubmissionService
import com.secman.service.cyberdef.CyberdefTicketWorkflow
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Instant

/** Unit tests for the REST controller's mapping of service results to HTTP; services are mocked. */
class CyberdefTicketControllerTest {
    private val service = mockk<CyberdefTicketService>()
    private val submissions = mockk<CyberdefTicketSubmissionService>()
    private val queries = mockk<CyberdefTicketQueryService>()
    private val meta = mockk<CyberdefTicketMeta>()
    private val accounts = mockk<CyberdefAccountDirectory>()
    private val controller = CyberdefTicketController(service, submissions, queries, meta, accounts)

    private val authentication = mockk<Authentication>().also {
        every { it.name } returns "soc"
        every { it.attributes } returns mapOf("userId" to 1L, "email" to "soc@example.test")
        every { it.roles } returns listOf("CYBERDEF")
    }

    private val emptyPage = CyberdefTicketPageDto(emptyList(), 0, 0, 0, 25)

    private fun list(
        status: List<String>? = null, severity: List<String>? = null, updatedSince: String? = null, direction: String = "desc",
        page: Int = 0, size: Int = 25, sort: String = "updatedAt", q: String? = null, accountId: String? = null,
        createdByMe: Boolean = false, overdue: Boolean = false
    ) = controller.list(status, severity, accountId, createdByMe, overdue, updatedSince, q, page, size, sort, direction, authentication)

    private fun capturingList(): io.mockk.CapturingSlot<CyberdefTicketFilter> {
        val filter = slot<CyberdefTicketFilter>()
        every { queries.list(any(), capture(filter)) } returns emptyPage
        return filter
    }

    @ParameterizedTest
    @CsvSource(
        "NOT_FOUND,404", "FORBIDDEN,403", "VALIDATION_ERROR,400", "COMMENT_REQUIRED,400", "INVALID_TRANSITION,409",
        "VERSION_CONFLICT,409", "UNROUTABLE_ACCOUNT,422", "RECIPIENT_NOT_ALLOWED,422", "RATE_LIMITED,429",
        "INTERNAL_ERROR,500", "SOMETHING_NEW,400"
    )
    fun `a failed service result maps its code to the documented HTTP status`(code: String, expected: Int) {
        every { queries.detail(any(), 7) } returns CyberdefTicketResult.Failed(code, "message text")

        val response = controller.detail(7, authentication)

        assertThat(response.status.code).isEqualTo(expected)
        assertThat(response.body()).isEqualTo(mapOf("error" to code, "message" to "message text", "errors" to emptyList<CyberdefFieldError>()))
    }

    @Test
    fun `a failed result carries its field errors in the body`() {
        val errors = listOf(CyberdefFieldError("title", CyberdefFieldError.REQUIRED, "title is required"))
        every { submissions.createBatch(any(), any()) } returns CyberdefTicketResult.Failed(CyberdefTicketResult.VALIDATION_ERROR, "bad", errors)

        val response = controller.createBatch(CyberdefBatchCreateRequest(emptyList()), authentication)

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
        @Suppress("UNCHECKED_CAST")
        assertThat((response.body() as Map<String, Any>)["errors"]).isEqualTo(errors)
    }

    @ParameterizedTest
    @CsvSource(
        "NOT_FOUND,404", "FORBIDDEN,403", "VALIDATION_ERROR,400", "VERSION_CONFLICT,409", "INVALID_TRANSITION,409",
        "UNROUTABLE_ACCOUNT,422", "RECIPIENT_NOT_ALLOWED,422", "RATE_LIMITED,429", "INTERNAL_ERROR,500"
    )
    fun `a rejected create answers with the mapped status and the result as body`(code: String, expected: Int) {
        val rejected = CyberdefCreateResultDto(index = 0, outcome = "REJECTED", errorCode = code,
            errors = listOf(CyberdefFieldError("ticket", code, "no")))
        every { submissions.create(any(), any()) } returns CyberdefTicketResult.Ok(rejected)

        val response = controller.create(CyberdefTicketCreateRequest(CyberdefTicketFields()), authentication)

        assertThat(response.status.code).isEqualTo(expected)
        assertThat(response.body()).isSameAs(rejected)
    }

    @Test
    fun `a rejection without a code is a bad request`() {
        every { submissions.create(any(), any()) } returns CyberdefTicketResult.Ok(CyberdefCreateResultDto(index = 0, outcome = "REJECTED"))

        assertThat(controller.create(CyberdefTicketCreateRequest(), authentication).status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @ParameterizedTest
    @CsvSource("CREATED,201", "DUPLICATE,200", "WOULD_CREATE,200")
    fun `create answers 201 for a new ticket and 200 for a duplicate or a dry run`(outcome: String, expected: Int) {
        val created = CyberdefCreateResultDto(index = 0, outcome = outcome, ticketId = 5)
        every { submissions.create(any(), any()) } returns CyberdefTicketResult.Ok(created)

        val response = controller.create(CyberdefTicketCreateRequest(CyberdefTicketFields()), authentication)

        assertThat(response.status.code).isEqualTo(expected)
        assertThat(response.body()).isSameAs(created)
    }

    @Test
    fun `a service level refusal on create keeps the standard error body`() {
        every { submissions.create(any(), any()) } returns CyberdefTicketResult.defendersOnly

        val response = controller.create(CyberdefTicketCreateRequest(), authentication)

        assertThat(response.status).isEqualTo(HttpStatus.FORBIDDEN)
        @Suppress("UNCHECKED_CAST")
        assertThat((response.body() as Map<String, Any>)["error"]).isEqualTo("FORBIDDEN")
    }

    @Test
    fun `an unknown status filter is a bad request and the service is not called`() {
        val response = list(status = listOf("OPEN", "DELETED"))

        assertThat(response.status).isEqualTo(HttpStatus.BAD_REQUEST)
        @Suppress("UNCHECKED_CAST")
        assertThat((response.body() as Map<String, Any>)["error"]).isEqualTo("VALIDATION_ERROR")
        verify { queries wasNot io.mockk.Called }
    }

    @Test
    fun `an unknown severity filter and a bad updatedSince are bad requests without a service call`() {
        assertThat(list(severity = listOf("URGENT")).status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(list(updatedSince = "yesterday").status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(list(updatedSince = "2026-03-01").status).isEqualTo(HttpStatus.BAD_REQUEST)
        verify { queries wasNot io.mockk.Called }
    }

    @Test
    fun `comma lists and repeated parameters are merged case-insensitively`() {
        val filter = capturingList()

        list(status = listOf("open, closed", "OPEN"), severity = listOf("critical", " high ,low", ""))

        assertThat(filter.captured.statuses).containsExactlyInAnyOrder(CyberdefTicketStatus.OPEN, CyberdefTicketStatus.CLOSED)
        assertThat(filter.captured.severities).containsExactlyInAnyOrder(CyberdefSeverity.CRITICAL, CyberdefSeverity.HIGH, CyberdefSeverity.LOW)
    }

    @Test
    fun `absent or blank filters mean no restriction`() {
        val filter = capturingList()

        list(status = null, severity = listOf(" ", ","), updatedSince = "  ")

        assertThat(filter.captured.statuses).isEmpty()
        assertThat(filter.captured.severities).isEmpty()
        assertThat(filter.captured.updatedSince).isNull()
    }

    @Test
    fun `the remaining query parameters reach the service filter unchanged`() {
        val filter = capturingList()

        list(updatedSince = "2026-03-01T10:00:00Z", page = 2, size = 50, sort = "dueAt", direction = "ASC", q = "bucket",
            accountId = "123456789012", createdByMe = true, overdue = true)

        assertThat(filter.captured).isEqualTo(CyberdefTicketFilter(
            accountId = "123456789012", createdByMe = true, overdueOnly = true, updatedSince = Instant.parse("2026-03-01T10:00:00Z"),
            search = "bucket", page = 2, size = 50, sort = "dueAt", descending = false
        ))
    }

    @Test
    fun `any direction other than asc sorts descending`() {
        val filter = capturingList()

        list(direction = "sideways")
        assertThat(filter.captured.descending).isTrue()
        list(direction = "Asc")
        assertThat(filter.captured.descending).isFalse()
    }

    @Test
    fun `the list is built for the authenticated actor and answers 200 with the page`() {
        every { queries.list(CyberdefTicketActor(1, "soc", "soc@example.test", setOf("CYBERDEF")), any()) } returns emptyPage

        val response = list()

        assertThat(response.status).isEqualTo(HttpStatus.OK)
        assertThat(response.body()).isSameAs(emptyPage)
    }

    @Test
    fun `a dry run transition goes to the preview and a real one to the change`() {
        val preview = mockk<com.secman.dto.CyberdefTransitionPreviewDto>()
        every { service.previewTransition(any(), 5, "CLOSED", "c", 3L) } returns CyberdefTicketResult.Ok(preview)
        every { service.transition(any(), 5, "CLOSED", "c", 3L) } returns CyberdefTicketResult.Failed(CyberdefTicketWorkflow.INVALID_TRANSITION, "no")

        val dry = controller.transition(5, CyberdefTransitionRequest("CLOSED", "c", 3, dryRun = true), authentication)
        val real = controller.transition(5, CyberdefTransitionRequest("CLOSED", "c", 3, dryRun = false), authentication)
        val unset = controller.transition(5, CyberdefTransitionRequest("CLOSED", "c", 3), authentication)

        assertThat(dry.body()).isSameAs(preview)
        assertThat(real.status).isEqualTo(HttpStatus.CONFLICT)
        assertThat(unset.status).isEqualTo(HttpStatus.CONFLICT)
        verify(exactly = 1) { service.previewTransition(any(), 5, "CLOSED", "c", 3L) }
        verify(exactly = 2) { service.transition(any(), 5, "CLOSED", "c", 3L) }
    }

    @Test
    fun `a comment is passed on and a refusal is mapped`() {
        every { service.comment(any(), 5, "hello") } returns CyberdefTicketResult.notFound

        val response: HttpResponse<*> = controller.comment(5, CyberdefCommentRequest("hello"), authentication)

        assertThat(response.status).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `the account picker and the metadata answer 200 with the service value`() {
        every { accounts.search("pay", 5) } returns emptyList()
        every { meta.describe() } returns com.secman.dto.CyberdefTicketMetaDto(emptyList(), emptyMap(), emptyList(), 600, emptyList())

        assertThat(controller.accounts("pay", 5).status).isEqualTo(HttpStatus.OK)
        assertThat(controller.meta().status).isEqualTo(HttpStatus.OK)
        verify { accounts.search("pay", 5) }
    }

    @Test
    fun `resend and notifications map a refusal for a plain caller`() {
        every { service.resendFailed(any(), 5) } returns CyberdefTicketResult.defendersOnly
        every { queries.notifications(any(), 5) } returns CyberdefTicketResult.notFound

        assertThat(controller.resend(5, authentication).status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(controller.notifications(5, authentication).status).isEqualTo(HttpStatus.NOT_FOUND)
    }
}

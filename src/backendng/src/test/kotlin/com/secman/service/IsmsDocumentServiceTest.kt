package com.secman.service

import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentAction
import com.secman.domain.IsmsDocumentStatus
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsDocumentFileRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsDocumentVersionRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.Optional

/** Unit tests for the document lifecycle, including approver and submitter separation. */
class IsmsDocumentServiceTest {

    private val documents = mockk<IsmsDocumentRepository>()
    private val versions = mockk<IsmsDocumentVersionRepository>()
    private val files = mockk<IsmsDocumentFileRepository>()
    private val service = IsmsDocumentService(documents, versions, files, 1024 * 1024)
    private lateinit var document: IsmsDocument

    @BeforeEach
    fun setUp() {
        document = IsmsDocument(id = 3, docCode = "POL-001", title = "Information security policy", reviewIntervalMonths = 12)
        every { documents.findById(3) } returns Optional.of(document)
        every { documents.update(any()) } answers { firstArg() }
        every { versions.countByDocumentIds(any()) } returns listOf(arrayOf<Any>(3L, 1L))
        every { versions.countByDocumentId(3) } returns 1
    }

    @Test
    fun `submit needs an uploaded version`() {
        every { versions.countByDocumentId(3) } returns 0
        assertThatThrownBy { service.transition(3, IsmsDocumentAction.SUBMIT, "alice") }
            .hasMessageContaining("Upload a version")
    }

    @Test
    fun `approval by a second person sets the review dates`() {
        service.transition(3, IsmsDocumentAction.SUBMIT, "alice")
        val approved = service.transition(3, IsmsDocumentAction.APPROVE, "bob")

        assertThat(approved.status).isEqualTo(IsmsDocumentStatus.APPROVED)
        assertThat(approved.approvedBy).isEqualTo("bob")
        assertThat(approved.lastReviewedOn).isEqualTo(LocalDate.now())
        assertThat(approved.nextReviewOn).isEqualTo(LocalDate.now().plusMonths(12))
        assertThat(approved.reviewOverdue).isFalse()
    }

    @Test
    fun `the submitter cannot approve their own document`() {
        service.transition(3, IsmsDocumentAction.SUBMIT, "alice")
        assertThatThrownBy { service.transition(3, IsmsDocumentAction.APPROVE, "Alice") }
            .isInstanceOf(IsmsValidationException::class.java)
            .hasMessageContaining("submitted it")
        assertThat(document.status).isEqualTo(IsmsDocumentStatus.IN_REVIEW)
    }

    @Test
    fun `actions outside their state are refused`() {
        assertThatThrownBy { service.transition(3, IsmsDocumentAction.APPROVE, "bob") }
            .hasMessageContaining("while the document is DRAFT")
        assertThatThrownBy { service.confirmReview(3, "bob") }.isInstanceOf(IsmsValidationException::class.java)
    }

    @Test
    fun `uploads are only accepted while the document is a draft`() {
        document.status = IsmsDocumentStatus.APPROVED
        assertThatThrownBy {
            service.uploadVersion(3, "p.pdf", "%PDF-1.7".toByteArray(), "1.1", null, "alice")
        }.hasMessageContaining("while the document is APPROVED")
        verify(exactly = 0) { files.save(any()) }
    }

    @Test
    fun `an approved document past its next review date is overdue`() {
        document.status = IsmsDocumentStatus.APPROVED
        document.nextReviewOn = LocalDate.now().minusDays(1)
        assertThat(isReviewOverdue(document, LocalDate.now())).isTrue()
        document.status = IsmsDocumentStatus.RETIRED
        assertThat(isReviewOverdue(document, LocalDate.now())).isFalse()
    }
}

package com.secman.service

import com.secman.domain.IsmsScope
import com.secman.domain.IsmsScopeStatus
import com.secman.dto.IsmsDocumentVersionDto
import com.secman.dto.IsmsScopeFinding
import com.secman.dto.IsmsScopeFindingSeverity
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsScopeRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Optional

/** The shared approval call: blockers refuse it, success files the document and records the decision. */
class IsmsScopeApprovalTest {
    private val scopes = mockk<IsmsScopeRepository>(relaxed = true)
    private val assembler = mockk<IsmsScopeDocumentAssembler>(relaxed = true)
    private val completeness = mockk<IsmsScopeCompletenessService>()
    private val registers = mockk<IsmsScopeRegisterService>(relaxed = true)
    private val documentService = mockk<IsmsDocumentService>(relaxed = true)
    private val documents = mockk<IsmsDocumentRepository>(relaxed = true)
    private val renderer = mockk<IsmsScopeDocxRenderer>()

    private val service = IsmsScopeDocumentService(
        documentService, documents, IsmsAiCatalogue(), scopes, assembler, completeness, renderer, mockk(relaxed = true), registers
    )

    private fun scope() = IsmsScope(scopeStatement = "Text", version = "1.0", updatedBy = "author")

    @Test
    fun `an open blocker refuses the approval on any channel and records nothing`() {
        every { scopes.findAllOrdered() } returns listOf(scope())
        every { completeness.findingsFor(any(), any()) } returns listOf(IsmsScopeFinding("Scope", IsmsScopeFindingSeverity.BLOCKER, "The scope statement is empty"))

        assertThatThrownBy { service.approve("approver", null, null, "MCP") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("scope statement is empty")

        verify(exactly = 0) { registers.recordApproval(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { documentService.uploadVersion(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a clean approval files the document and writes the history row with the document version`() {
        val scope = scope()
        every { scopes.findAllOrdered() } returns listOf(scope)
        every { scopes.update(any<IsmsScope>()) } answers { firstArg() }
        every { completeness.findingsFor(any(), any()) } returns listOf(IsmsScopeFinding("Processes", IsmsScopeFindingSeverity.WARNING, "No process"))
        every { renderer.render(any()) } returns byteArrayOf(1)
        every { documents.findByDocCode(any()) } returns Optional.empty()
        every { documentService.create(any(), any()) } returns mockk(relaxed = true) { every { id } returns 7L }
        every { documents.findById(7L) } returns Optional.of(com.secman.domain.IsmsDocument(id = 7L, docCode = "ISMS-REC-01"))
        every { documents.update(any<com.secman.domain.IsmsDocument>()) } answers { firstArg() }
        every { documentService.uploadVersion(any(), any(), any(), any(), any(), any()) } returns mockk<IsmsDocumentVersionDto>(relaxed = true) { every { id } returns 42L }

        val result = service.approve("approver", "Approved by board", "ok", "MCP")

        assertThat(result.status).isEqualTo(IsmsScopeStatus.APPROVED)
        assertThat(result.approvedBy).isEqualTo("approver")
        verify { registers.recordApproval("1.0", "Approved by board", "ok", 42L, "approver") }
    }
}

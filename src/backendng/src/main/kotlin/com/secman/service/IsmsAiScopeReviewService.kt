package com.secman.service

import com.secman.dto.IsmsAiJobDto
import com.secman.dto.IsmsAiReviewRequest
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsDocumentVersionRepository
import jakarta.inject.Singleton

/**
 * A6: reviews the filed scope document with the existing document review job (gap findings that can
 * become corrective actions), so the scope gets the same review as any other controlled document.
 */
@Singleton
open class IsmsAiScopeReviewService(
    private val jobs: IsmsAiJobService,
    private val documents: IsmsDocumentRepository,
    private val versions: IsmsDocumentVersionRepository,
    private val catalogue: IsmsAiCatalogue
) {
    /** Starts the review of the newest version of the scope document; refuses while none has been approved yet. */
    open fun submit(request: IsmsAiReviewRequest?, actor: String): IsmsAiJobDto {
        val code = catalogue.find("scope")?.docCode ?: "ISMS-REC-01"
        val document = documents.findByDocCode(code).orElseThrow { IsmsValidationException("The scope document has not been approved yet, so there is no file to review") }
        val version = versions.findByDocumentIdOrderByUploadedAtDesc(document.id!!).firstOrNull()
            ?: throw IsmsValidationException("The scope document has no stored version to review")
        return jobs.submitReview(document.id!!, version.id!!, request, actor)
    }
}

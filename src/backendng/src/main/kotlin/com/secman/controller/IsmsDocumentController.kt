package com.secman.controller

import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsDocumentType
import com.secman.dto.IsmsDocumentDto
import com.secman.dto.IsmsDocumentRequest
import com.secman.dto.IsmsDocumentTransitionRequest
import com.secman.dto.IsmsDocumentVersionDto
import com.secman.dto.IsmsPage
import com.secman.service.IsmsDocumentFileValidator
import com.secman.service.IsmsDocumentService
import com.secman.service.IsmsExportService
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Part
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.multipart.CompletedFileUpload
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication

/** ISMS policies and documents (clauses 5.2, 7.5), including uploaded versions. */
@Controller("/api/isms/documents")
@Secured(IsmsRoles.ADMIN, IsmsRoles.SECCHAMPION, IsmsRoles.ISMS_MANAGER)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IsmsDocumentController(
    private val documentService: IsmsDocumentService,
    private val exportService: IsmsExportService
) {

    @Get
    open fun list(
        @QueryValue status: IsmsDocumentStatus?,
        @QueryValue docType: IsmsDocumentType?,
        @QueryValue search: String?,
        @QueryValue page: Int?,
        @QueryValue size: Int?
    ): IsmsPage<IsmsDocumentDto> = documentService.list(status, docType, search, page, size)

    // Declared before /{id} so "export" is never parsed as an id.
    @Get("/export")
    open fun export(authentication: Authentication): HttpResponse<ByteArray> =
        IsmsExcel.response(exportService.documents(authentication.name), exportService.filename("isms_documents"))

    @Get("/{id}")
    open fun get(@PathVariable id: Long): IsmsDocumentDto = documentService.get(id)

    @Post
    open fun create(@Body request: IsmsDocumentRequest, authentication: Authentication): HttpResponse<IsmsDocumentDto> =
        HttpResponse.created(documentService.create(request, authentication.name))

    @Put("/{id}")
    open fun update(@PathVariable id: Long, @Body request: IsmsDocumentRequest, authentication: Authentication): IsmsDocumentDto =
        documentService.update(id, request, authentication.name)

    /** Deleting is limited to DRAFT or RETIRED documents; the service enforces it. */
    @Delete("/{id}")
    open fun delete(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        documentService.delete(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Post("/{id}/transition")
    open fun transition(
        @PathVariable id: Long,
        @Body request: IsmsDocumentTransitionRequest,
        authentication: Authentication
    ): IsmsDocumentDto = documentService.transition(id, request.action, authentication.name)

    @Post("/{id}/confirm-review")
    open fun confirmReview(@PathVariable id: Long, authentication: Authentication): IsmsDocumentDto =
        documentService.confirmReview(id, authentication.name)

    @Get("/{id}/versions")
    open fun versions(@PathVariable id: Long): List<IsmsDocumentVersionDto> = documentService.listVersions(id)

    /** Reads the multipart bytes only after the declared size passes, then lets the validator check size, extension and magic bytes before anything is stored. */
    @Post("/{id}/versions", consumes = [MediaType.MULTIPART_FORM_DATA])
    open fun upload(
        @PathVariable id: Long,
        @Part("file") file: CompletedFileUpload,
        @Part("versionLabel") versionLabel: String?,
        @Part("changeNote") changeNote: String?,
        authentication: Authentication
    ): HttpResponse<IsmsDocumentVersionDto> {
        // Refuse an oversized upload on its declared size before its bytes reach the heap.
        IsmsDocumentFileValidator.validateUploadSize(file.size, documentService.maxUploadBytes)
        val version = documentService.uploadVersion(id, file.filename, file.bytes, versionLabel, changeNote, authentication.name)
        return HttpResponse.created(version)
    }

    /** Streams a stored version; the download is logged with the actor. */
    @Get("/{id}/versions/{versionId}/download")
    open fun download(@PathVariable id: Long, @PathVariable versionId: Long, authentication: Authentication): HttpResponse<ByteArray> {
        val file = documentService.download(id, versionId, authentication.name)
        // The filename was reduced to [A-Za-z0-9._ -] at upload, so it cannot break out of the header.
        return HttpResponse.ok(file.content)
            .contentType(file.contentType)
            .header("Content-Disposition", "attachment; filename=\"${file.filename}\"")
            .header("X-Content-Type-Options", "nosniff")
    }
}

/** Shared response for the ISMS Excel exports. */
object IsmsExcel {
    private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    fun response(bytes: ByteArray, filename: String): HttpResponse<ByteArray> =
        HttpResponse.ok(bytes)
            .contentType(XLSX)
            .header("Content-Disposition", "attachment; filename=\"$filename\"")
}

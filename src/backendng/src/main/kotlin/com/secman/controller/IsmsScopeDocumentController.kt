package com.secman.controller

import com.secman.domain.IsmsScopeSectionKey
import com.secman.dto.IsmsComplianceDto
import com.secman.dto.IsmsComplianceRequest
import com.secman.dto.IsmsInterfaceDto
import com.secman.dto.IsmsInterfaceRequest
import com.secman.dto.IsmsOrderRequest
import com.secman.dto.IsmsProcessDto
import com.secman.dto.IsmsProcessRequest
import com.secman.dto.IsmsScopeEntityDto
import com.secman.dto.IsmsScopeEntityRequest
import com.secman.dto.IsmsScopeExclusionDto
import com.secman.dto.IsmsScopeExclusionRequest
import com.secman.dto.IsmsScopeMetaDto
import com.secman.dto.IsmsScopeMetaRequest
import com.secman.dto.IsmsScopeReferenceDto
import com.secman.dto.IsmsScopeReferenceRequest
import com.secman.dto.IsmsScopeReviewTriggerDto
import com.secman.dto.IsmsScopeReviewTriggerRequest
import com.secman.dto.IsmsScopeRevisionDto
import com.secman.dto.IsmsScopeRevisionRequest
import com.secman.dto.IsmsScopeSectionDto
import com.secman.dto.IsmsScopeSectionRequest
import com.secman.dto.IsmsScopeSystemCategoryDto
import com.secman.dto.IsmsScopeSystemCategoryRequest
import com.secman.exception.IsmsNotFoundException
import com.secman.dto.IsmsAssetSuggestions
import com.secman.dto.IsmsScopeFinding
import com.secman.dto.IsmsScopePreview
import com.secman.service.IsmsInput
import com.secman.service.IsmsOrderKind
import com.secman.service.IsmsScopeAssetSuggestionService
import com.secman.service.IsmsScopeDocumentService
import com.secman.service.IsmsScopeRegisterService
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import org.slf4j.LoggerFactory

/**
 * Registers of the ISMS scope document (clause 4.3): metadata, chapters, processes, exclusions,
 * interfaces, obligations, references, system categories, entities, review triggers and the
 * revision history. ISMS roles only, like every ISMS controller; docs/ISMS.md, "Scope document".
 */
@Controller("/api/isms/scope")
@Secured(IsmsRoles.ADMIN, IsmsRoles.SECCHAMPION, IsmsRoles.ISMS_MANAGER)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IsmsScopeDocumentController(
    private val registers: IsmsScopeRegisterService,
    private val documentService: IsmsScopeDocumentService,
    private val assetSuggestions: IsmsScopeAssetSuggestionService
) {
    private val log = LoggerFactory.getLogger(IsmsScopeDocumentController::class.java)

    @Get("/completeness")
    open fun completeness(): List<IsmsScopeFinding> = documentService.findings()

    /** Aggregate counts from the caller's own asset scope; no AI involved and nothing stored. */
    @Get("/suggestions/assets")
    open fun assetSuggestions(authentication: Authentication): IsmsAssetSuggestions = assetSuggestions.suggest(authentication)

    @Get("/preview")
    open fun preview(): IsmsScopePreview = documentService.preview()

    /** Draft download; the cover states that the document is not approved. The file name is fixed. */
    @Get("/document.docx")
    open fun draftDocument(authentication: Authentication): HttpResponse<ByteArray> {
        val bytes = documentService.draftDocx()
        log.info("ISMS scope draft downloaded by {} (outcome=success)", IsmsInput.forLog(authentication.name))
        return HttpResponse.ok(bytes)
            .contentType(MediaType.of("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
            .header("Content-Disposition", "attachment; filename=\"isms-scope-draft.docx\"")
            .header("X-Content-Type-Options", "nosniff")
    }

    @Get("/meta")
    open fun meta(): IsmsScopeMetaDto = registers.getMeta()

    @Put("/meta")
    open fun saveMeta(@Body request: IsmsScopeMetaRequest, authentication: Authentication): IsmsScopeMetaDto =
        registers.saveMeta(request, authentication.name)

    @Get("/sections")
    open fun sections(): List<IsmsScopeSectionDto> = registers.listSections()

    /** The key is parsed here so an unknown chapter is a 404, not a server error. */
    @Put("/sections/{key}")
    open fun saveSection(@PathVariable key: String, @Body request: IsmsScopeSectionRequest, authentication: Authentication): IsmsScopeSectionDto {
        val section = IsmsScopeSectionKey.entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: throw IsmsNotFoundException("Section")
        return registers.saveSection(section, request, authentication.name)
    }

    @Get("/processes")
    open fun processes(): List<IsmsProcessDto> = registers.listProcesses()

    @Post("/processes")
    open fun createProcess(@Body request: IsmsProcessRequest, authentication: Authentication): HttpResponse<IsmsProcessDto> =
        HttpResponse.created(registers.saveProcess(null, request, authentication.name))

    @Put("/processes/{id}")
    open fun updateProcess(@PathVariable id: Long, @Body request: IsmsProcessRequest, authentication: Authentication): IsmsProcessDto =
        registers.saveProcess(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/processes/{id}")
    open fun deleteProcess(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteProcess(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/exclusions")
    open fun exclusions(): List<IsmsScopeExclusionDto> = registers.listExclusions()

    @Post("/exclusions")
    open fun createExclusion(@Body request: IsmsScopeExclusionRequest, authentication: Authentication): HttpResponse<IsmsScopeExclusionDto> =
        HttpResponse.created(registers.saveExclusion(null, request, authentication.name))

    /** Converts the legacy free-text exclusions into rows. Never runs by itself; the UI asks first. */
    @Post("/exclusions/convert-legacy")
    open fun convertLegacyExclusions(authentication: Authentication): List<IsmsScopeExclusionDto> =
        registers.convertLegacyExclusions(authentication.name)

    @Put("/exclusions/{id}")
    open fun updateExclusion(@PathVariable id: Long, @Body request: IsmsScopeExclusionRequest, authentication: Authentication): IsmsScopeExclusionDto =
        registers.saveExclusion(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/exclusions/{id}")
    open fun deleteExclusion(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteExclusion(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/interfaces")
    open fun interfaces(): List<IsmsInterfaceDto> = registers.listInterfaces()

    @Post("/interfaces")
    open fun createInterface(@Body request: IsmsInterfaceRequest, authentication: Authentication): HttpResponse<IsmsInterfaceDto> =
        HttpResponse.created(registers.saveInterface(null, request, authentication.name))

    @Put("/interfaces/{id}")
    open fun updateInterface(@PathVariable id: Long, @Body request: IsmsInterfaceRequest, authentication: Authentication): IsmsInterfaceDto =
        registers.saveInterface(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/interfaces/{id}")
    open fun deleteInterface(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteInterface(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/compliance")
    open fun compliance(): List<IsmsComplianceDto> = registers.listCompliance()

    @Post("/compliance")
    open fun createCompliance(@Body request: IsmsComplianceRequest, authentication: Authentication): HttpResponse<IsmsComplianceDto> =
        HttpResponse.created(registers.saveCompliance(null, request, authentication.name))

    @Put("/compliance/{id}")
    open fun updateCompliance(@PathVariable id: Long, @Body request: IsmsComplianceRequest, authentication: Authentication): IsmsComplianceDto =
        registers.saveCompliance(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/compliance/{id}")
    open fun deleteCompliance(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteCompliance(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/references")
    open fun references(): List<IsmsScopeReferenceDto> = registers.listReferences()

    @Post("/references")
    open fun createReference(@Body request: IsmsScopeReferenceRequest, authentication: Authentication): HttpResponse<IsmsScopeReferenceDto> =
        HttpResponse.created(registers.saveReference(null, request, authentication.name))

    @Put("/references/{id}")
    open fun updateReference(@PathVariable id: Long, @Body request: IsmsScopeReferenceRequest, authentication: Authentication): IsmsScopeReferenceDto =
        registers.saveReference(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/references/{id}")
    open fun deleteReference(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteReference(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/system-categories")
    open fun systemCategories(): List<IsmsScopeSystemCategoryDto> = registers.listSystemCategories()

    @Post("/system-categories")
    open fun createSystemCategory(@Body request: IsmsScopeSystemCategoryRequest, authentication: Authentication): HttpResponse<IsmsScopeSystemCategoryDto> =
        HttpResponse.created(registers.saveSystemCategory(null, request, authentication.name))

    @Put("/system-categories/{id}")
    open fun updateSystemCategory(@PathVariable id: Long, @Body request: IsmsScopeSystemCategoryRequest, authentication: Authentication): IsmsScopeSystemCategoryDto =
        registers.saveSystemCategory(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/system-categories/{id}")
    open fun deleteSystemCategory(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteSystemCategory(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/entities")
    open fun entities(): List<IsmsScopeEntityDto> = registers.listEntities()

    @Post("/entities")
    open fun createEntity(@Body request: IsmsScopeEntityRequest, authentication: Authentication): HttpResponse<IsmsScopeEntityDto> =
        HttpResponse.created(registers.saveEntity(null, request, authentication.name))

    @Put("/entities/{id}")
    open fun updateEntity(@PathVariable id: Long, @Body request: IsmsScopeEntityRequest, authentication: Authentication): IsmsScopeEntityDto =
        registers.saveEntity(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/entities/{id}")
    open fun deleteEntity(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteEntity(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/review-triggers")
    open fun reviewTriggers(): List<IsmsScopeReviewTriggerDto> = registers.listReviewTriggers()

    @Post("/review-triggers")
    open fun createReviewTrigger(@Body request: IsmsScopeReviewTriggerRequest, authentication: Authentication): HttpResponse<IsmsScopeReviewTriggerDto> =
        HttpResponse.created(registers.saveReviewTrigger(null, request, authentication.name))

    @Put("/review-triggers/{id}")
    open fun updateReviewTrigger(@PathVariable id: Long, @Body request: IsmsScopeReviewTriggerRequest, authentication: Authentication): IsmsScopeReviewTriggerDto =
        registers.saveReviewTrigger(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/review-triggers/{id}")
    open fun deleteReviewTrigger(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteReviewTrigger(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/revisions")
    open fun revisions(): List<IsmsScopeRevisionDto> = registers.listRevisions()

    @Post("/revisions")
    open fun createRevision(@Body request: IsmsScopeRevisionRequest, authentication: Authentication): HttpResponse<IsmsScopeRevisionDto> =
        HttpResponse.created(registers.saveManualRevision(null, request, authentication.name))

    @Put("/revisions/{id}")
    open fun updateRevision(@PathVariable id: Long, @Body request: IsmsScopeRevisionRequest, authentication: Authentication): IsmsScopeRevisionDto =
        registers.saveManualRevision(id, request, authentication.name)

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Delete("/revisions/{id}")
    open fun deleteRevision(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        registers.deleteManualRevision(id, authentication.name)
        return HttpResponse.noContent()
    }

    /**
     * Sets the row order of one register; the slug is mapped through the closed [IsmsOrderKind] set.
     * The route starts with the literal `order` so it can never be read as `/{register}/{id}`.
     */
    @Put("/order/{register}")
    open fun reorder(@PathVariable register: String, @Body request: IsmsOrderRequest, authentication: Authentication): HttpResponse<Void> {
        val kind = IsmsOrderKind.fromSlug(register) ?: throw IsmsNotFoundException("Register")
        registers.reorder(kind, request, authentication.name)
        return HttpResponse.noContent()
    }
}

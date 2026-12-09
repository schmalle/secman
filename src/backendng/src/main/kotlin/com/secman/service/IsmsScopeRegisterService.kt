package com.secman.service

import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsComplianceObligation
import com.secman.domain.IsmsEntityKind
import com.secman.domain.IsmsInterface
import com.secman.domain.IsmsObligationApplicability
import com.secman.domain.IsmsObligationKind
import com.secman.domain.IsmsOrdered
import com.secman.domain.IsmsProcess
import com.secman.domain.IsmsRevisionSource
import com.secman.domain.IsmsScopeEntity
import com.secman.domain.IsmsScopeExclusion
import com.secman.domain.IsmsScopeMeta
import com.secman.domain.IsmsScopeReference
import com.secman.domain.IsmsScopeReviewTrigger
import com.secman.domain.IsmsScopeRevision
import com.secman.domain.IsmsScopeSection
import com.secman.domain.IsmsScopeSectionKey
import com.secman.domain.IsmsScopeSystemCategory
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
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsComplianceObligationRepository
import com.secman.repository.IsmsContextIssueRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsInterestedPartyRepository
import com.secman.repository.IsmsInterfaceRepository
import com.secman.repository.IsmsObjectiveRepository
import com.secman.repository.IsmsProcessRepository
import com.secman.repository.IsmsResponsibilityRepository
import com.secman.repository.IsmsScopeEntityRepository
import com.secman.repository.IsmsScopeExclusionRepository
import com.secman.repository.IsmsScopeMetaRepository
import com.secman.repository.IsmsScopeReferenceRepository
import com.secman.repository.IsmsScopeRepository
import com.secman.repository.IsmsScopeReviewTriggerRepository
import com.secman.repository.IsmsScopeRevisionRepository
import com.secman.repository.IsmsScopeSectionRepository
import com.secman.repository.IsmsScopeSystemCategoryRepository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.LocalDate

/** The registers whose rows the user can put in order, with the path segment that names each. */
enum class IsmsOrderKind(val slug: String) {
    PROCESSES("processes"), EXCLUSIONS("exclusions"), INTERFACES("interfaces"), COMPLIANCE("compliance"),
    REFERENCES("references"), SYSTEM_CATEGORIES("system-categories"), ENTITIES("entities"),
    REVIEW_TRIGGERS("review-triggers"), CONTEXT_ISSUES("context-issues"),
    INTERESTED_PARTIES("interested-parties"), RESPONSIBILITIES("responsibilities");

    companion object {
        fun fromSlug(slug: String): IsmsOrderKind? = entries.firstOrNull { it.slug == slug }
    }
}

/**
 * Editing of the scope document registers (clause 4.3, docs/ISMS.md). Every write goes through the
 * same limits as the REST API, whoever calls it: at most [MAX_ROWS] rows per register, bounded
 * text, and every linked id must exist. Each write drops the earlier scope approval.
 */
@Singleton
open class IsmsScopeRegisterService(
    private val sections: IsmsScopeSectionRepository,
    private val metaRepository: IsmsScopeMetaRepository,
    private val processes: IsmsProcessRepository,
    private val exclusions: IsmsScopeExclusionRepository,
    private val interfaces: IsmsInterfaceRepository,
    private val obligations: IsmsComplianceObligationRepository,
    private val references: IsmsScopeReferenceRepository,
    private val categories: IsmsScopeSystemCategoryRepository,
    private val entities: IsmsScopeEntityRepository,
    private val triggers: IsmsScopeReviewTriggerRepository,
    private val revisions: IsmsScopeRevisionRepository,
    private val issues: IsmsContextIssueRepository,
    private val parties: IsmsInterestedPartyRepository,
    private val responsibilities: IsmsResponsibilityRepository,
    private val controls: IsmsControlRepository,
    private val documents: IsmsDocumentRepository,
    private val objectives: IsmsObjectiveRepository,
    private val draftMarker: IsmsScopeDraftMarker,
    private val scopeRepository: IsmsScopeRepository
) {
    private val log = LoggerFactory.getLogger(IsmsScopeRegisterService::class.java)

    companion object {
        const val MAX_ROWS = 200
        const val SCOPE_TEXT = 4000

        /** The marker for text a person still has to write; the document shows it highlighted. */
        const val OPEN_ITEM = "[to be completed]"
        private val BULLET = Regex("^[\\s\\-*\u2022]+")
        private val ORDERED = Sort.of(Sort.Order.asc("sortOrder"), Sort.Order.asc("id"))
        private val NEWEST_FIRST = Sort.of(Sort.Order.desc("revisionDate"), Sort.Order.desc("id"))
    }

    // ---- Shared mechanics ---------------------------------------------------------------------

    private fun <E : Any> rows(repository: JpaRepository<E, Long>, sort: Sort = ORDERED): List<E> =
        repository.findAll(Pageable.from(0, MAX_ROWS, sort)).content

    /** Creates or updates one row. Validation runs in [fill] before anything is written, so a bad request changes nothing. */
    private fun <E : IsmsOrdered> upsert(
        repository: JpaRepository<E, Long>, label: String, id: Long?, actor: String, create: () -> E, fill: (E) -> Unit
    ): E {
        val entity = if (id == null) create().also { it.sortOrder = IsmsInput.nextOrder(repository) } else find(repository, id, label)
        if (id == null && repository.count() >= MAX_ROWS) throw IsmsValidationException("A list holds at most $MAX_ROWS rows")
        fill(entity)
        val saved = if (id == null) repository.save(entity) else repository.update(entity)
        draftMarker.edit(actor)
        log.info("ISMS scope {} {} saved by {} (outcome=success)", label, saved.rowId(), IsmsInput.forLog(actor))
        return saved
    }

    private fun <E : Any> find(repository: JpaRepository<E, Long>, id: Long, label: String): E =
        repository.findById(id).orElseThrow { IsmsNotFoundException(label) }

    private fun <E : Any> remove(repository: JpaRepository<E, Long>, label: String, id: Long, actor: String) {
        repository.delete(find(repository, id, label))
        draftMarker.edit(actor)
        log.info("ISMS scope {} {} deleted by {} (outcome=success)", label, id, IsmsInput.forLog(actor))
    }

    private fun requireAllExist(ids: Set<Long>, what: String, count: (Set<Long>) -> Long) {
        if (ids.isNotEmpty() && count(ids) != ids.size.toLong()) throw IsmsValidationException("Unknown $what in the request")
    }

    private fun requirePartyExists(id: Long?) {
        if (id != null && !parties.existsById(id)) throw IsmsValidationException("Unknown interested party in the request")
    }

    private fun requireDocumentExists(id: Long?) {
        if (id != null && !documents.existsById(id)) throw IsmsValidationException("Unknown document in the request")
    }

    // ---- Metadata and chapters ----------------------------------------------------------------

    @Transactional
    open fun getMeta(): IsmsScopeMetaDto = metaRepository.findAll(Pageable.from(0, 1, Sort.of(Sort.Order.asc("id"))))
        .content.firstOrNull()?.let { IsmsScopeMetaDto.of(it) } ?: IsmsScopeMetaDto.empty()

    /** Creates or updates one meta; validation runs before anything is written. */
    @Transactional
    open fun saveMeta(request: IsmsScopeMetaRequest, actor: String): IsmsScopeMetaDto {
        val meta = metaRepository.findAll(Pageable.from(0, 1, Sort.of(Sort.Order.asc("id")))).content.firstOrNull() ?: IsmsScopeMeta()
        meta.authors = IsmsInput.optional(request.authors, "Authors", 1000)
        meta.ownerUnit = IsmsInput.optional(request.ownerUnit, "Owner unit")
        meta.approvingBody = IsmsInput.optional(request.approvingBody, "Approving body")
        meta.reviewCycle = IsmsInput.optional(request.reviewCycle, "Review cycle")
        meta.classification = request.classification ?: IsmsClassification.INTERNAL
        meta.organisationName = IsmsInput.optional(request.organisationName, "Organisation name")
        meta.ismsUnitName = IsmsInput.optional(request.ismsUnitName, "ISMS unit name")
        meta.updatedBy = actor
        meta.updatedAt = Instant.now()
        val saved = if (meta.id == null) metaRepository.save(meta) else metaRepository.update(meta)
        draftMarker.edit(actor)
        log.info("ISMS scope metadata saved by {} (outcome=success)", IsmsInput.forLog(actor))
        return IsmsScopeMetaDto.of(saved)
    }

    /** Every chapter key, with its text or null, so the UI never has to guess which keys exist. */
    @Transactional
    open fun listSections(): List<IsmsScopeSectionDto> {
        val stored = sections.findAll(Pageable.from(0, IsmsScopeSectionKey.entries.size)).content.associateBy { it.sectionKey }
        return IsmsScopeSectionKey.entries.map { IsmsScopeSectionDto.of(it, stored[it]) }
    }

    /** Creates or updates one section; validation runs before anything is written. */
    @Transactional
    open fun saveSection(key: IsmsScopeSectionKey, request: IsmsScopeSectionRequest, actor: String): IsmsScopeSectionDto {
        val section = sections.findBySectionKey(key).orElseGet { IsmsScopeSection(sectionKey = key) }
        section.body = IsmsInput.optional(request.body, "Section text", SCOPE_TEXT)
        section.updatedBy = actor
        section.updatedAt = Instant.now()
        val saved = if (section.id == null) sections.save(section) else sections.update(section)
        draftMarker.edit(actor)
        log.info("ISMS scope section {} saved by {} (outcome=success)", key, IsmsInput.forLog(actor))
        return IsmsScopeSectionDto.of(key, saved)
    }

    // ---- Processes ------------------------------------------------------------------------------

    @Transactional
    open fun listProcesses(): List<IsmsProcessDto> = rows(processes).map { IsmsProcessDto.of(it) }

    /** Creates or updates one process; validation runs before anything is written. */
    @Transactional
    open fun saveProcess(id: Long?, request: IsmsProcessRequest, actor: String): IsmsProcessDto {
        val objectiveIds = IsmsInput.ids(request.objectiveIds, "objective links")
        requireAllExist(objectiveIds, "objective") { objectives.countByIdIn(it) }
        return IsmsProcessDto.of(upsert(processes, "process", id, actor, { IsmsProcess() }) {
            it.area = IsmsInput.required(request.area, "Area", 100)
            it.name = IsmsInput.required(request.name, "Process name")
            it.purpose = IsmsInput.optional(request.purpose, "Purpose", SCOPE_TEXT)
            it.owner = IsmsInput.optional(request.owner, "Owner")
            it.inScope = request.inScope ?: true
            it.objectiveIds = objectiveIds.toMutableSet()
        })
    }

    @Transactional
    open fun deleteProcess(id: Long, actor: String) = remove(processes, "Process", id, actor)

    // ---- Exclusions -----------------------------------------------------------------------------

    @Transactional
    open fun listExclusions(): List<IsmsScopeExclusionDto> = rows(exclusions).map { IsmsScopeExclusionDto.of(it) }

    /** An exclusion without a justification is refused: clause 4.3 requires the reason. */
    @Transactional
    open fun saveExclusion(id: Long?, request: IsmsScopeExclusionRequest, actor: String): IsmsScopeExclusionDto {
        val controlIds = IsmsInput.ids(request.controlIds, "control links")
        requireAllExist(controlIds, "control") { controls.countByIdIn(it) }
        return IsmsScopeExclusionDto.of(upsert(exclusions, "exclusion", id, actor, { IsmsScopeExclusion() }) {
            it.item = IsmsInput.required(request.item, "Excluded item")
            it.justification = IsmsInput.required(request.justification, "Justification", SCOPE_TEXT)
            it.controlIds = controlIds.toMutableSet()
        })
    }

    @Transactional
    open fun deleteExclusion(id: Long, actor: String) = remove(exclusions, "Exclusion", id, actor)

    /**
     * Turns the legacy free-text exclusions into rows, one per non-empty line, on request only. The
     * justification is left as the open-item marker so the completeness check blocks approval until
     * a person has written it. The legacy text is cleared, so nothing is listed twice.
     */
    @Transactional
    open fun convertLegacyExclusions(actor: String): List<IsmsScopeExclusionDto> {
        val lines = scopeRepository.findAllOrdered().firstOrNull()?.exclusions.orEmpty().lines()
            .map { BULLET.replace(it, "").trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) throw IsmsValidationException("There is no legacy exclusion text to convert")
        if (exclusions.count() + lines.size > MAX_ROWS) throw IsmsValidationException("A list holds at most $MAX_ROWS rows")
        if (lines.any { it.length > IsmsInput.SHORT_TEXT }) throw IsmsValidationException("A legacy line is longer than ${IsmsInput.SHORT_TEXT} characters; split it first")
        var order = IsmsInput.nextOrder(exclusions)
        val created = lines.map { exclusions.save(IsmsScopeExclusion(item = it, justification = OPEN_ITEM, sortOrder = order++)) }
        draftMarker.edit(actor) { it.exclusions = null }
        log.info("ISMS scope converted {} legacy exclusion lines by {} (outcome=success)", created.size, IsmsInput.forLog(actor))
        return created.map { IsmsScopeExclusionDto.of(it) }
    }

    // ---- Interfaces -----------------------------------------------------------------------------

    @Transactional
    open fun listInterfaces(): List<IsmsInterfaceDto> = rows(interfaces).map { IsmsInterfaceDto.of(it) }

    /** Creates or updates one interface; validation runs before anything is written. */
    @Transactional
    open fun saveInterface(id: Long?, request: IsmsInterfaceRequest, actor: String): IsmsInterfaceDto {
        requirePartyExists(request.partyId)
        requireDocumentExists(request.documentId)
        return IsmsInterfaceDto.of(upsert(interfaces, "interface", id, actor, { IsmsInterface() }) {
            it.name = IsmsInput.required(request.name, "Interface name")
            it.description = IsmsInput.optional(request.description, "Description", SCOPE_TEXT)
            it.responsibility = IsmsInput.optional(request.responsibility, "Responsibility", SCOPE_TEXT)
            it.partyId = request.partyId
            it.documentId = request.documentId
        })
    }

    @Transactional
    open fun deleteInterface(id: Long, actor: String) = remove(interfaces, "Interface", id, actor)

    // ---- Compliance obligations -----------------------------------------------------------------

    @Transactional
    open fun listCompliance(): List<IsmsComplianceDto> = rows(obligations).map { IsmsComplianceDto.of(it) }

    /** A new obligation starts as TO_CONFIRM: legal applicability is a human decision, never a default. */
    @Transactional
    open fun saveCompliance(id: Long?, request: IsmsComplianceRequest, actor: String): IsmsComplianceDto {
        requirePartyExists(request.partyId)
        return IsmsComplianceDto.of(upsert(obligations, "obligation", id, actor, { IsmsComplianceObligation() }) {
            it.name = IsmsInput.required(request.name, "Obligation name")
            it.kind = request.kind ?: IsmsObligationKind.LEGAL
            it.applicability = request.applicability ?: IsmsObligationApplicability.TO_CONFIRM
            it.note = IsmsInput.optional(request.note, "Note", SCOPE_TEXT)
            it.partyId = request.partyId
        })
    }

    @Transactional
    open fun deleteCompliance(id: Long, actor: String) = remove(obligations, "Obligation", id, actor)

    // ---- Reference documents --------------------------------------------------------------------

    @Transactional
    open fun listReferences(): List<IsmsScopeReferenceDto> = rows(references).map { IsmsScopeReferenceDto.of(it) }

    /** A reference names either a register document or an external title, never both and never neither. */
    @Transactional
    open fun saveReference(id: Long?, request: IsmsScopeReferenceRequest, actor: String): IsmsScopeReferenceDto {
        val title = IsmsInput.optional(request.externalTitle, "External title")
        if ((request.documentId == null) == (title == null)) {
            throw IsmsValidationException("Name either a register document or an external title")
        }
        requireDocumentExists(request.documentId)
        return IsmsScopeReferenceDto.of(upsert(references, "reference", id, actor, { IsmsScopeReference() }) {
            it.documentId = request.documentId
            it.externalTitle = title
            it.externalVersion = IsmsInput.optional(request.externalVersion, "External version", 100)
            it.content = IsmsInput.optional(request.content, "Content", SCOPE_TEXT)
        })
    }

    @Transactional
    open fun deleteReference(id: Long, actor: String) = remove(references, "Reference", id, actor)

    // ---- System categories, entities, review triggers -------------------------------------------

    @Transactional
    open fun listSystemCategories(): List<IsmsScopeSystemCategoryDto> = rows(categories).map { IsmsScopeSystemCategoryDto.of(it) }

    /** Creates or updates one system category; validation runs before anything is written. */
    @Transactional
    open fun saveSystemCategory(id: Long?, request: IsmsScopeSystemCategoryRequest, actor: String): IsmsScopeSystemCategoryDto =
        IsmsScopeSystemCategoryDto.of(upsert(categories, "system category", id, actor, { IsmsScopeSystemCategory() }) {
            it.name = IsmsInput.required(request.name, "Category name")
            it.description = IsmsInput.optional(request.description, "Description", SCOPE_TEXT)
        })

    @Transactional
    open fun deleteSystemCategory(id: Long, actor: String) = remove(categories, "System category", id, actor)

    @Transactional
    open fun listEntities(): List<IsmsScopeEntityDto> = rows(entities).map { IsmsScopeEntityDto.of(it) }

    /** Creates or updates one entity; validation runs before anything is written. */
    @Transactional
    open fun saveEntity(id: Long?, request: IsmsScopeEntityRequest, actor: String): IsmsScopeEntityDto =
        IsmsScopeEntityDto.of(upsert(entities, "entity", id, actor, { IsmsScopeEntity() }) {
            it.name = IsmsInput.required(request.name, "Name")
            it.kind = request.kind ?: IsmsEntityKind.LEGAL_ENTITY
            it.note = IsmsInput.optional(request.note, "Note", SCOPE_TEXT)
        })

    @Transactional
    open fun deleteEntity(id: Long, actor: String) = remove(entities, "Entity", id, actor)

    @Transactional
    open fun listReviewTriggers(): List<IsmsScopeReviewTriggerDto> = rows(triggers).map { IsmsScopeReviewTriggerDto.of(it) }

    /** Creates or updates one review trigger; validation runs before anything is written. */
    @Transactional
    open fun saveReviewTrigger(id: Long?, request: IsmsScopeReviewTriggerRequest, actor: String): IsmsScopeReviewTriggerDto =
        IsmsScopeReviewTriggerDto.of(upsert(triggers, "review trigger", id, actor, { IsmsScopeReviewTrigger() }) {
            it.triggerText = IsmsInput.required(request.text, "Trigger text", SCOPE_TEXT)
        })

    @Transactional
    open fun deleteReviewTrigger(id: Long, actor: String) = remove(triggers, "Review trigger", id, actor)

    // ---- Revision history -----------------------------------------------------------------------

    @Transactional
    open fun listRevisions(): List<IsmsScopeRevisionDto> = rows(revisions, NEWEST_FIRST).map { IsmsScopeRevisionDto.of(it) }

    /** Records an older version by hand. Approvals write their own rows and cannot be edited or deleted here. */
    @Transactional
    open fun saveManualRevision(id: Long?, request: IsmsScopeRevisionRequest, actor: String): IsmsScopeRevisionDto {
        val revision = if (id == null) IsmsScopeRevision() else requireManual(find(revisions, id, "Revision"))
        if (id == null && revisions.count() >= MAX_ROWS) throw IsmsValidationException("A list holds at most $MAX_ROWS rows")
        revision.version = IsmsInput.required(request.version, "Version", 50)
        revision.revisionDate = IsmsInput.present(request.revisionDate, "Revision date")
        revision.decision = IsmsInput.optional(request.decision, "Decision")
        revision.decisionComment = IsmsInput.optional(request.comment, "Comment", SCOPE_TEXT)
        revision.source = IsmsRevisionSource.MANUAL
        revision.createdBy = revision.createdBy ?: actor
        val saved = if (id == null) revisions.save(revision) else revisions.update(revision)
        draftMarker.edit(actor)
        log.info("ISMS scope revision {} saved by {} (outcome=success)", saved.id, IsmsInput.forLog(actor))
        return IsmsScopeRevisionDto.of(saved)
    }

    /** Deletes the row and answers 204; 404 when it does not exist. */
    @Transactional
    open fun deleteManualRevision(id: Long, actor: String) {
        requireManual(find(revisions, id, "Revision"))
        remove(revisions, "Revision", id, actor)
    }

    private fun requireManual(revision: IsmsScopeRevision): IsmsScopeRevision {
        if (revision.source != IsmsRevisionSource.MANUAL) throw IsmsValidationException("Approval history cannot be changed")
        return revision
    }

    /** Appends the history line of an approval. Called by the approval itself, never from a request. */
    @Transactional
    open fun recordApproval(version: String, decision: String?, comment: String?, documentVersionId: Long?, actor: String) {
        revisions.save(
            IsmsScopeRevision(
                version = version, revisionDate = LocalDate.now(), decision = decision, decisionComment = comment,
                source = IsmsRevisionSource.APPROVAL, documentVersionId = documentVersionId, createdBy = actor
            )
        )
    }

    // ---- Order ----------------------------------------------------------------------------------

    /** Puts the named rows first, in the given order; rows not named keep their relative order behind them. */
    @Transactional
    open fun reorder(kind: IsmsOrderKind, request: IsmsOrderRequest, actor: String) {
        val ids = request.ids.orEmpty()
        if (ids.size > MAX_ROWS || ids.toSet().size != ids.size || ids.any { it <= 0 }) {
            throw IsmsValidationException("The order must list each row at most once")
        }
        when (kind) {
            IsmsOrderKind.PROCESSES -> applyOrder(processes, ids)
            IsmsOrderKind.EXCLUSIONS -> applyOrder(exclusions, ids)
            IsmsOrderKind.INTERFACES -> applyOrder(interfaces, ids)
            IsmsOrderKind.COMPLIANCE -> applyOrder(obligations, ids)
            IsmsOrderKind.REFERENCES -> applyOrder(references, ids)
            IsmsOrderKind.SYSTEM_CATEGORIES -> applyOrder(categories, ids)
            IsmsOrderKind.ENTITIES -> applyOrder(entities, ids)
            IsmsOrderKind.REVIEW_TRIGGERS -> applyOrder(triggers, ids)
            IsmsOrderKind.CONTEXT_ISSUES -> applyOrder(issues, ids)
            IsmsOrderKind.INTERESTED_PARTIES -> applyOrder(parties, ids)
            IsmsOrderKind.RESPONSIBILITIES -> applyOrder(responsibilities, ids)
        }
        draftMarker.edit(actor)
        log.info("ISMS scope order of {} changed by {} (outcome=success)", kind.slug, IsmsInput.forLog(actor))
    }

    private fun <E : IsmsOrdered> applyOrder(repository: JpaRepository<E, Long>, ids: List<Long>) {
        val current = rows(repository)
        val byId = current.associateBy { it.rowId()!! }
        if (!byId.keys.containsAll(ids)) throw IsmsValidationException("The order names a row that does not exist")
        val ordered = ids.map { byId.getValue(it) } + current.filter { it.rowId() !in ids }
        ordered.forEachIndexed { position, row ->
            if (row.sortOrder != position) {
                row.sortOrder = position
                repository.update(row)
            }
        }
    }
}

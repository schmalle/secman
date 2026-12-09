package com.secman.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsComplianceObligation
import com.secman.domain.IsmsEntityKind
import com.secman.domain.IsmsInterface
import com.secman.domain.IsmsObligationApplicability
import com.secman.domain.IsmsObligationKind
import com.secman.domain.IsmsProcess
import com.secman.domain.IsmsRevisionSource
import com.secman.domain.IsmsScope
import com.secman.domain.IsmsScopeEntity
import com.secman.domain.IsmsScopeExclusion
import com.secman.domain.IsmsScopeMeta
import com.secman.domain.IsmsScopeReference
import com.secman.domain.IsmsScopeReviewTrigger
import com.secman.domain.IsmsScopeRevision
import com.secman.domain.IsmsScopeSection
import com.secman.domain.IsmsScopeSectionKey
import com.secman.domain.IsmsScopeSystemCategory
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.time.LocalDate

/*
 * Request and response shapes of /api/isms/scope/... (docs/ISMS.md, "Scope document"). Requests are
 * separate from the entities so a client can never set ids, ordering or audit fields. Responses
 * keep every list and nullable field (JsonInclude.ALWAYS) because the frontend types expect them.
 */

// ---- Requests --------------------------------------------------------------------------------

@Serdeable
data class IsmsScopeMetaRequest(
    val authors: String? = null,
    val ownerUnit: String? = null,
    val approvingBody: String? = null,
    val reviewCycle: String? = null,
    val classification: IsmsClassification? = null,
    val organisationName: String? = null,
    val ismsUnitName: String? = null
)

/** Body of one free-text chapter. */
@Serdeable
data class IsmsScopeSectionRequest(val body: String? = null)

/** Request body for creating or updating a process. */
@Serdeable
data class IsmsProcessRequest(
    val area: String? = null,
    val name: String? = null,
    val purpose: String? = null,
    val owner: String? = null,
    val inScope: Boolean? = null,
    val objectiveIds: List<Long>? = null
)

/** Request body for creating or updating a exclusion. */
@Serdeable
data class IsmsScopeExclusionRequest(
    val item: String? = null,
    val justification: String? = null,
    val controlIds: List<Long>? = null
)

/** Request body for creating or updating a interface. */
@Serdeable
data class IsmsInterfaceRequest(
    val name: String? = null,
    val description: String? = null,
    val responsibility: String? = null,
    val partyId: Long? = null,
    val documentId: Long? = null
)

/** Request body for creating or updating a compliance. */
@Serdeable
data class IsmsComplianceRequest(
    val name: String? = null,
    val kind: IsmsObligationKind? = null,
    val applicability: IsmsObligationApplicability? = null,
    val note: String? = null,
    val partyId: Long? = null
)

/** Request body for creating or updating a reference. */
@Serdeable
data class IsmsScopeReferenceRequest(
    val documentId: Long? = null,
    val externalTitle: String? = null,
    val externalVersion: String? = null,
    val content: String? = null
)

/** Request body for creating or updating a system category. */
@Serdeable
data class IsmsScopeSystemCategoryRequest(val name: String? = null, val description: String? = null)

/** Request body for creating or updating a entity. */
@Serdeable
data class IsmsScopeEntityRequest(val name: String? = null, val kind: IsmsEntityKind? = null, val note: String? = null)

/** Request body for creating or updating a review trigger. */
@Serdeable
data class IsmsScopeReviewTriggerRequest(val text: String? = null)

/** Request body for creating or updating a revision. */
@Serdeable
data class IsmsScopeRevisionRequest(
    val version: String? = null,
    val revisionDate: LocalDate? = null,
    val decision: String? = null,
    val comment: String? = null
)

/** The complete order of a register as ids, first to last; unknown or repeated ids are refused. */
@Serdeable
data class IsmsOrderRequest(val ids: List<Long>? = null)

// ---- Responses -------------------------------------------------------------------------------

@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeMetaDto(
    val authors: String?,
    val ownerUnit: String?,
    val approvingBody: String?,
    val reviewCycle: String?,
    val classification: IsmsClassification,
    val organisationName: String?,
    val ismsUnitName: String?,
    val updatedBy: String?,
    val updatedAt: Instant?
) {
    companion object {
        /** The empty metadata a fresh installation shows before anything is saved. */
        fun empty() = IsmsScopeMetaDto(null, null, null, null, IsmsClassification.INTERNAL, null, null, null, null)

        fun of(m: IsmsScopeMeta) = IsmsScopeMetaDto(
            m.authors, m.ownerUnit, m.approvingBody, m.reviewCycle, m.classification,
            m.organisationName, m.ismsUnitName, m.updatedBy, m.updatedAt
        )
    }
}

/** A section as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeSectionDto(val key: IsmsScopeSectionKey, val body: String?, val updatedBy: String?, val updatedAt: Instant?) {
    companion object {
        fun of(key: IsmsScopeSectionKey, s: IsmsScopeSection?) = IsmsScopeSectionDto(key, s?.body, s?.updatedBy, s?.updatedAt)
    }
}

/** A process as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsProcessDto(
    val id: Long, val area: String, val name: String, val purpose: String?, val owner: String?,
    val inScope: Boolean, val sortOrder: Int, val objectiveIds: List<Long>
) {
    companion object {
        fun of(p: IsmsProcess) = IsmsProcessDto(
            p.id!!, p.area, p.name, p.purpose, p.owner, p.inScope, p.sortOrder, p.objectiveIds.sorted()
        )
    }
}

/** A exclusion as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeExclusionDto(
    val id: Long, val item: String, val justification: String, val sortOrder: Int, val controlIds: List<Long>
) {
    companion object {
        fun of(e: IsmsScopeExclusion) = IsmsScopeExclusionDto(e.id!!, e.item, e.justification, e.sortOrder, e.controlIds.sorted())
    }
}

/** A interface as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsInterfaceDto(
    val id: Long, val name: String, val description: String?, val responsibility: String?,
    val partyId: Long?, val documentId: Long?, val sortOrder: Int
) {
    companion object {
        fun of(i: IsmsInterface) = IsmsInterfaceDto(i.id!!, i.name, i.description, i.responsibility, i.partyId, i.documentId, i.sortOrder)
    }
}

/** A compliance as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsComplianceDto(
    val id: Long, val name: String, val kind: IsmsObligationKind, val applicability: IsmsObligationApplicability,
    val note: String?, val partyId: Long?, val sortOrder: Int
) {
    companion object {
        fun of(o: IsmsComplianceObligation) = IsmsComplianceDto(o.id!!, o.name, o.kind, o.applicability, o.note, o.partyId, o.sortOrder)
    }
}

/** A reference as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeReferenceDto(
    val id: Long, val documentId: Long?, val externalTitle: String?, val externalVersion: String?,
    val content: String?, val sortOrder: Int
) {
    companion object {
        fun of(r: IsmsScopeReference) = IsmsScopeReferenceDto(r.id!!, r.documentId, r.externalTitle, r.externalVersion, r.content, r.sortOrder)
    }
}

/** A system category as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeSystemCategoryDto(val id: Long, val name: String, val description: String?, val sortOrder: Int) {
    companion object {
        fun of(c: IsmsScopeSystemCategory) = IsmsScopeSystemCategoryDto(c.id!!, c.name, c.description, c.sortOrder)
    }
}

/** A entity as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeEntityDto(val id: Long, val name: String, val kind: IsmsEntityKind, val note: String?, val sortOrder: Int) {
    companion object {
        fun of(e: IsmsScopeEntity) = IsmsScopeEntityDto(e.id!!, e.name, e.kind, e.note, e.sortOrder)
    }
}

/** A review trigger as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeReviewTriggerDto(val id: Long, val text: String, val sortOrder: Int) {
    companion object {
        fun of(t: IsmsScopeReviewTrigger) = IsmsScopeReviewTriggerDto(t.id!!, t.triggerText, t.sortOrder)
    }
}

/** A revision as the API returns it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeRevisionDto(
    val id: Long, val version: String, val revisionDate: LocalDate, val decision: String?, val comment: String?,
    val source: IsmsRevisionSource, val documentVersionId: Long?, val createdBy: String?, val createdAt: Instant?
) {
    companion object {
        fun of(r: IsmsScopeRevision) = IsmsScopeRevisionDto(
            r.id!!, r.version, r.revisionDate, r.decision, r.decisionComment, r.source, r.documentVersionId, r.createdBy, r.createdAt
        )
    }
}

/** How seriously a completeness finding counts: a BLOCKER stops approval, a WARNING does not. */
enum class IsmsScopeFindingSeverity { BLOCKER, WARNING }

/** One result of the scope document readiness check. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeFinding(val section: String, val severity: IsmsScopeFindingSeverity, val message: String)

/** The escaped HTML preview of the scope document with its readiness findings. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopePreview(val html: String, val findings: List<IsmsScopeFinding>, val approvable: Boolean)

/** Optional decision text sent with an approval. */
@Serdeable
data class IsmsScopeApprovalRequest(val decision: String? = null, val comment: String? = null)

/** Everything a client needs to read the scope document as data: the scope, every register and the readiness findings. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsScopeOverview(
    val scope: IsmsScope?,
    val meta: IsmsScopeMetaDto,
    val sections: List<IsmsScopeSectionDto>,
    val processes: List<IsmsProcessDto>,
    val exclusions: List<IsmsScopeExclusionDto>,
    val interfaces: List<IsmsInterfaceDto>,
    val obligations: List<IsmsComplianceDto>,
    val references: List<IsmsScopeReferenceDto>,
    val systemCategories: List<IsmsScopeSystemCategoryDto>,
    val entities: List<IsmsScopeEntityDto>,
    val reviewTriggers: List<IsmsScopeReviewTriggerDto>,
    val revisions: List<IsmsScopeRevisionDto>,
    val findings: List<IsmsScopeFinding>
)

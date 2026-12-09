package com.secman.service

import com.secman.domain.IsmsContextIssue
import com.secman.domain.IsmsControl
import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsInterestedParty
import com.secman.domain.IsmsObjective
import com.secman.domain.IsmsResponsibility
import com.secman.domain.IsmsScope
import com.secman.domain.IsmsScopeSectionKey
import com.secman.dto.IsmsComplianceDto
import com.secman.dto.IsmsInterfaceDto
import com.secman.dto.IsmsProcessDto
import com.secman.dto.IsmsScopeEntityDto
import com.secman.dto.IsmsScopeExclusionDto
import com.secman.dto.IsmsScopeMetaDto
import com.secman.dto.IsmsScopeReferenceDto
import com.secman.dto.IsmsScopeReviewTriggerDto
import com.secman.dto.IsmsScopeRevisionDto
import com.secman.dto.IsmsScopeSystemCategoryDto
import java.time.LocalDate

/*
 * The scope document as typed data: everything read from the registers in one snapshot, and the
 * chapters built from it. Renderers (DOCX, HTML, Markdown) and the completeness check work from
 * these types only, so they can never disagree about what the document contains.
 */

/** Every register of the scope document, read once so one call sees one consistent set of rows. */
data class IsmsScopeSnapshot(
    val scope: IsmsScope?,
    val meta: IsmsScopeMetaDto,
    val sections: Map<IsmsScopeSectionKey, String?>,
    val processes: List<IsmsProcessDto>,
    val exclusions: List<IsmsScopeExclusionDto>,
    val interfaces: List<IsmsInterfaceDto>,
    val obligations: List<IsmsComplianceDto>,
    val references: List<IsmsScopeReferenceDto>,
    val categories: List<IsmsScopeSystemCategoryDto>,
    val entities: List<IsmsScopeEntityDto>,
    val triggers: List<IsmsScopeReviewTriggerDto>,
    val revisions: List<IsmsScopeRevisionDto>,
    val issues: List<IsmsContextIssue>,
    val parties: List<IsmsInterestedParty>,
    val responsibilities: List<IsmsResponsibility>,
    val objectives: List<IsmsObjective>,
    val controls: List<IsmsControl>,
    /** Register documents that references and interfaces point at, by id. */
    val documents: Map<Long, IsmsDocument>
)

/** The cover sheet: document control fields, already resolved to the text the cover shows. */
data class IsmsScopeCover(
    val code: String,
    val title: String,
    val version: String,
    val status: String,
    val classification: String,
    val organisation: String,
    val authors: String,
    val ownerUnit: String,
    val approvingBody: String,
    val reviewCycle: String,
    val date: LocalDate
)

/** One numbered chapter of the document. */
data class IsmsScopeChapter(val number: Int, val title: String, val blocks: List<IsmsAiBlock>)

/** The whole document: cover plus chapters in order. */
data class IsmsScopeDocumentModel(val cover: IsmsScopeCover, val chapters: List<IsmsScopeChapter>)

/** How a build labels the document: a draft download, or the approval that is being filed. */
data class IsmsScopeBuildContext(val status: String, val date: LocalDate, val pendingRevision: IsmsScopeRevisionDto? = null)

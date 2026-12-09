package com.secman.service

import com.secman.domain.IsmsControl
import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsEntityKind
import com.secman.domain.IsmsObjective
import com.secman.domain.IsmsObjectiveDirection
import com.secman.domain.IsmsObligationApplicability
import com.secman.domain.IsmsScopeSectionKey
import com.secman.dto.IsmsComplianceDto
import com.secman.repository.IsmsContextIssueRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsInterestedPartyRepository
import com.secman.repository.IsmsObjectiveRepository
import com.secman.repository.IsmsResponsibilityRepository
import com.secman.repository.IsmsScopeRepository
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.ZoneOffset

/**
 * Builds the scope document model from the registers (docs/ISMS.md, "Scope document"). Reads are
 * bounded: every register holds at most [IsmsScopeRegisterService.MAX_ROWS] rows and the controls
 * are the seeded Annex A catalogue. Text is only ever substituted literally (`${org}`, `${unit}`):
 * there is no template engine and no expression language.
 */
@Singleton
open class IsmsScopeDocumentAssembler(
    private val scopeRepository: IsmsScopeRepository,
    private val registers: IsmsScopeRegisterService,
    private val issueRepository: IsmsContextIssueRepository,
    private val partyRepository: IsmsInterestedPartyRepository,
    private val responsibilityRepository: IsmsResponsibilityRepository,
    private val objectiveRepository: IsmsObjectiveRepository,
    private val controlRepository: IsmsControlRepository,
    private val documentRepository: IsmsDocumentRepository,
    private val catalogue: IsmsAiCatalogue
) {
    private companion object {
        val CONTROL_CHARS = Regex("[\\p{Cntrl}&&[^\\t\\n]]")
        val ORDERED = Pageable.from(0, IsmsScopeRegisterService.MAX_ROWS, Sort.of(Sort.Order.asc("sortOrder"), Sort.Order.asc("id")))
        val BY_ID = Pageable.from(0, IsmsScopeRegisterService.MAX_ROWS, Sort.of(Sort.Order.asc("id")))
        const val TITLE = "ISMS Scope Document"
    }

    /** Reads every register in one transaction. */
    @Transactional
    open fun load(): IsmsScopeSnapshot {
        val references = registers.listReferences()
        val interfaces = registers.listInterfaces()
        val documentIds = (references.mapNotNull { it.documentId } + interfaces.mapNotNull { it.documentId }).toSet()
        val sectionTexts = registers.listSections().associate { it.key to it.body }
        return IsmsScopeSnapshot(
            scope = scopeRepository.findAllOrdered().firstOrNull(),
            meta = registers.getMeta(), sections = sectionTexts, processes = registers.listProcesses(),
            exclusions = registers.listExclusions(), interfaces = interfaces, obligations = registers.listCompliance(),
            references = references, categories = registers.listSystemCategories(), entities = registers.listEntities(),
            triggers = registers.listReviewTriggers(), revisions = registers.listRevisions(),
            issues = issueRepository.findAll(ORDERED).content, parties = partyRepository.findAll(ORDERED).content,
            responsibilities = responsibilityRepository.findAll(ORDERED).content,
            objectives = objectiveRepository.findAll(BY_ID).content, controls = controlRepository.findAllOrdered(),
            documents = if (documentIds.isEmpty()) emptyMap() else documentRepository.findByIdIn(documentIds).associateBy { it.id!! }
        )
    }

    /** The document for [snapshot], labelled by [build]. */
    fun assemble(snapshot: IsmsScopeSnapshot, build: IsmsScopeBuildContext): IsmsScopeDocumentModel {
        val text = Texts(snapshot)
        val chapters = listOf(
            introduction(snapshot, text), references(snapshot, text), context(snapshot, text), scope(snapshot, text),
            roles(snapshot, text), objectives(snapshot, text), compliance(snapshot, text), applicability(snapshot, text),
            review(snapshot, text, build)
        )
        return IsmsScopeDocumentModel(cover(snapshot, text, build), chapters.mapIndexed { index, (title, blocks) -> IsmsScopeChapter(index + 1, title, blocks) })
    }

    private fun cover(s: IsmsScopeSnapshot, text: Texts, build: IsmsScopeBuildContext) = IsmsScopeCover(
        code = catalogue.find("scope")?.docCode ?: "ISMS-REC-01", title = TITLE,
        version = text.orOpen(s.scope?.version), status = build.status, classification = s.meta.classification.name,
        organisation = text.orOpen(s.meta.organisationName), authors = text.orOpen(s.meta.authors),
        ownerUnit = text.orOpen(s.meta.ownerUnit), approvingBody = text.orOpen(s.meta.approvingBody),
        reviewCycle = text.orOpen(s.meta.reviewCycle), date = build.date
    )

    private fun introduction(s: IsmsScopeSnapshot, text: Texts) = "Introduction and purpose" to text.paragraphs(s.sections[IsmsScopeSectionKey.PURPOSE])

    private fun references(s: IsmsScopeSnapshot, text: Texts): Pair<String, List<IsmsAiBlock>> {
        val rows = s.references.map { ref ->
            val doc = ref.documentId?.let { s.documents[it] }
            if (doc != null) listOf("${doc.docCode} ${doc.title}", text.orOpen(ref.content), versionAndDate(doc))
            else listOf(text.orOpen(ref.externalTitle), text.orOpen(ref.content), text.orOpen(ref.externalVersion))
        }
        val lastChange = s.controls.mapNotNull { it.updatedAt }.maxOrNull()?.atZone(ZoneOffset.UTC)?.toLocalDate()?.toString() ?: "-"
        val soa = listOf("Statement of Applicability", "Applicability and justification of the ISO/IEC 27001:2022 Annex A controls", "Changed $lastChange")
        return "Reference documents" to listOf(IsmsAiBlock.Table(listOf("Document", "Content", "Version / date"), rows + listOf(soa)))
    }

    private fun versionAndDate(doc: IsmsDocument): String {
        val approved = doc.approvedAt?.atZone(ZoneOffset.UTC)?.toLocalDate()
        return "${doc.currentVersion ?: "-"}, " + if (approved != null) "approved $approved" else "not approved"
    }

    private fun context(s: IsmsScopeSnapshot, text: Texts): Pair<String, List<IsmsAiBlock>> {
        val issues = s.issues.map { IsmsAiBlock.Bullet("${it.kind.name.lowercase().replaceFirstChar(Char::uppercase)}: ${text.line(it.title)}${text.suffix(it.description)}") }
        val parties = s.parties.map {
            val relevance = text.orDash(it.addressedBy) + if (it.inScope) "" else " (not in scope)"
            listOf(text.line(it.name), text.orDash(it.requirements), relevance)
        }
        return "Context of the organisation" to (
            listOf<IsmsAiBlock>(IsmsAiBlock.Heading(2, "3.1 Internal and external issues")) + issues.ifEmpty { listOf(IsmsAiBlock.Highlight(IsmsOpenItems.TO_COMPLETE)) } +
                IsmsAiBlock.Heading(2, "3.2 Interested parties") +
                IsmsAiBlock.Table(listOf("Interested party", "Needs and expectations", "Relevance"), parties)
            )
    }

    private fun scope(s: IsmsScopeSnapshot, text: Texts): Pair<String, List<IsmsAiBlock>> {
        val blocks = mutableListOf<IsmsAiBlock>()
        blocks += IsmsAiBlock.Heading(2, "4.1 Scope statement")
        blocks += text.paragraphs(s.scope?.scopeStatement)
        blocks += IsmsAiBlock.Heading(2, "4.2 Organisational boundary, entities and locations")
        blocks += text.lines(s.scope?.boundaries).map { IsmsAiBlock.Bullet(it) }
        blocks += s.entities.map { entity ->
            val kind = if (entity.kind == IsmsEntityKind.LOCATION) "Location" else "Legal entity"
            IsmsAiBlock.Bullet("$kind: ${text.line(entity.name)}${text.suffix(entity.note)}")
        }
        blocks += processes(s, text)
        blocks += IsmsAiBlock.Heading(2, "4.4 Systems and services in scope")
        blocks += s.categories.map { IsmsAiBlock.Bullet("${text.line(it.name)}${text.suffix(it.description)}") }.ifEmpty { listOf(IsmsAiBlock.Highlight(IsmsOpenItems.TO_COMPLETE)) }
        blocks += IsmsAiBlock.Heading(2, "4.5 Physical security")
        blocks += text.paragraphs(s.sections[IsmsScopeSectionKey.PHYSICAL_SECURITY])
        blocks += exclusions(s, text)
        blocks += interfaces(s, text)
        return "Scope of the ISMS" to blocks
    }

    private fun processes(s: IsmsScopeSnapshot, text: Texts): List<IsmsAiBlock> {
        val (inScope, outOfScope) = s.processes.partition { it.inScope }
        val rows = inScope.map { listOf(text.line(it.area), text.line(it.name), text.orDash(it.purpose)) }
        val blocks = mutableListOf<IsmsAiBlock>(IsmsAiBlock.Heading(2, "4.3 Processes in scope"))
        blocks += if (rows.isEmpty()) listOf(IsmsAiBlock.Highlight(IsmsOpenItems.TO_COMPLETE)) else listOf(IsmsAiBlock.Table(listOf("Area", "Process", "Purpose"), rows))
        if (outOfScope.isNotEmpty()) blocks += IsmsAiBlock.Paragraph("Considered and not in scope: " + outOfScope.joinToString("; ") { text.line(it.name) })
        blocks += text.paragraphs(s.sections[IsmsScopeSectionKey.PROCESS_NOTE], whenEmpty = emptyList())
        return blocks
    }

    private fun exclusions(s: IsmsScopeSnapshot, text: Texts): List<IsmsAiBlock> {
        val refs = s.controls.associate { it.id!! to it.controlRef }
        val rows = s.exclusions.map { ex -> listOf(text.line(ex.item), text.line(ex.justification), ex.controlIds.mapNotNull { refs[it] }.joinToString(", ").ifEmpty { "-" }) }
        val blocks = mutableListOf<IsmsAiBlock>(IsmsAiBlock.Heading(2, "4.6 Exclusions"))
        if (rows.isNotEmpty()) blocks += IsmsAiBlock.Table(listOf("Excluded item", "Justification", "Affected controls"), rows)
        val legacy = text.lines(s.scope?.exclusions)
        if (legacy.isNotEmpty()) {
            blocks += IsmsAiBlock.Paragraph("Further exclusions, recorded as free text:")
            blocks += legacy.map { IsmsAiBlock.Bullet(it) }
        }
        if (rows.isEmpty() && legacy.isEmpty()) blocks += IsmsAiBlock.Paragraph("No exclusions are recorded.")
        return blocks
    }

    private fun interfaces(s: IsmsScopeSnapshot, text: Texts): List<IsmsAiBlock> {
        val partyNames = s.parties.associate { it.id!! to it.name }
        val rows = s.interfaces.map { i ->
            val owner = listOfNotNull(i.partyId?.let { partyNames[it] }, i.documentId?.let { s.documents[it]?.docCode }).joinToString(", ")
            listOf(text.line(i.name), text.orDash(i.description), listOf(text.orDash(i.responsibility), owner).filter { it.isNotEmpty() && it != "-" }.joinToString(" - ").ifEmpty { "-" })
        }
        val body = if (rows.isEmpty()) IsmsAiBlock.Paragraph("No interfaces are recorded.") else IsmsAiBlock.Table(listOf("Interface", "Description", "Responsibility / agreement"), rows)
        return listOf(IsmsAiBlock.Heading(2, "4.7 Interfaces and dependencies"), body)
    }

    private fun roles(s: IsmsScopeSnapshot, text: Texts): Pair<String, List<IsmsAiBlock>> {
        val blocks = mutableListOf<IsmsAiBlock>()
        blocks += text.paragraphs(s.sections[IsmsScopeSectionKey.ORG_INTRO], whenEmpty = emptyList())
        s.responsibilities.forEachIndexed { index, role ->
            val people = listOfNotNull(role.assignee?.let { "assigned to $it" }, role.deputy?.let { "deputy $it" }).joinToString(", ")
            blocks += IsmsAiBlock.Heading(2, "5.${index + 1} ${text.line(role.roleName)}")
            if (people.isNotEmpty()) blocks += IsmsAiBlock.Paragraph(text.line(people))
            blocks += text.lines(role.responsibilities).map { IsmsAiBlock.Bullet(it) }
        }
        blocks += IsmsAiBlock.Heading(2, "5.${s.responsibilities.size + 1} Process owners")
        blocks += processOwners(s, text)
        return "Roles and responsibilities" to blocks
    }

    /** Generated from the process register, so owners are named once, where the processes are. */
    private fun processOwners(s: IsmsScopeSnapshot, text: Texts): List<IsmsAiBlock> {
        val byOwner = s.processes.filter { it.inScope }.groupBy { text.orOpen(it.owner) }
        if (byOwner.isEmpty()) return listOf(IsmsAiBlock.Highlight(IsmsOpenItems.TO_COMPLETE))
        return byOwner.map { (owner, list) -> IsmsAiBlock.Bullet("$owner: ${list.joinToString("; ") { text.line(it.name) }}") }
    }

    private fun objectives(s: IsmsScopeSnapshot, text: Texts): Pair<String, List<IsmsAiBlock>> {
        val rows = s.objectives.map { listOf(text.line(it.title), text.orDash(it.metric), target(it)) }
        val body = if (rows.isEmpty()) IsmsAiBlock.Paragraph("No security objectives are recorded.") else IsmsAiBlock.Table(listOf("Objective", "KPI", "Target"), rows)
        return "Information security objectives" to listOf(body)
    }

    private fun target(objective: IsmsObjective): String {
        val value = objective.targetValue ?: return IsmsOpenItems.TARGET_PENDING
        val sign = if (objective.direction == IsmsObjectiveDirection.AT_LEAST) "at least" else "at most"
        return "$sign ${value.stripTrailingZeros().toPlainString()}${objective.unit?.let { " $it" } ?: ""}"
    }

    private fun compliance(s: IsmsScopeSnapshot, text: Texts): Pair<String, List<IsmsAiBlock>> {
        val blocks = mutableListOf<IsmsAiBlock>()
        blocks += text.paragraphs(s.sections[IsmsScopeSectionKey.COMPLIANCE_INTRO], whenEmpty = emptyList())
        blocks += s.obligations.map { IsmsAiBlock.Bullet(obligationLine(it, text)) }
        if (s.obligations.isEmpty()) blocks += IsmsAiBlock.Highlight(IsmsOpenItems.TO_COMPLETE)
        return "Compliance" to blocks
    }

    private fun obligationLine(o: IsmsComplianceDto, text: Texts): String {
        val status = when (o.applicability) {
            IsmsObligationApplicability.IN_SCOPE -> "applies within the ISMS"
            IsmsObligationApplicability.INTERFACE_ONLY -> "applies at interfaces only"
            IsmsObligationApplicability.TO_CONFIRM -> "applicability to be confirmed"
        }
        return "${text.line(o.name)} (${o.kind.name.lowercase()}): $status${text.suffix(o.note)}"
    }

    private fun applicability(s: IsmsScopeSnapshot, text: Texts): Pair<String, List<IsmsAiBlock>> {
        val applicable = s.controls.count { it.applicable }
        val lastChange = s.controls.mapNotNull { it.updatedAt }.maxOrNull()?.atZone(ZoneOffset.UTC)?.toLocalDate()
        val blocks = mutableListOf<IsmsAiBlock>()
        blocks += text.paragraphs(s.sections[IsmsScopeSectionKey.SOA_NOTE], whenEmpty = emptyList())
        blocks += IsmsAiBlock.Paragraph(
            "The Statement of Applicability covers ${s.controls.size} Annex A controls: $applicable applicable and ${s.controls.size - applicable} not applicable." +
                (lastChange?.let { " It was last changed on $it." } ?: "")
        )
        blocks += s.controls.filter { !it.applicable }.map { IsmsAiBlock.Bullet(notApplicableLine(it, s, text)) }
        return "Statement of Applicability" to blocks
    }

    private fun notApplicableLine(control: IsmsControl, s: IsmsScopeSnapshot, text: Texts): String {
        val exclusion = s.exclusions.firstOrNull { control.id in it.controlIds }
        val reason = exclusion?.let { "excluded: ${text.line(it.item)}" } ?: text.orDash(control.justification)
        return "${control.controlRef} ${control.title}: $reason"
    }

    private fun review(s: IsmsScopeSnapshot, text: Texts, build: IsmsScopeBuildContext): Pair<String, List<IsmsAiBlock>> {
        val blocks = mutableListOf<IsmsAiBlock>()
        blocks += text.paragraphs(s.sections[IsmsScopeSectionKey.REVIEW_INTRO], whenEmpty = emptyList())
        blocks += IsmsAiBlock.Paragraph("The document is reviewed ${text.orOpen(s.meta.reviewCycle)}, and when one of these events occurs:")
        blocks += s.triggers.map { IsmsAiBlock.Bullet(text.line(it.text)) }.ifEmpty { listOf(IsmsAiBlock.Highlight(IsmsOpenItems.TO_COMPLETE)) }
        blocks += IsmsAiBlock.Heading(2, "9.1 Version history")
        val history = (s.revisions + listOfNotNull(build.pendingRevision)).sortedWith(compareBy({ it.revisionDate }, { it.id }))
        val rows = history.map { listOf(text.line(it.version), it.revisionDate.toString(), text.orDash(it.decision), text.orDash(it.comment)) }
        blocks += if (rows.isEmpty()) IsmsAiBlock.Paragraph("No earlier versions are recorded.") else IsmsAiBlock.Table(listOf("Version", "Date", "Decision", "Comment"), rows)
        return "Review and version history" to blocks
    }

    /** Literal text handling shared by every chapter: control characters out, placeholders in, nothing interpreted. */
    private class Texts(snapshot: IsmsScopeSnapshot) {
        private val organisation = snapshot.meta.organisationName?.takeIf { it.isNotBlank() } ?: IsmsOpenItems.TO_COMPLETE
        private val unit = snapshot.meta.ismsUnitName?.takeIf { it.isNotBlank() } ?: IsmsOpenItems.TO_COMPLETE

        /** [value] with control characters removed and the two placeholders replaced by their literal names. */
        fun clean(value: String): String =
            CONTROL_CHARS.replace(value, "").replace("\${org}", organisation).replace("\${unit}", unit)

        /** One line of text: cleaned and flattened. */
        fun line(value: String?): String = clean(value.orEmpty()).replace(Regex("\\s+"), " ").trim()

        fun lines(value: String?): List<String> = clean(value.orEmpty()).lines().map { it.trim() }.filter { it.isNotEmpty() }

        fun orDash(value: String?): String = line(value).ifEmpty { "-" }

        fun orOpen(value: String?): String = line(value).ifEmpty { IsmsOpenItems.TO_COMPLETE }

        /** ": text" when there is text, otherwise nothing, so a missing description leaves no dangling colon. */
        fun suffix(value: String?): String = line(value).let { if (it.isEmpty()) "" else ": $it" }

        /** One paragraph per line; [whenEmpty] is the open item shown for a chapter nobody has written yet. */
        fun paragraphs(value: String?, whenEmpty: List<IsmsAiBlock> = listOf(IsmsAiBlock.Highlight(IsmsOpenItems.TO_COMPLETE))): List<IsmsAiBlock> =
            lines(value).map { IsmsAiBlock.Paragraph(it) }.ifEmpty { whenEmpty }
    }
}

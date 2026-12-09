package com.secman.service

import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsObligationApplicability
import com.secman.dto.IsmsScopeFinding
import com.secman.dto.IsmsScopeFindingSeverity
import jakarta.inject.Singleton

/**
 * Deterministic readiness check of the scope document. BLOCKERs stop an approval on every channel
 * (UI and MCP share [IsmsScopeDocumentService.approve]); WARNINGs are shown but do not stop it.
 * The check reads the snapshot and the assembled model only, so it never disagrees with the file.
 */
@Singleton
open class IsmsScopeCompletenessService {

    /** All findings for [snapshot]; [model] is the document that would be produced from it. */
    fun findingsFor(snapshot: IsmsScopeSnapshot, model: IsmsScopeDocumentModel): List<IsmsScopeFinding> =
        blockers(snapshot, model) + warnings(snapshot, model)

    /** True when no finding in [findings] is a blocker. */
    fun approvable(findings: List<IsmsScopeFinding>): Boolean = findings.none { it.severity == IsmsScopeFindingSeverity.BLOCKER }

    private fun blockers(s: IsmsScopeSnapshot, model: IsmsScopeDocumentModel): List<IsmsScopeFinding> {
        val out = mutableListOf<IsmsScopeFinding>()
        if (s.scope?.scopeStatement.isNullOrBlank()) out += blocker("Scope", "The scope statement is empty")
        if (s.scope?.version.isNullOrBlank()) out += blocker("Cover", "The scope version is empty")
        s.exclusions.filter { it.justification.isBlank() || IsmsOpenItems.containsMarker(it.justification) }.forEach {
            out += blocker("Exclusions", "Exclusion '${it.item}' has no justification")
        }
        val open = openItemChapters(model)
        open.forEach { out += blocker(it, "Chapter '$it' still contains an open item ${IsmsOpenItems.TO_COMPLETE}") }
        return out
    }

    private fun warnings(s: IsmsScopeSnapshot, model: IsmsScopeDocumentModel): List<IsmsScopeFinding> {
        val out = mutableListOf<IsmsScopeFinding>()
        if (s.processes.none { it.inScope }) out += warning("Processes", "No process is in scope")
        s.processes.filter { it.inScope && it.owner.isNullOrBlank() }.forEach { out += warning("Processes", "Process '${it.name}' has no owner") }
        s.objectives.filter { it.targetValue == null }.forEach { out += warning("Objectives", "Objective '${it.title}' has no target yet") }
        s.obligations.filter { it.applicability == IsmsObligationApplicability.TO_CONFIRM }.forEach {
            out += warning("Compliance", "Applicability of '${it.name}' is still to be confirmed")
        }
        s.documents.values.filter { it.status != IsmsDocumentStatus.APPROVED }.forEach {
            out += warning("References", "Referenced document ${it.docCode} is ${it.status.name}, not APPROVED")
        }
        out += soaMismatches(s)
        if (s.meta.approvingBody.isNullOrBlank()) out += warning("Cover", "The approving body is empty")
        if (mixesNaming(model)) out += warning("Wording", "The text mixes 'Council' and 'Committee'; use one term")
        return out
    }

    /** Not-applicable controls need an exclusion and the other way round, otherwise chapter 4.6 and the SoA disagree. */
    private fun soaMismatches(s: IsmsScopeSnapshot): List<IsmsScopeFinding> {
        val linked = s.exclusions.flatMap { it.controlIds }.toSet()
        val notApplicable = s.controls.filter { !it.applicable }
        val missing = notApplicable.filter { it.id !in linked }.map { warning("Statement of Applicability", "Control ${it.controlRef} is not applicable but no exclusion refers to it") }
        val applicableIds = s.controls.filter { it.applicable }.mapNotNull { it.id }.toSet()
        val reverse = s.exclusions.filter { ex -> ex.controlIds.any { it in applicableIds } }.map { warning("Exclusions", "Exclusion '${it.item}' refers to a control that is applicable") }
        return missing + reverse
    }

    private fun mixesNaming(model: IsmsScopeDocumentModel): Boolean {
        val text = allText(model)
        return Regex("\\bCouncil\\b").containsMatchIn(text) && Regex("\\bCommittee\\b").containsMatchIn(text)
    }

    /** Titles of chapters whose rendered text contains an open-item marker. */
    private fun openItemChapters(model: IsmsScopeDocumentModel): List<String> =
        model.chapters.filter { IsmsOpenItems.containsMarker(chapterText(it)) && !onlyTargetPending(it) }.map { it.title } +
            (if (IsmsOpenItems.containsMarker(coverText(model))) listOf("Cover") else emptyList())

    /** A pending objective target is a warning, not a blocker, so a chapter whose only marker is that one passes. */
    private fun onlyTargetPending(chapter: IsmsScopeChapter): Boolean =
        !chapterText(chapter).contains(IsmsOpenItems.TO_COMPLETE, ignoreCase = true)

    private fun coverText(model: IsmsScopeDocumentModel): String = with(model.cover) {
        listOf(version, organisation, authors, ownerUnit, approvingBody, reviewCycle).joinToString("\n")
    }

    private fun allText(model: IsmsScopeDocumentModel): String = model.chapters.joinToString("\n") { chapterText(it) }

    private fun chapterText(chapter: IsmsScopeChapter): String = chapter.blocks.joinToString("\n") { blockText(it) }

    private fun blockText(block: IsmsAiBlock): String = when (block) {
        is IsmsAiBlock.Heading -> block.text
        is IsmsAiBlock.Bullet -> block.text
        is IsmsAiBlock.Numbered -> block.text
        is IsmsAiBlock.Paragraph -> block.text
        is IsmsAiBlock.Highlight -> block.text
        is IsmsAiBlock.Table -> (block.header + block.rows.flatten()).joinToString("\n")
    }

    private fun blocker(section: String, message: String) = IsmsScopeFinding(section, IsmsScopeFindingSeverity.BLOCKER, message)

    private fun warning(section: String, message: String) = IsmsScopeFinding(section, IsmsScopeFindingSeverity.WARNING, message)
}

package com.secman.service

import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsContextIssue
import com.secman.domain.IsmsControl
import com.secman.domain.IsmsIssueKind
import com.secman.domain.IsmsObjective
import com.secman.domain.IsmsObligationApplicability
import com.secman.domain.IsmsObligationKind
import com.secman.domain.IsmsResponsibility
import com.secman.domain.IsmsScope
import com.secman.domain.IsmsScopeSectionKey
import com.secman.dto.IsmsComplianceDto
import com.secman.dto.IsmsProcessDto
import com.secman.dto.IsmsScopeExclusionDto
import com.secman.dto.IsmsScopeFindingSeverity
import com.secman.dto.IsmsScopeMetaDto
import com.secman.dto.IsmsScopeReviewTriggerDto
import com.secman.dto.IsmsScopeSystemCategoryDto
import io.mockk.mockk
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

/** Assembly, completeness rules and rendering of the scope document, on synthetic Example Corp data. */
class IsmsScopeDocumentModelTest {

    private val assembler = IsmsScopeDocumentAssembler(
        mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), IsmsAiCatalogue()
    )
    private val completeness = IsmsScopeCompletenessService()
    private val build = IsmsScopeBuildContext("DRAFT - not approved", LocalDate.of(2026, 1, 15))

    private fun meta(approvingBody: String? = "Security Committee") = IsmsScopeMetaDto(
        authors = "Alex Example", ownerUnit = "Information Security", approvingBody = approvingBody, reviewCycle = "annually",
        classification = IsmsClassification.INTERNAL, organisationName = "Example Corp", ismsUnitName = "Example Unit",
        updatedBy = null, updatedAt = null
    )

    private fun complete() = IsmsScopeSnapshot(
        scope = IsmsScope(scopeStatement = "The ISMS of \${org} covers \${unit}.", boundaries = "Main office", version = "1.0"),
        meta = meta(),
        sections = mapOf(IsmsScopeSectionKey.PURPOSE to "Defines the scope.", IsmsScopeSectionKey.PHYSICAL_SECURITY to "Badge access."),
        processes = listOf(IsmsProcessDto(1, "Operations", "Billing", "Invoices", "Sam Sample", true, 1, emptyList())),
        exclusions = emptyList(), interfaces = emptyList(),
        obligations = listOf(IsmsComplianceDto(1, "Example Act", IsmsObligationKind.LEGAL, IsmsObligationApplicability.IN_SCOPE, null, null, 1)),
        references = emptyList(), categories = listOf(IsmsScopeSystemCategoryDto(1, "Example platform", null, 1)),
        entities = emptyList(), triggers = listOf(IsmsScopeReviewTriggerDto(1, "Major change", 1)), revisions = emptyList(),
        issues = listOf(IsmsContextIssue(id = 1, kind = IsmsIssueKind.EXTERNAL, title = "Regulation")),
        parties = emptyList(), responsibilities = listOf(IsmsResponsibility(id = 1, roleName = "ISMS manager", assignee = "Alex Example")),
        objectives = emptyList(), controls = listOf(IsmsControl(id = 1, controlRef = "A.5.1", title = "Policies")), documents = emptyMap()
    )

    private fun findings(snapshot: IsmsScopeSnapshot) = completeness.findingsFor(snapshot, assembler.assemble(snapshot, build))

    private fun blockers(snapshot: IsmsScopeSnapshot) = findings(snapshot).filter { it.severity == IsmsScopeFindingSeverity.BLOCKER }

    @Test
    fun `placeholders are replaced literally and the cover shows the catalogue code`() {
        val model = assembler.assemble(complete(), build)
        assertThat(model.cover.code).isEqualTo("ISMS-REC-01")
        assertThat(model.chapters.map { it.title }).hasSize(9)
        val text = model.chapters.flatMap { it.blocks }.joinToString("\n")
        assertThat(text).contains("The ISMS of Example Corp covers Example Unit.").doesNotContain("\${org}")
    }

    @Test
    fun `a complete snapshot has no blocker`() {
        assertThat(blockers(complete())).isEmpty()
    }

    @Test
    fun `an empty scope statement blocks`() {
        val snapshot = complete().copy(scope = IsmsScope(version = "1.0"))
        assertThat(blockers(snapshot).map { it.section }).contains("Scope")
    }

    @Test
    fun `an empty version blocks`() {
        val snapshot = complete().copy(scope = IsmsScope(scopeStatement = "Text", version = null))
        assertThat(blockers(snapshot).map { it.section }).contains("Cover")
    }

    @Test
    fun `an exclusion without a justification blocks`() {
        val snapshot = complete().copy(exclusions = listOf(IsmsScopeExclusionDto(1, "Cafeteria", IsmsOpenItems.TO_COMPLETE, 1, emptyList())))
        assertThat(blockers(snapshot).map { it.message }).anyMatch { it.contains("Cafeteria") }
    }

    @Test
    fun `an open item in the text blocks and names the chapter`() {
        val snapshot = complete().copy(sections = emptyMap())
        assertThat(blockers(snapshot).map { it.section }).contains("Introduction and purpose", "Scope of the ISMS")
    }

    @Test
    fun `missing organisation name blocks through the cover`() {
        val snapshot = complete().copy(meta = meta().copy(organisationName = null))
        assertThat(blockers(snapshot).map { it.section }).contains("Cover")
    }

    @Test
    fun `warnings do not block`() {
        val objective = IsmsObjective(id = 1, title = "Patch fast", targetValue = null)
        val snapshot = complete().copy(
            meta = meta(approvingBody = null), objectives = listOf(objective),
            processes = listOf(IsmsProcessDto(1, "Operations", "Billing", null, null, true, 1, emptyList())),
            controls = listOf(IsmsControl(id = 1, controlRef = "A.7.4", title = "Monitoring", applicable = false)),
            obligations = listOf(IsmsComplianceDto(1, "Pending Act", IsmsObligationKind.LEGAL, IsmsObligationApplicability.TO_CONFIRM, null, null, 1))
        )
        val result = findings(snapshot)
        val warnings = result.filter { it.severity == IsmsScopeFindingSeverity.WARNING }.map { it.message }
        assertThat(warnings).anyMatch { it.contains("no owner") }.anyMatch { it.contains("no target") }
            .anyMatch { it.contains("to be confirmed") }.anyMatch { it.contains("A.7.4") }.anyMatch { it.contains("approving body") }
        assertThat(completeness.approvable(result.filter { it.severity == IsmsScopeFindingSeverity.WARNING })).isTrue()
        assertThat(assembler.assemble(snapshot, build).chapters.flatMap { it.blocks }.joinToString("\n")).contains(IsmsOpenItems.TARGET_PENDING)
    }

    @Test
    fun `mixed Council and Committee naming warns`() {
        val snapshot = complete().copy(sections = complete().sections + (IsmsScopeSectionKey.PURPOSE to "The Council and the Committee decide."))
        assertThat(findings(snapshot).map { it.section }).contains("Wording")
    }

    @Test
    fun `the docx has a cover table, numbered chapters, highlights and no control characters`() {
        val snapshot = complete().copy(sections = mapOf(IsmsScopeSectionKey.PURPOSE to "Line one\u0007 with bell", IsmsScopeSectionKey.PHYSICAL_SECURITY to ""))
        val bytes = IsmsScopeDocxRenderer(IsmsDocxWriter()).render(assembler.assemble(snapshot, build))
        XWPFDocument(bytes.inputStream()).use { doc ->
            assertThat(doc.tables[0].rows.map { it.getCell(0).text }).contains("Document code", "Status")
            assertThat(doc.paragraphs.filter { it.style == "Heading1" }.map { it.text }).contains("1. Introduction and purpose", "4. Scope of the ISMS")
            val xml = doc.document.xmlText()
            assertThat(xml).contains("w:highlight").doesNotContain("\u0007")
            assertThat(doc.paragraphs.map { it.text }).contains("Line one with bell")
            assertThat(doc.allPictures).hasSize(1)
        }
    }

    @Test
    fun `the html preview escapes markup`() {
        val snapshot = complete().copy(sections = complete().sections + (IsmsScopeSectionKey.PURPOSE to "<script>alert(1)</script> & more"))
        val html = IsmsScopeHtmlRenderer(IsmsDocxWriter()).render(assembler.assemble(snapshot, build))
        assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; more").doesNotContain("<script>")
    }
}

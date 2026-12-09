package com.secman.service

import com.secman.domain.IsmsComplianceObligation
import com.secman.domain.IsmsObligationApplicability
import com.secman.domain.IsmsProcess
import com.secman.domain.IsmsRevisionSource
import com.secman.domain.IsmsScope
import com.secman.domain.IsmsScopeExclusion
import com.secman.domain.IsmsScopeRevision
import com.secman.dto.IsmsComplianceRequest
import com.secman.dto.IsmsOrderRequest
import com.secman.dto.IsmsProcessRequest
import com.secman.dto.IsmsScopeExclusionRequest
import com.secman.dto.IsmsScopeReferenceRequest
import com.secman.dto.IsmsScopeRevisionRequest
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsComplianceObligationRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsObjectiveRepository
import com.secman.repository.IsmsProcessRepository
import com.secman.repository.IsmsScopeExclusionRepository
import com.secman.repository.IsmsScopeReferenceRepository
import com.secman.repository.IsmsScopeRepository
import com.secman.repository.IsmsScopeRevisionRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.Optional

/** Validation, limits, link checks and the draft reset of the scope document registers. */
class IsmsScopeRegisterServiceTest {

    private val processes = mockk<IsmsProcessRepository>(relaxed = true)
    private val exclusions = mockk<IsmsScopeExclusionRepository>(relaxed = true)
    private val obligations = mockk<IsmsComplianceObligationRepository>(relaxed = true)
    private val references = mockk<IsmsScopeReferenceRepository>(relaxed = true)
    private val revisions = mockk<IsmsScopeRevisionRepository>(relaxed = true)
    private val controls = mockk<IsmsControlRepository>(relaxed = true)
    private val documents = mockk<IsmsDocumentRepository>(relaxed = true)
    private val objectives = mockk<IsmsObjectiveRepository>(relaxed = true)
    private val marker = mockk<IsmsScopeDraftMarker>(relaxed = true)
    private val scopes = mockk<IsmsScopeRepository>(relaxed = true)

    private val service = IsmsScopeRegisterService(
        sections = mockk(relaxed = true), metaRepository = mockk(relaxed = true), processes = processes,
        exclusions = exclusions, interfaces = mockk(relaxed = true), obligations = obligations,
        references = references, categories = mockk(relaxed = true), entities = mockk(relaxed = true),
        triggers = mockk(relaxed = true), revisions = revisions, issues = mockk(relaxed = true),
        parties = mockk(relaxed = true), responsibilities = mockk(relaxed = true), controls = controls,
        documents = documents, objectives = objectives, draftMarker = marker, scopeRepository = scopes
    )

    private fun <T : Any> page(items: List<T>): Page<T> = Page.of(items, Pageable.from(0, 200), items.size.toLong())

    @BeforeEach
    fun setUp() {
        every { processes.findAll(any<Pageable>()) } returns page(emptyList())
        every { processes.count() } returns 0
        every { processes.save(any()) } answers { firstArg<IsmsProcess>().also { it.id = 5 } }
        every { exclusions.findAll(any<Pageable>()) } returns page(emptyList())
        every { exclusions.count() } returns 0
        every { obligations.findAll(any<Pageable>()) } returns page(emptyList())
        every { obligations.count() } returns 0
        every { obligations.save(any()) } answers { firstArg<IsmsComplianceObligation>().also { it.id = 9 } }
    }

    @Test
    fun `an exclusion without a justification is refused and nothing is stored`() {
        assertThatThrownBy { service.saveExclusion(null, IsmsScopeExclusionRequest(item = "Plant premises", justification = " "), "alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("Justification is required")
        verify(exactly = 0) { exclusions.save(any()) }
        verify(exactly = 0) { marker.edit(any(), any()) }
    }

    @Test
    fun `an exclusion naming an unknown control is refused`() {
        every { controls.countByIdIn(setOf(1L, 2L)) } returns 1
        assertThatThrownBy {
            service.saveExclusion(null, IsmsScopeExclusionRequest("Plant premises", "Operated by a landlord", listOf(1, 2)), "alice")
        }.isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("Unknown control")
    }

    @Test
    fun `a saved process puts the scope back to draft under the editor's name`() {
        val saved = service.saveProcess(null, IsmsProcessRequest(area = "Operations", name = "Backup", owner = "Head of IT Operations"), "alice")

        assertThat(saved.id).isEqualTo(5)
        assertThat(saved.inScope).isTrue()
        verify { marker.edit("alice", any()) }
    }

    @Test
    fun `a process needs an area and a name and bounded text`() {
        assertThatThrownBy { service.saveProcess(null, IsmsProcessRequest(area = "", name = "Backup"), "alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("Area is required")
        assertThatThrownBy {
            service.saveProcess(null, IsmsProcessRequest(area = "Ops", name = "Backup", purpose = "x".repeat(4001)), "alice")
        }.isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("at most 4000")
    }

    @Test
    fun `a process links only objectives that exist`() {
        every { objectives.countByIdIn(setOf(3L)) } returns 0
        assertThatThrownBy { service.saveProcess(null, IsmsProcessRequest(area = "Ops", name = "Backup", objectiveIds = listOf(3)), "alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("Unknown objective")
    }

    @Test
    fun `a full register refuses another row`() {
        every { processes.count() } returns IsmsScopeRegisterService.MAX_ROWS.toLong()
        assertThatThrownBy { service.saveProcess(null, IsmsProcessRequest(area = "Ops", name = "Backup"), "alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("at most 200 rows")
        verify(exactly = 0) { processes.save(any()) }
    }

    @Test
    fun `a new obligation starts as to-confirm`() {
        val saved = service.saveCompliance(null, IsmsComplianceRequest(name = "Example data protection law"), "alice")
        assertThat(saved.applicability).isEqualTo(IsmsObligationApplicability.TO_CONFIRM)
    }

    @Test
    fun `a reference names a document or an external title but not both nor neither`() {
        assertThatThrownBy { service.saveReference(null, IsmsScopeReferenceRequest(), "alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("either")
        assertThatThrownBy { service.saveReference(null, IsmsScopeReferenceRequest(documentId = 4, externalTitle = "ISO/IEC 27001:2022"), "alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("either")
        every { documents.existsById(4L) } returns false
        assertThatThrownBy { service.saveReference(null, IsmsScopeReferenceRequest(documentId = 4), "alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("Unknown document")
    }

    @Test
    fun `an approval revision cannot be edited or deleted by hand`() {
        val approval = IsmsScopeRevision(id = 3, version = "1.0", source = IsmsRevisionSource.APPROVAL)
        every { revisions.findById(3) } returns Optional.of(approval)
        val request = IsmsScopeRevisionRequest(version = "1.1", revisionDate = LocalDate.of(2026, 1, 5))

        assertThatThrownBy { service.saveManualRevision(3, request, "alice") }.isInstanceOf(IsmsValidationException::class.java)
        assertThatThrownBy { service.deleteManualRevision(3, "alice") }.isInstanceOf(IsmsValidationException::class.java)
        verify(exactly = 0) { revisions.delete(any()) }
    }

    @Test
    fun `a manual revision records an older version`() {
        val stored = slot<IsmsScopeRevision>()
        every { revisions.count() } returns 0
        every { revisions.save(capture(stored)) } answers { stored.captured.also { it.id = 11 } }

        val dto = service.saveManualRevision(null, IsmsScopeRevisionRequest("0.9", LocalDate.of(2025, 3, 1), "Council majority decision", "First draft"), "alice")

        assertThat(dto.source).isEqualTo(IsmsRevisionSource.MANUAL)
        assertThat(dto.createdBy).isEqualTo("alice")
        assertThat(dto.comment).isEqualTo("First draft")
    }

    @Test
    fun `reordering refuses repeated or unknown ids and applies the given order`() {
        val first = IsmsProcess(id = 1, area = "A", name = "One", sortOrder = 0)
        val second = IsmsProcess(id = 2, area = "A", name = "Two", sortOrder = 1)
        every { processes.findAll(any<Pageable>()) } returns page(listOf(first, second))
        every { processes.update(any()) } answers { firstArg() }

        assertThatThrownBy { service.reorder(IsmsOrderKind.PROCESSES, IsmsOrderRequest(listOf(1, 1)), "alice") }
            .isInstanceOf(IsmsValidationException::class.java)
        assertThatThrownBy { service.reorder(IsmsOrderKind.PROCESSES, IsmsOrderRequest(listOf(9)), "alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("does not exist")

        service.reorder(IsmsOrderKind.PROCESSES, IsmsOrderRequest(listOf(2)), "alice")

        assertThat(second.sortOrder).isZero()
        assertThat(first.sortOrder).isEqualTo(1)
        verify { marker.edit("alice", any()) }
    }

    @Test
    fun `order slugs map to the registers and nothing else`() {
        assertThat(IsmsOrderKind.fromSlug("system-categories")).isEqualTo(IsmsOrderKind.SYSTEM_CATEGORIES)
        assertThat(IsmsOrderKind.fromSlug("users")).isNull()
        assertThat(IsmsOrderKind.entries.map { it.slug }).doesNotHaveDuplicates()
    }

    @Test
    fun `legacy exclusion text becomes rows with an open justification and is cleared`() {
        every { scopes.findAllOrdered() } returns listOf(IsmsScope(exclusions = "- Plant premises\n\n* Customer-owned devices\n"))
        val saved = mutableListOf<IsmsScopeExclusion>()
        every { exclusions.save(capture(saved)) } answers { firstArg<IsmsScopeExclusion>().also { it.id = saved.size.toLong() } }

        val created = service.convertLegacyExclusions("alice")

        assertThat(created.map { it.item }).containsExactly("Plant premises", "Customer-owned devices")
        assertThat(created.map { it.justification }).containsOnly(IsmsScopeRegisterService.OPEN_ITEM)
        assertThat(created.map { it.sortOrder }).containsExactly(0, 1)
        verify { marker.edit("alice", any()) }
    }

    @Test
    fun `converting with no legacy text is refused`() {
        every { scopes.findAllOrdered() } returns listOf(IsmsScope(exclusions = "  "))
        assertThatThrownBy { service.convertLegacyExclusions("alice") }
            .isInstanceOf(IsmsValidationException::class.java).hasMessageContaining("no legacy exclusion text")
    }
}

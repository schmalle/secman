package com.secman.dto

import com.secman.domain.IsmsAiVerdict
import com.secman.domain.IsmsControlTheme
import com.secman.domain.IsmsDocumentType
import com.secman.domain.IsmsImplementationStatus
import io.micronaut.serde.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Wire contract of /api/isms: the frontend types declare lists and nullable fields as always
 * present, but Micronaut Serde's default NON_EMPTY inclusion drops them and the pages crash.
 */
class IsmsSerializationTest {

    private val mapper = ObjectMapper.getDefault()

    @Test
    fun `an empty page keeps its items array`() {
        val json = mapper.writeValueAsString(IsmsPage(emptyList<IsmsLookupItem>(), 0, 0, 50))

        assertThat(json).contains("\"items\":[]")
    }

    @Test
    fun `a control without links keeps its id lists`() {
        val control = IsmsControlDto(
            id = 1, controlRef = "A.5.1", title = "Policies", theme = IsmsControlTheme.ORGANIZATIONAL,
            applicable = true, justification = null, implementationStatus = IsmsImplementationStatus.NOT_STARTED,
            owner = null, evidence = null, lastReviewedOn = null, requirementIds = emptyList(),
            riskIds = emptyList(), documentIds = emptyList(), updatedBy = null, updatedAt = null
        )

        val json = mapper.writeValueAsString(control)

        assertThat(json).contains("\"requirementIds\":[]", "\"riskIds\":[]", "\"documentIds\":[]")
    }

    @Test
    fun `a review without strengths or gaps keeps both arrays`() {
        val review = IsmsAiReviewDto(
            id = 1, documentId = 2, versionId = 3, versionLabel = "1.0", model = "m", score = 90,
            verdict = IsmsAiVerdict.ADEQUATE, summary = "ok", strengths = emptyList(), gaps = emptyList(),
            controlRefs = emptyList(), requestedBy = "admin", createdAt = null
        )

        val json = mapper.writeValueAsString(review)

        assertThat(json).contains("\"strengths\":[]", "\"gaps\":[]")
    }

    @Test
    fun `a catalogue entry without a document says so with null`() {
        val entry = IsmsAiCatalogueEntryDto(
            code = "C", docCode = "D", title = "T", docType = IsmsDocumentType.POLICY, clause = "5.2",
            mandatory = true, purpose = "p", documentId = null, documentStatus = null
        )

        val json = mapper.writeValueAsString(entry)

        assertThat(json).contains("\"documentId\":null", "\"documentStatus\":null")
    }

    @Test
    fun `scope registers keep empty id lists and null links`() {
        val process = IsmsProcessDto(1, "Operations", "Backup", null, null, true, 0, emptyList())
        val exclusion = IsmsScopeExclusionDto(2, "Plant premises", "Operated by a landlord", 0, emptyList())
        val reference = IsmsScopeReferenceDto(3, null, "ISO/IEC 27001:2022", null, null, 0)
        val meta = IsmsScopeMetaDto.empty()

        assertThat(mapper.writeValueAsString(process)).contains("\"objectiveIds\":[]", "\"purpose\":null", "\"owner\":null")
        assertThat(mapper.writeValueAsString(exclusion)).contains("\"controlIds\":[]")
        assertThat(mapper.writeValueAsString(reference)).contains("\"documentId\":null", "\"externalVersion\":null")
        assertThat(mapper.writeValueAsString(meta)).contains("\"authors\":null", "\"classification\":\"INTERNAL\"")
    }

    @Test
    fun `an objective with a pending target keeps the null`() {
        val objective = IsmsObjectiveDto(
            1, "Patch quickly", null, "Days to patch", null, null, null, com.secman.domain.IsmsObjectiveDirection.AT_MOST,
            com.secman.domain.IsmsKpiSource.MANUAL, null, null, null, com.secman.domain.IsmsTrackStatus.NO_DATA, null, null
        )

        assertThat(mapper.writeValueAsString(objective)).contains("\"targetValue\":null", "\"trackStatus\":\"NO_DATA\"")
    }
}

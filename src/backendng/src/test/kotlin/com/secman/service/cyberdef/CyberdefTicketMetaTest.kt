package com.secman.service.cyberdef

import com.secman.domain.CyberdefSeverity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Unit tests proving the form metadata is served from the same constants validation enforces. */
class CyberdefTicketMetaTest {
    private val meta = CyberdefTicketMeta(testSettings(overrideDomains = "@Soc.Example,corp.example")).describe()

    @Test
    fun `every severity is listed in order with its SLA and INFO has none`() {
        assertThat(meta.severities.map { it.name }).containsExactlyElementsOf(CyberdefSeverity.entries.map { it.name })
        assertThat(meta.severities.map { it.slaDays }).containsExactly(2L, 7L, 30L, 90L, null)
    }

    @Test
    fun `the limits equal the validation constants`() {
        assertThat(meta.limits).containsExactlyInAnyOrderEntriesOf(mapOf(
            "title" to CyberdefTicketInput.TITLE_MAX, "description" to CyberdefTicketInput.DESCRIPTION_MAX,
            "recommendedAction" to CyberdefTicketInput.ACTION_MAX, "comment" to CyberdefTicketInput.COMMENT_MAX,
            "cves" to CyberdefTicketInput.CVES_MAX, "resources" to CyberdefTicketInput.RESOURCES_MAX,
            "references" to CyberdefTicketInput.REFERENCES_MAX, "recipients" to CyberdefTicketInput.RECIPIENTS_MAX,
            "batch" to CyberdefTicketInput.BATCH_MAX, "identifier" to CyberdefTicketInput.IDENTIFIER_MAX
        ))
        assertThat(meta.limits).containsEntry("title", 200).containsEntry("comment", 4_000).containsEntry("batch", 100)
    }

    @Test
    fun `the hourly budget and sorted override domains come from the settings`() {
        assertThat(meta.maxTicketsPerHour).isEqualTo(600L)
        assertThat(meta.recipientOverrideDomains).containsExactly("corp.example", "soc.example")
    }

    @Test
    fun `the suggested resource types are unique`() {
        assertThat(meta.resourceTypes).doesNotHaveDuplicates().isNotEmpty()
    }

    @Test
    fun `every advertised resource type passes the type rule unchanged`() {
        assertThat(CyberdefTicketMeta.RESOURCE_TYPES).hasSize(16)
        CyberdefTicketMeta.RESOURCE_TYPES.forEach { type ->
            val result = CyberdefTicketInput.validate(
                CyberdefTicketFields(awsAccountId = "123456789012", title = "t", severity = "LOW", description = "d",
                    resources = listOf(CyberdefResourceInput(type = type, identifier = "res-1"))),
                Instant.parse("2026-11-26T10:00:00Z")
            )
            assertThat(result).describedAs(type).isInstanceOf(Validated.Valid::class.java)
            assertThat((result as Validated.Valid).value.resources.single().type).isEqualTo(type)
        }
    }
}

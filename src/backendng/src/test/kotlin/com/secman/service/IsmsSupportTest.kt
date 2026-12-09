package com.secman.service

import com.secman.config.IsmsControlSeeder
import com.secman.domain.IsmsControlTheme
import com.secman.domain.IsmsObjectiveDirection
import com.secman.domain.IsmsTrackStatus
import com.secman.domain.McpPermission
import com.secman.domain.NotificationEventType
import com.secman.domain.User
import com.secman.exception.IsmsValidationException
import com.secman.mcp.McpToolPermissions
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/** Small ISMS invariants: input handling, catalogue, objectives and authorization tables. */
class IsmsSupportTest {

    @Test
    fun `the Annex A catalogue has 93 unique controls in four themes`() {
        val catalogue = IsmsControlSeeder.loadCatalogue()
        assertThat(catalogue).hasSize(93)
        assertThat(catalogue.map { it.controlRef }.toSet()).hasSize(93)
        val perTheme = catalogue.groupingBy { it.theme }.eachCount()
        assertThat(perTheme).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                IsmsControlTheme.ORGANIZATIONAL to 37, IsmsControlTheme.PEOPLE to 8,
                IsmsControlTheme.PHYSICAL to 14, IsmsControlTheme.TECHNOLOGICAL to 34
            )
        )
        val tenth = catalogue.first { it.controlRef == "5.10" }
        val ninth = catalogue.first { it.controlRef == "5.9" }
        assertThat(tenth.sortOrder).isGreaterThan(ninth.sortOrder)
    }

    @Test
    fun `search patterns cannot carry wildcards`() {
        assertThat(IsmsInput.likePattern(" 100%_Backup\\ ")).isEqualTo("%100backup%")
        assertThat(IsmsInput.likePattern("%%")).isNull()
        assertThat(IsmsInput.likePattern(null)).isNull()
    }

    @Test
    fun `page size is clamped and link lists are bounded`() {
        assertThat(IsmsInput.pageable(-3, 10_000).size).isEqualTo(IsmsInput.MAX_PAGE_SIZE)
        assertThat(IsmsInput.pageable(-3, 10_000).number).isZero()
        assertThatThrownBy { IsmsInput.ids((1L..201L).toList(), "links") }.isInstanceOf(IsmsValidationException::class.java)
        assertThatThrownBy { IsmsInput.ids(listOf(0L), "links") }.isInstanceOf(IsmsValidationException::class.java)
        assertThat(IsmsInput.ids(listOf(2L, 2L, 3L), "links")).containsExactly(2L, 3L)
    }

    @Test
    fun `log values cannot forge lines`() {
        assertThat(IsmsInput.forLog("alice\r\nINFO fake")).doesNotContain("\n", "\r")
    }

    @Test
    fun `objective track status follows the direction`() {
        val target = BigDecimal("95")
        assertThat(IsmsPlanningService.trackStatus(BigDecimal("96"), target, IsmsObjectiveDirection.AT_LEAST)).isEqualTo(IsmsTrackStatus.ON_TRACK)
        assertThat(IsmsPlanningService.trackStatus(BigDecimal("90"), target, IsmsObjectiveDirection.AT_LEAST)).isEqualTo(IsmsTrackStatus.OFF_TRACK)
        assertThat(IsmsPlanningService.trackStatus(BigDecimal("90"), target, IsmsObjectiveDirection.AT_MOST)).isEqualTo(IsmsTrackStatus.ON_TRACK)
        assertThat(IsmsPlanningService.trackStatus(null, target, IsmsObjectiveDirection.AT_MOST)).isEqualTo(IsmsTrackStatus.NO_DATA)
        // A pending target (scope document chapter 6) cannot be missed, so there is nothing to track yet.
        assertThat(IsmsPlanningService.trackStatus(BigDecimal("90"), null, IsmsObjectiveDirection.AT_LEAST)).isEqualTo(IsmsTrackStatus.NO_DATA)
    }

    @Test
    fun `ISMS tools are listed and callable with ISMS_READ only`() {
        for (tool in McpToolPermissions.ISMS_TOOLS) {
            assertThat(McpToolPermissions.LISTING[tool]).isEqualTo(setOf(McpPermission.ISMS_READ))
            assertThat(McpToolPermissions.CALLING[tool]).isEqualTo(setOf(McpPermission.ISMS_READ))
            assertThat(McpToolPermissions.allows(McpToolPermissions.CALLING, tool, setOf(McpPermission.VULNERABILITIES_READ))).isFalse()
        }
    }

    @Test
    fun `scope document write tools need ISMS_WRITE and the approval tool needs ISMS_APPROVE`() {
        for (tool in McpToolPermissions.ISMS_WRITE_TOOLS) {
            assertThat(McpToolPermissions.LISTING[tool]).isEqualTo(setOf(McpPermission.ISMS_WRITE))
            assertThat(McpToolPermissions.CALLING[tool]).isEqualTo(setOf(McpPermission.ISMS_WRITE))
            assertThat(McpToolPermissions.allows(McpToolPermissions.CALLING, tool, setOf(McpPermission.ISMS_READ, McpPermission.ISMS_APPROVE))).isFalse()
        }
        for (tool in McpToolPermissions.ISMS_APPROVE_TOOLS) {
            assertThat(McpToolPermissions.LISTING[tool]).isEqualTo(setOf(McpPermission.ISMS_APPROVE))
            assertThat(McpToolPermissions.CALLING[tool]).isEqualTo(setOf(McpPermission.ISMS_APPROVE))
            assertThat(McpToolPermissions.allows(McpToolPermissions.CALLING, tool, setOf(McpPermission.ISMS_READ, McpPermission.ISMS_WRITE))).isFalse()
        }
    }

    @Test
    fun `the ISMS role and chat event exist`() {
        assertThat(User.Role.valueOf("ISMS_MANAGER")).isNotNull
        assertThat(NotificationEventType.fromNameOrNull("isms_items_overdue")).isEqualTo(NotificationEventType.ISMS_ITEMS_OVERDUE)
    }
}

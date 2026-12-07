package com.secman.service

import com.secman.domain.IsmsCorrectiveAction
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveStatus
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsAuditFindingRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsCorrectiveActionRepository
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Optional

/** Unit tests for the corrective action workflow and its segregation-of-duties rule. */
class IsmsCorrectiveActionServiceTest {

    private val repository = mockk<IsmsCorrectiveActionRepository>()
    private val findings = mockk<IsmsAuditFindingRepository>()
    private val controls = mockk<IsmsControlRepository>()
    private val service = IsmsCorrectiveActionService(repository, findings, controls)
    private lateinit var action: IsmsCorrectiveAction

    @BeforeEach
    fun setUp() {
        action = IsmsCorrectiveAction(id = 7, kind = IsmsCorrectiveKind.NONCONFORMITY, title = "Backups untested")
        every { repository.findById(7) } returns Optional.of(action)
        every { repository.update(any()) } answers { firstArg() }
        every { findings.findByCorrectiveActionIdIn(any()) } returns emptyList()
        every { findings.existsByCorrectiveActionId(any()) } returns false
    }

    @Test
    fun `follows the lifecycle to closure with a second person verifying`() {
        service.transition(7, IsmsCorrectiveStatus.ANALYSIS, null, "alice")
        action.rootCause = "No restore test in the backup procedure"
        service.transition(7, IsmsCorrectiveStatus.IMPLEMENTATION, null, "alice")
        action.correctiveAction = "Quarterly restore test added to the procedure"
        service.transition(7, IsmsCorrectiveStatus.VERIFICATION, null, "alice")
        val closed = service.transition(7, IsmsCorrectiveStatus.CLOSED, "Restore test passed in Q3", "bob")

        assertThat(closed.status).isEqualTo(IsmsCorrectiveStatus.CLOSED)
        assertThat(closed.implementedBy).isEqualTo("alice")
        assertThat(closed.verifiedBy).isEqualTo("bob")
        assertThat(closed.refCode).isEqualTo("CAPA-0007")
    }

    @Test
    fun `refuses verification by the implementer`() {
        action.status = IsmsCorrectiveStatus.VERIFICATION
        action.implementedBy = "alice"
        assertThatThrownBy { service.transition(7, IsmsCorrectiveStatus.CLOSED, "Looks fine", "ALICE") }
            .isInstanceOf(IsmsValidationException::class.java)
            .hasMessageContaining("someone other than the implementer")
    }

    @Test
    fun `requires a root cause for a nonconformity before implementation`() {
        action.status = IsmsCorrectiveStatus.ANALYSIS
        assertThatThrownBy { service.transition(7, IsmsCorrectiveStatus.IMPLEMENTATION, null, "alice") }
            .hasMessageContaining("root cause")
    }

    @Test
    fun `an improvement needs no root cause`() {
        action.kind = IsmsCorrectiveKind.IMPROVEMENT
        action.status = IsmsCorrectiveStatus.ANALYSIS
        assertThat(service.transition(7, IsmsCorrectiveStatus.IMPLEMENTATION, null, "alice").status)
            .isEqualTo(IsmsCorrectiveStatus.IMPLEMENTATION)
    }

    @Test
    fun `closing needs an effectiveness note`() {
        action.status = IsmsCorrectiveStatus.VERIFICATION
        action.implementedBy = "alice"
        assertThatThrownBy { service.transition(7, IsmsCorrectiveStatus.CLOSED, "  ", "bob") }
            .hasMessageContaining("effectiveness")
    }

    @Test
    fun `an ineffective action goes back to implementation and needs a fresh submitter`() {
        action.status = IsmsCorrectiveStatus.VERIFICATION
        action.implementedBy = "alice"
        val reworked = service.transition(7, IsmsCorrectiveStatus.IMPLEMENTATION, "Restore still fails", "bob")
        assertThat(reworked.status).isEqualTo(IsmsCorrectiveStatus.IMPLEMENTATION)
        assertThat(reworked.implementedBy).isNull()
        assertThat(reworked.effectivenessNote).isEqualTo("Restore still fails")
    }

    @Test
    fun `refuses skipping states`() {
        assertThatThrownBy { service.transition(7, IsmsCorrectiveStatus.CLOSED, "done", "bob") }
            .hasMessageContaining("cannot move from OPEN to CLOSED")
        assertThatThrownBy { service.transition(7, IsmsCorrectiveStatus.OPEN, null, "bob") }
            .isInstanceOf(IsmsValidationException::class.java)
    }

    @Test
    fun `an action raised from an audit finding cannot be deleted`() {
        every { findings.existsByCorrectiveActionId(7) } returns true
        assertThatThrownBy { service.delete(7, "alice") }.hasMessageContaining("audit finding")
    }
}

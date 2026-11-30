package com.secman.service

import com.secman.domain.Criticality
import com.secman.domain.Workgroup
import com.secman.domain.WorkgroupAccessChangedEvent
import com.secman.repository.AssetRepository
import com.secman.repository.UserRepository
import com.secman.repository.WorkgroupAdDomainRepository
import com.secman.repository.WorkgroupAwsAccountRepository
import com.secman.repository.WorkgroupRepository
import io.micronaut.context.event.ApplicationEventPublisher
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Optional

class WorkgroupEnabledCacheInvalidationTest {

    private val workgroupRepository = mockk<WorkgroupRepository>()
    private val publisher = mockk<ApplicationEventPublisher<WorkgroupAccessChangedEvent>>(relaxed = true)
    private val safety = mockk<CatchAllWorkgroupSafetyService>(relaxed = true)
    private val service = WorkgroupService(
        workgroupRepository = workgroupRepository,
        userRepository = mockk<UserRepository>(),
        assetRepository = mockk<AssetRepository>(),
        workgroupAwsAccountRepository = mockk<WorkgroupAwsAccountRepository>(),
        workgroupAdDomainRepository = mockk<WorkgroupAdDomainRepository>(),
        validationService = mockk<WorkgroupValidationService>(),
        workgroupAccessChangedPublisher = publisher,
        catchAllWorkgroupSafetyService = safety
    )

    @Test
    fun `recovery requires the membership safety condition to be resolved`() {
        val workgroup = Workgroup(id = 20L, name = "recovery").apply {
            disable("MEMBERSHIP_LIMIT", "MEMBERSHIP_SAFETY_CHECK")
        }
        every { workgroupRepository.findById(20L) } returns Optional.of(workgroup)
        every { workgroupRepository.countUsersByWorkgroupId(20L) } returns 100L andThen 99L
        every { safety.exceedsMembershipLimit(100L) } returns true
        every { safety.exceedsMembershipLimit(99L) } returns false
        every { workgroupRepository.update(workgroup) } returns workgroup

        assertThrows<IllegalArgumentException> { service.updateWorkgroup(id = 20L, enabled = true) }
        assertFalse(workgroup.enabled)
        assertEquals("MEMBERSHIP_LIMIT", workgroup.disabledReason)

        service.updateWorkgroup(id = 20L, enabled = true)
        assertTrue(workgroup.enabled)
        assertEquals(null, workgroup.disabledReason)
        verify(exactly = 1) { publisher.publishEvent(match { it.workgroupIds == setOf(20L) }) }
    }

    @Test
    fun `enabled-state change invalidates MCP asset access cache`() {
        val workgroup = Workgroup(id = 11L, name = "status-change", criticality = Criticality.MEDIUM)
        every { workgroupRepository.findById(11L) } returns Optional.of(workgroup)
        every { workgroupRepository.update(workgroup) } returns workgroup

        service.updateWorkgroup(id = 11L, enabled = false)

        verify(exactly = 1) {
            publisher.publishEvent(match { it.workgroupIds == setOf(11L) })
        }
    }

    @Test
    fun `non-status update does not invalidate MCP asset access cache`() {
        val workgroup = Workgroup(id = 12L, name = "rename-only", criticality = Criticality.MEDIUM)
        every { workgroupRepository.findById(12L) } returns Optional.of(workgroup)
        every { workgroupRepository.existsByNameIgnoreCase("renamed") } returns false
        every { workgroupRepository.update(workgroup) } returns workgroup

        service.updateWorkgroup(id = 12L, name = "renamed")

        verify(exactly = 0) { publisher.publishEvent(any()) }
    }

    @Test
    fun `owner update normalizes email without invalidating asset access cache`() {
        val workgroup = Workgroup(id = 13L, name = "owner-update")
        every { workgroupRepository.findById(13L) } returns Optional.of(workgroup)
        every { workgroupRepository.update(workgroup) } returns workgroup

        service.updateWorkgroup(id = 13L, ownerEmail = " Owner@Example.COM ")

        assertEquals("owner@example.com", workgroup.ownerEmail)
        verify(exactly = 0) { publisher.publishEvent(any()) }
    }

    @Test
    fun `new DevOps workgroup without AD owner is disabled`() {
        every { workgroupRepository.existsByNameIgnoreCase("aws-DevOps-ownerless") } returns false
        every { workgroupRepository.save(any()) } answers { firstArg() }

        val created = service.createWorkgroup(name = "aws-DevOps-ownerless")

        assertFalse(created.enabled)
        assertEquals(null, created.ownerEmail)
    }

    @Test
    fun `new DevOps workgroup with AD owner remains enabled`() {
        every { workgroupRepository.existsByNameIgnoreCase("aws-DevOps-owned") } returns false
        every { workgroupRepository.save(any()) } answers { firstArg() }

        val created = service.createWorkgroup(
            name = "aws-DevOps-owned",
            ownerEmail = " Owner@Example.COM "
        )

        assertTrue(created.enabled)
        assertEquals("owner@example.com", created.ownerEmail)
    }

    @Test
    fun `new non-DevOps workgroup without AD owner remains enabled`() {
        every { workgroupRepository.existsByNameIgnoreCase("aws-Other-ownerless") } returns false
        every { workgroupRepository.save(any()) } answers { firstArg() }

        val created = service.createWorkgroup(name = "aws-Other-ownerless")

        assertTrue(created.enabled)
    }

    @Test
    fun `ownerless DevOps workgroup cannot be enabled and invalidates cache when forced off`() {
        val workgroup = Workgroup(id = 14L, name = "aws-DevOps-ownerless", enabled = true)
        every { workgroupRepository.findById(14L) } returns Optional.of(workgroup)
        every { workgroupRepository.update(workgroup) } returns workgroup

        service.updateWorkgroup(id = 14L, enabled = true)

        assertFalse(workgroup.enabled)
        verify(exactly = 1) {
            publisher.publishEvent(match { it.workgroupIds == setOf(14L) })
        }
    }
}

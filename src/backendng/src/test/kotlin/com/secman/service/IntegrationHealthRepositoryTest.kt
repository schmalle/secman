package com.secman.service

import com.secman.domain.IntegrationScanner
import io.mockk.*
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

class IntegrationHealthRepositoryTest {
    private val em = mockk<EntityManager>()
    private val now = Instant.parse("2026-09-06T12:00:00Z")

    @Test fun `only subjects older than the scanner window are claimed`() {
        val query = mockk<Query>()
        every { em.find(IntegrationScanner::class.java, 1L) } returns IntegrationScanner(id = 1, staleAfterHours = 24)
        every { em.createQuery(any<String>()) } returns query
        every { query.setParameter(any<String>(), any()) } returns query
        every { query.executeUpdate() } returns 2
        assertEquals(2, IntegrationHealthRepository(em).claimStaleSubjects(1, now))
        verify { query.setParameter("cutoff", now.minusSeconds(24 * 3600L)) }
    }

    @Test fun `a disabled scanner claims nothing`() {
        every { em.find(IntegrationScanner::class.java, 1L) } returns IntegrationScanner(id = 1, enabled = false)
        assertEquals(0, IntegrationHealthRepository(em).claimStaleSubjects(1, now))
        verify(exactly = 0) { em.createQuery(any<String>()) }
    }
}

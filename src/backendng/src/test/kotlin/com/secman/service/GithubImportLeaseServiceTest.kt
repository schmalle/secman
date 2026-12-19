package com.secman.service

import com.secman.domain.GithubImportLease
import com.secman.repository.GithubImportLeaseRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Optional

/** Lease acquire, renew, release and expiry against a mocked repository (the conditional UPDATEs are covered by the integration test). */
class GithubImportLeaseServiceTest {

    private lateinit var repository: GithubImportLeaseRepository
    private lateinit var service: GithubImportLeaseService
    private val name = GithubImportLease.LEASE_NAME

    @BeforeEach
    fun setUp() {
        repository = mockk()
        service = GithubImportLeaseService(repository, Duration.ofHours(2))
    }

    @Test
    fun `acquire returns a holder naming the run and sets the expiry one TTL ahead`() {
        val until = slot<Instant>()
        val now = slot<Instant>()
        every { repository.acquire(name, any(), 7L, capture(until), capture(now)) } returns 1

        val holder = service.tryAcquire(7)

        assertThat(holder).isNotNull().endsWith("/run-7").startsWith("proc-")
        assertThat(Duration.between(now.captured, until.captured)).isEqualTo(Duration.ofHours(2))
    }

    @Test
    fun `acquire fails when the lease is held`() {
        every { repository.acquire(any(), any(), any(), any(), any()) } returns 0
        every { repository.findByName(name) } returns Optional.of(GithubImportLease(lockedUntil = Instant.now().plusSeconds(60)))

        assertThat(service.tryAcquire(8)).isNull()
        verify(exactly = 0) { repository.save(any()) }
    }

    @Test
    fun `a missing lease row is recreated and then acquired`() {
        every { repository.acquire(any(), any(), any(), any(), any()) } returnsMany listOf(0, 1)
        every { repository.findByName(name) } returns Optional.empty()
        every { repository.save(any()) } answers { firstArg() }

        assertThat(service.tryAcquire(9)).isNotNull()
        verify { repository.save(any()) }
    }

    @Test
    fun `renew and release are bound to the holder`() {
        every { repository.renew(name, "h1", any()) } returns 1
        every { repository.renew(name, "other", any()) } returns 0
        every { repository.release(name, "h1") } returns 1

        assertThat(service.renew("h1")).isTrue()
        assertThat(service.renew("other")).isFalse()
        service.release("h1")
        verify { repository.release(name, "h1") }
    }

    @Test
    fun `an expired lease reports no running run`() {
        every { repository.findByName(name) } returns
            Optional.of(GithubImportLease(holder = "h", runId = 5, lockedUntil = Instant.now().minusSeconds(5)))
        assertThat(service.runningRunId()).isNull()
    }

    @Test
    fun `an unexpired lease reports its run`() {
        every { repository.findByName(name) } returns
            Optional.of(GithubImportLease(holder = "h", runId = 5, lockedUntil = Instant.now().plusSeconds(60)))
        assertThat(service.runningRunId()).isEqualTo(5)
    }

    @Test
    fun `a free lease reports no running run`() {
        every { repository.findByName(name) } returns Optional.of(GithubImportLease())
        assertThat(service.runningRunId()).isNull()
    }
}

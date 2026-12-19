package com.secman.integration

import com.secman.domain.GithubImportLease
import com.secman.repository.GithubImportLeaseRepository
import com.secman.service.GithubImportLeaseService
import com.secman.testutil.BaseIntegrationTest
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// transactional = false: the lease is a database-level lock, so each thread needs its own committed
// connection. A shared per-test transaction would hide exactly the race this test is about.
@MicronautTest(environments = ["test"], transactional = false)
class GithubImportLeaseIntegrationTest : BaseIntegrationTest() {

    @Inject
    lateinit var leaseService: GithubImportLeaseService

    @Inject
    lateinit var leaseRepository: GithubImportLeaseRepository

    @BeforeEach
    fun resetLease() {
        val lease = leaseRepository.findByName(GithubImportLease.LEASE_NAME).orElseGet { leaseRepository.save(GithubImportLease()) }
        lease.holder = null
        lease.runId = null
        lease.lockedUntil = null
        leaseRepository.update(lease)
    }

    @Test
    fun `of two threads racing for the lease exactly one acquires it`() {
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = listOf(101L, 102L).map { runId ->
                pool.submit<String?> {
                    barrier.await(10, TimeUnit.SECONDS)
                    leaseService.tryAcquire(runId)
                }
            }.map { it.get(30, TimeUnit.SECONDS) }

            assertThat(results.filterNotNull()).hasSize(1)
            val winner = results.filterNotNull().single()
            assertThat(leaseService.runningRunId()).isIn(101L, 102L)
            assertThat(leaseService.renew(winner)).isTrue()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `release frees the lease and an expired lease can be taken over`() {
        val first = leaseService.tryAcquire(1)
        assertThat(first).isNotNull()
        assertThat(leaseService.tryAcquire(2)).isNull()

        leaseService.release(first!!)
        val second = leaseService.tryAcquire(2)
        assertThat(second).isNotNull()

        val lease = leaseRepository.findByName(GithubImportLease.LEASE_NAME).orElseThrow()
        lease.lockedUntil = Instant.now().minusSeconds(10)
        leaseRepository.update(lease)

        assertThat(leaseService.runningRunId()).isNull()
        assertThat(leaseService.renew(second!!)).isTrue().describedAs("renew works while the holder is still recorded")
        lease.lockedUntil = Instant.now().minusSeconds(10)
        leaseRepository.update(lease)
        assertThat(leaseService.tryAcquire(3)).isNotNull()
        assertThat(leaseService.renew(second)).isFalse()
    }
}

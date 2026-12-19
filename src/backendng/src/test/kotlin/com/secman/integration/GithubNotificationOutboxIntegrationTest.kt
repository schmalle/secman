package com.secman.integration

import com.secman.repository.GithubRepoNotificationRepository
import com.secman.service.GithubNotificationOutbox
import com.secman.service.NotificationPolicy
import com.secman.testutil.BaseIntegrationTest
import io.micronaut.data.model.Pageable
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The outbox against MariaDB: `INSERT IGNORE` on the unique event key, the conditional claim and the marks.
 * Not transactional, because the dedupe is a database-level guarantee: each thread needs a committed
 * connection of its own, and a per-test transaction would hide exactly the race this test is about.
 */
@MicronautTest(environments = ["test"], transactional = false)
class GithubNotificationOutboxIntegrationTest : BaseIntegrationTest() {

    @Inject
    lateinit var notifications: GithubRepoNotificationRepository

    private val keys = mutableListOf<String>()

    private fun key(suffix: String) = GithubNotificationOutbox.eventKey(NotificationPolicy.DIGEST, "it-$suffix@corp.example", "2099-W01", listOf(1), "fp").also { keys.add(it) }

    private fun reserve(key: String) = notifications.reserve(
        key, "DIGEST", "2099-W01", "it@corp.example", "OWNER", "1", "tester", "send-1", "subject", "text", "html", LocalDateTime.now()
    )

    @AfterEach
    fun cleanUp() {
        keys.forEach { notifications.findByEventKey(it).ifPresent { row -> notifications.delete(row) } }
    }

    @Test
    fun `an identical event reserves exactly once`() {
        val key = key("once")

        assertThat(reserve(key)).isEqualTo(1)
        assertThat(reserve(key)).isEqualTo(0)
        assertThat(notifications.findByEventKey(key).get().status).isEqualTo("PENDING")
    }

    @Test
    fun `of two threads reserving the same event exactly one wins`() {
        val key = key("race")
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = (1..2).map { pool.submit<Int> { barrier.await(10, TimeUnit.SECONDS); reserve(key) } }.map { it.get(30, TimeUnit.SECONDS) }
            assertThat(results.sorted()).containsExactly(0, 1)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a fresh row is claimed once, marked sent without its bodies, and a sent row cannot be claimed again`() {
        val key = key("claim")
        reserve(key)
        val id = notifications.findByEventKey(key).get().id!!

        assertThat(notifications.claim(id, false, 5, "tester", "send-1", LocalDateTime.now())).isEqualTo(1)
        assertThat(notifications.claim(id, false, 5, "tester", "send-2", LocalDateTime.now())).isEqualTo(0)
        assertThat(notifications.markSent(id, LocalDateTime.now())).isEqualTo(1)

        val row = notifications.findByEventKey(key).get()
        assertThat(row.status).isEqualTo("SENT")
        assertThat(row.attempts).isEqualTo(1)
        assertThat(row.bodyText).isNull()
        assertThat(row.bodyHtml).isNull()
        assertThat(notifications.claim(id, true, 5, "tester", "send-3", LocalDateTime.now())).isEqualTo(0)
    }

    @Test
    fun `a failed row is retryable until the attempt cap`() {
        val key = key("retry")
        reserve(key)
        val id = notifications.findByEventKey(key).get().id!!
        notifications.claim(id, false, 3, "tester", "s", LocalDateTime.now())
        notifications.markFailed(id, "SEND_ERROR")

        assertThat(notifications.findRetryable("DIGEST", "2099-W01", 3, Pageable.from(0, 50)).map { it.id }).contains(id)
        assertThat(notifications.claim(id, true, 3, "tester", "s2", LocalDateTime.now())).isEqualTo(1)
        notifications.markFailed(id, "SEND_ERROR")
        assertThat(notifications.claim(id, true, 3, "tester", "s3", LocalDateTime.now())).isEqualTo(1)
        notifications.markFailed(id, "SEND_ERROR")

        assertThat(notifications.claim(id, true, 3, "tester", "s4", LocalDateTime.now())).isEqualTo(0)
        assertThat(notifications.findRetryable("DIGEST", "2099-W01", 3, Pageable.from(0, 50)).map { it.id }).doesNotContain(id)
    }
}

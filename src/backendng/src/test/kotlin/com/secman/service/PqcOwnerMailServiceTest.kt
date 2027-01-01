package com.secman.service

import com.secman.domain.NotificationLog
import com.secman.domain.PqcObservation
import com.secman.dto.PqcSendRequest
import com.secman.repository.NotificationLogRepository
import com.secman.repository.UserRepository
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.concurrent.CompletableFuture

/** Who is due, who receives, and what is recorded; persistence and SMTP are mocked. */
class PqcOwnerMailServiceTest {
    private val store = mockk<PqcOwnerMailStore>()
    private val resolver = mockk<AwsAccountRecipientResolver>()
    private val users = mockk<UserRepository>()
    private val logs = mockk<NotificationLogRepository>()
    private val email = mockk<EmailService>()
    private val settings = mockk<AppSettingsService>()
    private val service = PqcOwnerMailService(store, resolver, users, logs, email, EmailTemplateRenderer(), settings, 30, 30)
    private val changed = Instant.now().minus(Duration.ofDays(10))
    private val saved = mutableListOf<NotificationLog>()

    private fun asset(id: Long, owner: String? = "alice", account: String? = null) = PqcMailAsset(id, "host$id.example.test", owner,
        account, listOf(PqcObservation(assetId = id, host = "host$id.example.test", status = "CLASSICAL_ONLY",
            observedAt = Instant.now(), statusChangedAt = changed)))

    private fun given(vararg assets: PqcMailAsset, lastMailed: Map<Pair<Long, String>, Instant> = emptyMap()) {
        every { store.batch(0, any(), any()) } returns PqcMailBatch(assets.toList(), lastMailed)
    }

    @BeforeEach
    fun setUp() {
        val alice = TestDataFactory.createRegularUser().also { it.email = "alice@example.test" }
        every { users.findByUsername(any()) } returns Optional.empty()
        every { users.findByEmailIgnoreCase(any()) } returns Optional.empty()
        every { users.findByUsername("alice") } returns Optional.of(alice)
        every { settings.getBaseUrl() } returns "https://secman.example.test"
        every { email.sendEmail(any(), any(), any(), any()) } returns CompletableFuture.completedFuture(true)
        every { logs.saveAll(any<Iterable<NotificationLog>>()) } answers {
            firstArg<Iterable<NotificationLog>>().toList().also { saved += it }
        }
    }

    @Test
    fun `dry run previews without sending or recording`() {
        given(asset(1))
        val result = service.send(PqcSendRequest(), "test")
        assertThat(result.recipients.single().email).isEqualTo("alice@example.test")
        assertThat(result.emailsSent).isZero()
        verify(exactly = 0) { email.sendEmail(any(), any(), any(), any()) }
        assertThat(saved).isEmpty()
    }

    @Test
    fun `one mail per recipient with one log row per asset`() {
        given(asset(1), asset(2))
        val html = slot<String>()
        every { email.sendEmail(any(), any(), any(), capture(html)) } returns CompletableFuture.completedFuture(true)
        val result = service.send(PqcSendRequest(dryRun = false), "test")
        assertThat(result.emailsSent).isEqualTo(1)
        assertThat(saved.map { it.assetId to it.status }).containsExactly(1L to "SENT", 2L to "SENT")
        assertThat(html.captured).contains("host1.example.test", "host2.example.test", "X25519MLKEM768")
    }

    @Test
    fun `mailed again only after a status change, the reminder interval or force`() {
        val key = 1L to "alice@example.test"
        fun recipients(last: Instant, force: Boolean = false): Int {
            given(asset(1), lastMailed = mapOf(key to last))
            return service.send(PqcSendRequest(force = force), "test").recipientsResolved
        }
        assertThat(recipients(changed.plusSeconds(60))).isZero()
        assertThat(recipients(changed.minusSeconds(60))).isEqualTo(1)
        assertThat(recipients(Instant.now().minus(Duration.ofDays(31)))).isEqualTo(1)
        assertThat(recipients(changed.plusSeconds(60), force = true)).isEqualTo(1)
    }

    @Test
    fun `account recipients are resolved once and unknown owner addresses are never mailed`() {
        every { resolver.resolveAwsAccountRecipients("111111111111") } returns setOf("cloud@example.test", "bad,address")
        given(asset(1, "alice", "111111111111"), asset(2, "alice", "111111111111"), asset(3, "stranger@example.test"))
        val result = service.send(PqcSendRequest(), "test")
        assertThat(result.recipients.map { it.email }).containsExactly("cloud@example.test")
        assertThat(result.unmappedAssets).containsExactly("host3.example.test")
        assertThat(result.assetsConsidered).isEqualTo(3)
        verify(exactly = 1) { resolver.resolveAwsAccountRecipients("111111111111") }
    }

    @Test
    fun `failed delivery is recorded as failed and a concurrent run is refused`() {
        given(asset(1))
        every { email.sendEmail(any(), any(), any(), any()) } answers {
            assertThatThrownBy { service.send(PqcSendRequest(), "second") }
                .isInstanceOfSatisfying(HttpStatusException::class.java) { assertThat(it.status).isEqualTo(HttpStatus.CONFLICT) }
            CompletableFuture.completedFuture(false)
        }
        val result = service.send(PqcSendRequest(dryRun = false), "test")
        assertThat(result.status).isEqualTo("PARTIAL")
        assertThat(saved.single().status).isEqualTo("FAILED")
    }

    @Test
    fun `an account that resolves to nobody falls back to an owner who is a user`() {
        every { resolver.resolveAwsAccountRecipients("222222222222") } returns setOf("bad,address")
        given(asset(1, "alice", "222222222222"), asset(2, "stranger@example.test", "222222222222"))
        val result = service.send(PqcSendRequest(), "test")
        assertThat(result.recipients.map { it.email to it.assetCount }).containsExactly("alice@example.test" to 1)
        assertThat(result.unmappedAssets).containsExactly("host2.example.test")
    }

    @Test
    fun `candidates and their endpoints are limited to the maximum observation age`() {
        val since = slot<Instant>()
        every { store.batch(0, capture(since), any()) } returns PqcMailBatch(emptyList(), emptyMap())
        service.send(PqcSendRequest(), "test")
        assertThat(Duration.between(since.captured, Instant.now()).toDays()).isEqualTo(30)
    }

    @Test
    fun `a present but blank recipient filter is refused instead of mailing everyone`() {
        given(asset(1))
        listOf("", "   ").forEach {
            assertThatThrownBy { service.send(PqcSendRequest(dryRun = false, onlyEmail = it), "test") }
                .isInstanceOfSatisfying(HttpStatusException::class.java) { e -> assertThat(e.status).isEqualTo(HttpStatus.BAD_REQUEST) }
        }
        verify(exactly = 0) { email.sendEmail(any(), any(), any(), any()) }
    }
}

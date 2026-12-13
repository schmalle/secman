package com.secman.filter

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FixedWindowLimiterTest {

    @Test
    fun `allows up to the limit then rejects`() {
        val limiter = FixedWindowLimiter(3)
        val results = (1..5).map { limiter.tryAcquire("export|10.0.0.1") }
        assertThat(results).containsExactly(true, true, true, false, false)
    }

    @Test
    fun `counts each key separately`() {
        val limiter = FixedWindowLimiter(1)
        assertThat(limiter.tryAcquire("export|10.0.0.1")).isTrue()
        assertThat(limiter.tryAcquire("export|10.0.0.1")).isFalse()
        assertThat(limiter.tryAcquire("export|10.0.0.2")).isTrue()
        assertThat(limiter.tryAcquire("classify|10.0.0.1")).isTrue()
    }

    @Test
    fun `window expires`() {
        val limiter = FixedWindowLimiter(1, windowSeconds = 1)
        assertThat(limiter.tryAcquire("k")).isTrue()
        assertThat(limiter.tryAcquire("k")).isFalse()
        Thread.sleep(1_200)
        assertThat(limiter.tryAcquire("k")).isTrue()
    }
}

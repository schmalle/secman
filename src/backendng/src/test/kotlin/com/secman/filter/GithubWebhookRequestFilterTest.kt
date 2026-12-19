package com.secman.filter

import com.secman.service.GithubWebhookSettings
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.http.filter.ServerFilterPhase
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import reactor.core.publisher.Flux
import java.util.OptionalLong

/** The pre-body gate: switch, declared length, and its place inside the security-headers filter. */
class GithubWebhookRequestFilterTest {

    private fun settings(enabled: Boolean = true) = GithubWebhookSettings(enabled, 2048, 1000, 50, 7)

    private fun request(length: OptionalLong): HttpRequest<*> {
        val headers = mockk<HttpHeaders>()
        every { headers.contentLength() } returns length
        return mockk<HttpRequest<*>>().also { every { it.headers } returns headers }
    }

    private fun chain(): ServerFilterChain = mockk<ServerFilterChain>().also {
        every { it.proceed(any()) } returns Flux.just<MutableHttpResponse<*>>(HttpResponse.ok<Any>())
    }

    private fun status(filter: GithubWebhookRequestFilter, length: OptionalLong, chain: ServerFilterChain = chain()) =
        Flux.from(filter.doFilter(request(length), chain)).blockFirst()!!.status

    @Test
    fun `a switched-off endpoint is a plain 404 and the chain is not entered`() {
        val chain = chain()
        assertThat(status(GithubWebhookRequestFilter(settings(enabled = false)), OptionalLong.of(10), chain)).isEqualTo(HttpStatus.NOT_FOUND)
        verify(exactly = 0) { chain.proceed(any()) }
    }

    @Test
    fun `a request without a Content-Length is refused with 411`() {
        assertThat(status(GithubWebhookRequestFilter(settings()), OptionalLong.empty())).isEqualTo(HttpStatus.LENGTH_REQUIRED)
    }

    @Test
    fun `a declared length over the limit is a 413 before the body is read`() {
        val chain = chain()
        assertThat(status(GithubWebhookRequestFilter(settings()), OptionalLong.of(2049), chain)).isEqualTo(HttpStatus.REQUEST_ENTITY_TOO_LARGE)
        verify(exactly = 0) { chain.proceed(any()) }
    }

    @Test
    fun `a length at the limit proceeds`() {
        assertThat(status(GithubWebhookRequestFilter(settings()), OptionalLong.of(2048))).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `the filter covers only POST to the webhook path and sits inside the security headers filter`() {
        val annotation = GithubWebhookRequestFilter::class.java.getAnnotation(Filter::class.java)
        assertThat(annotation.value).containsExactly("/api/public/github/webhooks/**")
        assertThat(annotation.methods.map { it.name }).containsExactly("POST")
        assertThat(GithubWebhookRequestFilter(settings()).order).isGreaterThan(ServerFilterPhase.SECURITY.order())
    }
}

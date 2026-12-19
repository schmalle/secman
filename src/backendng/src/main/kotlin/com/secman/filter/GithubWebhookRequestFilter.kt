package com.secman.filter

import com.secman.service.GithubWebhookSettings
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.http.filter.ServerFilterPhase
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux

/**
 * First gate of the public webhook endpoint: answers before the body is buffered. A switched-off
 * endpoint is a plain 404, a request without a Content-Length is refused (411, GitHub always sends
 * one) and a declared length over `secman.github.webhooks.max-body-bytes` is a 413. The controller
 * checks the received size again, because a declared length is not proof. It runs inside
 * [SecurityHeadersFilter] so even these answers carry the security headers.
 */
@Filter(value = ["/api/public/github/webhooks/**"], methods = [HttpMethod.POST])
class GithubWebhookRequestFilter(private val settings: GithubWebhookSettings) : HttpServerFilter {

    override fun doFilter(request: HttpRequest<*>, chain: ServerFilterChain): Publisher<MutableHttpResponse<*>> {
        if (!settings.enabled) return answer(HttpStatus.NOT_FOUND, null)
        val length = request.headers.contentLength()
        if (!length.isPresent) return answer(HttpStatus.LENGTH_REQUIRED, "Content-Length is required")
        if (length.asLong > settings.maxBodyBytes) return answer(HttpStatus.REQUEST_ENTITY_TOO_LARGE, "Payload too large")
        return chain.proceed(request)
    }

    private fun answer(status: HttpStatus, message: String?): Publisher<MutableHttpResponse<*>> {
        val response: MutableHttpResponse<*> =
            if (message == null) HttpResponse.status<Any>(status) else HttpResponse.status<Any>(status).body(mapOf("error" to message))
        return Flux.just(response)
    }

    /** Inside the security-headers filter (lower runs first), so its headers are added to these answers too. */
    override fun getOrder(): Int = ServerFilterPhase.SECURITY.order() + 20
}

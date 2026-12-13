package com.secman.filter

import com.github.benmanes.caffeine.cache.Caffeine
import com.secman.service.TrustedProxyResolver
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import org.reactivestreams.Publisher
import org.slf4j.LoggerFactory
import reactor.core.publisher.Flux
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Per-address request cap for the two anonymous routes that are expensive or write data:
 * the public requirement exports (a full document is built in memory) and the public demand
 * classification (every call stores a row).
 *
 * shortcut: counters live in this process, so with several backend instances the effective
 * limit is multiplied by the instance count; move the counters to the database if we scale out.
 */
@Filter(
    value = ["/api/requirements/export/**", "/api/classification/public/classify"],
    methods = [HttpMethod.GET, HttpMethod.POST]
)
class AnonymousAbuseFilter(private val trustedProxyResolver: TrustedProxyResolver) : HttpServerFilter {

    private val logger = LoggerFactory.getLogger(AnonymousAbuseFilter::class.java)
    private val limiter = FixedWindowLimiter(MAX_REQUESTS_PER_MINUTE)

    override fun doFilter(request: HttpRequest<*>, chain: ServerFilterChain): Publisher<MutableHttpResponse<*>> {
        val forwarded = request.headers.get("X-Forwarded-For")?.takeIf { it.length <= 256 }
        val client = trustedProxyResolver.resolveClientAddress(request.remoteAddress.address, forwarded)
        val group = if (request.uri.path.startsWith("/api/classification/")) "classify" else "export"
        if (limiter.tryAcquire("$group|$client")) {
            return chain.proceed(request)
        }
        logger.warn("Anonymous-route rate limit exceeded: group={} client={}", group, client)
        val tooMany: MutableHttpResponse<*> = io.micronaut.http.HttpResponse.status<Any>(HttpStatus.TOO_MANY_REQUESTS)
            .header("Retry-After", "60")
            .body(mapOf("error" to "Too many requests. Try again in a minute."))
        return Flux.just(tooMany)
    }

    companion object {
        const val MAX_REQUESTS_PER_MINUTE = 20
    }
}

/** Counts calls per key inside a one-minute window that starts at the key's first call. */
class FixedWindowLimiter(private val maxPerWindow: Int, windowSeconds: Long = 60) {
    private val counters = Caffeine.newBuilder()
        .expireAfterWrite(windowSeconds, TimeUnit.SECONDS)
        .maximumSize(50_000)
        .build<String, AtomicInteger>()

    fun tryAcquire(key: String): Boolean = counters.get(key) { AtomicInteger() }.incrementAndGet() <= maxPerWindow
}

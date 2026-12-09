package com.secman.service

import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Produces
import io.micronaut.http.server.exceptions.ExceptionHandler
import jakarta.inject.Singleton

/** The AI service could not be reached or answered with an error. The text is generic; detail goes to the log. */
class IsmsAiUpstreamException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** The model answered, but not in the shape secman requires. */
class IsmsAiOutputException(message: String) : RuntimeException(message)

/** A second job of a kind that may only run once at a time. */
class IsmsAiConflictException(message: String) : RuntimeException(message)

/** Answers a duplicate exclusive job with 409 and its secman-written message. */
@Produces
@Singleton
@Requires(classes = [IsmsAiConflictException::class])
class IsmsAiConflictExceptionHandler : ExceptionHandler<IsmsAiConflictException, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: IsmsAiConflictException): HttpResponse<*> =
        HttpResponse.status<Any>(io.micronaut.http.HttpStatus.CONFLICT).body(mapOf("error" to exception.message))
}

/** A direct (non-job) AI request that failed upstream answers 502 with the generic message. */
@Produces
@Singleton
@Requires(classes = [IsmsAiUpstreamException::class])
class IsmsAiUpstreamExceptionHandler : ExceptionHandler<IsmsAiUpstreamException, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: IsmsAiUpstreamException): HttpResponse<*> =
        HttpResponse.status<Any>(io.micronaut.http.HttpStatus.BAD_GATEWAY).body(mapOf("error" to exception.message))
}

/** Same for an answer secman cannot use. */
@Produces
@Singleton
@Requires(classes = [IsmsAiOutputException::class])
class IsmsAiOutputExceptionHandler : ExceptionHandler<IsmsAiOutputException, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: IsmsAiOutputException): HttpResponse<*> =
        HttpResponse.status<Any>(io.micronaut.http.HttpStatus.BAD_GATEWAY).body(mapOf("error" to exception.message))
}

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

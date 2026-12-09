package com.secman.exception

import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Produces
import io.micronaut.http.server.exceptions.ExceptionHandler
import jakarta.inject.Singleton

/**
 * A broken ISMS business rule or invalid input. The message is always written by secman code,
 * never copied from a driver or library, so it is safe to return to the client.
 */
class IsmsValidationException(message: String) : RuntimeException(message)

/** An ISMS record that does not exist. Answered with a bare 404. */
class IsmsNotFoundException(what: String) : RuntimeException("$what not found")

/** Answers a broken business rule with 400 and its secman-written message. */
@Produces
@Singleton
@Requires(classes = [IsmsValidationException::class])
class IsmsValidationExceptionHandler : ExceptionHandler<IsmsValidationException, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: IsmsValidationException): HttpResponse<*> =
        HttpResponse.badRequest(mapOf("error" to exception.message))
}

/** Answers a missing record with a bare 404 that reveals nothing further. */
@Produces
@Singleton
@Requires(classes = [IsmsNotFoundException::class])
class IsmsNotFoundExceptionHandler : ExceptionHandler<IsmsNotFoundException, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: IsmsNotFoundException): HttpResponse<*> =
        HttpResponse.notFound(mapOf("error" to "Not found"))
}

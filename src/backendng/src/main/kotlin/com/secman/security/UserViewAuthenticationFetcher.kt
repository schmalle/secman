package com.secman.security

import io.micronaut.http.HttpRequest
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.filters.AuthenticationFetcher
import io.micronaut.security.token.TokenAuthenticationFetcher
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono

/** Applies [UserView] before any security rule sees the roles. */
@Singleton
class UserViewAuthenticationFetcher(
    private val tokens: TokenAuthenticationFetcher
) : AuthenticationFetcher<HttpRequest<*>> {

    override fun getOrder(): Int = TokenAuthenticationFetcher.ORDER - 1

    override fun fetchAuthentication(request: HttpRequest<*>): Publisher<Authentication> {
        if (request.cookies.findCookie(UserView.COOKIE).map { it.value }.orElse(null) != UserView.COOKIE_VALUE) {
            return Mono.empty()
        }
        return Mono.from(tokens.fetchAuthentication(request)).map { authentication ->
            if ("SECCHAMPION" !in authentication.roles) return@map authentication
            // The signed roles, so the stale-token check still sees what was removed.
            request.setAttribute(UserView.REQUEST_ATTRIBUTE, authentication.roles.toSet())
            Authentication.build(
                authentication.name,
                UserView.reduce(authentication.roles),
                authentication.attributes - "roles"
            )
        }
    }
}

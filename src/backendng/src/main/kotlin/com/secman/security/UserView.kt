package com.secman.security

import com.secman.domain.User
import io.micronaut.http.context.ServerRequestContext

/**
 * A SECCHAMPION's opt-in "user view": the request runs without the elevated roles.
 * It can only remove rights, so the client-set cookie needs no protection.
 */
object UserView {
    const val COOKIE = "secman_view"
    const val COOKIE_VALUE = "user"
    const val REQUEST_ATTRIBUTE = "secman.userView"
    private val ELEVATED = setOf("ADMIN", "SECCHAMPION")

    fun reduce(roles: Collection<String>): List<String> = roles.filterNot { it in ELEVATED }

    /** False outside a web request (MCP delegation, background jobs). */
    fun isActive(): Boolean = ServerRequestContext.currentRequest<Any>()
        .map { it.getAttribute(REQUEST_ATTRIBUTE).isPresent }
        .orElse(false)
}

/** Use instead of [User.roles] wherever a web request is authorized from the database row. */
val User.effectiveRoles: Set<User.Role>
    get() {
        if (!UserView.isActive()) return roles
        val kept = UserView.reduce(roles.map { it.name }).toSet()
        return roles.filterTo(mutableSetOf()) { it.name in kept }
    }

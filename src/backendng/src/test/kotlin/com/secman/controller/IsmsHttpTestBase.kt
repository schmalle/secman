package com.secman.controller

import com.secman.domain.User
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import jakarta.inject.Inject
import org.junit.jupiter.api.BeforeEach

/**
 * Shared HTTP plumbing of the ISMS audit package, review mail and AI integration tests: one ISMS
 * manager, one security champion and one plain user, and per-call authentication.
 */
abstract class IsmsHttpTestBase(private val prefix: String) : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    protected lateinit var manager: User
    protected lateinit var champion: User
    protected lateinit var plainUser: User
    protected var suffix = System.nanoTime()

    @BeforeEach
    fun createUsers() {
        suffix = System.nanoTime()
        manager = userRepository.save(
            TestDataFactory.createUserWithRoles("$prefix-mgr-$suffix", "$prefix-mgr-$suffix@test.com", User.Role.USER, User.Role.ISMS_MANAGER)
        )
        champion = userRepository.save(TestDataFactory.createSecChampionUser("$prefix-sc-$suffix", "$prefix-sc-$suffix@test.com"))
        plainUser = userRepository.save(TestDataFactory.createRegularUser("$prefix-usr-$suffix", "$prefix-usr-$suffix@test.com"))
    }

    protected fun token(user: User) = TestAuthHelper.getAuthToken(client, user.username)

    /** Always pass a fresh request: a reused MutableHttpRequest keeps its first Authorization header. */
    @Suppress("UNCHECKED_CAST")
    protected fun call(request: MutableHttpRequest<*>, user: User): Map<String, Any?> =
        client.toBlocking().retrieve(request.bearerAuth(token(user)) as HttpRequest<Any>, Map::class.java) as Map<String, Any?>

    protected fun status(request: MutableHttpRequest<*>, user: User): HttpStatus = try {
        @Suppress("UNCHECKED_CAST")
        client.toBlocking().exchange(request.bearerAuth(token(user)) as HttpRequest<Any>, String::class.java).status
    } catch (e: HttpClientResponseException) {
        e.status
    }
}

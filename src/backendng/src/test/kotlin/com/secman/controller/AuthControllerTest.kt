package com.secman.controller

import com.secman.domain.User
import com.secman.domain.Workgroup
import com.secman.domain.WorkgroupAwsAccount
import com.secman.dto.AccountVulnsSummaryDto
import com.secman.repository.UserRepository
import com.secman.repository.WorkgroupAwsAccountRepository
import com.secman.repository.WorkgroupRepository
import com.secman.service.AuthCookieService
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.serde.annotation.Serdeable
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*

/**
 * Integration tests for AuthController.
 *
 * Tests authentication flows:
 * - Login with valid credentials
 * - Login rejection for invalid credentials
 * - Token validation via status endpoint
 */
@DisplayName("AuthController Tests")
@MicronautTest(environments = ["test"], transactional = false)
class AuthControllerTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var workgroups: WorkgroupRepository

    @Inject
    lateinit var workgroupAccounts: WorkgroupAwsAccountRepository

    private lateinit var testUser: User

    @Serdeable
    data class LoginRequest(val username: String, val password: String)

    @Serdeable
    data class LoginResponse(
        val id: Long,
        val username: String,
        val email: String,
        val roles: List<String>
    )

    @Serdeable
    data class StatusResponse(
        val id: Long,
        val username: String,
        val email: String,
        val roles: List<String>,
        val accountVulnsAvailable: Boolean
    )

    @BeforeEach
    fun setupTestUser() {
        testUser = userRepository.save(TestDataFactory.createAdminUser(
            username = "auth-test-${System.nanoTime()}",
            email = "auth-test-${System.nanoTime()}@test.com"
        ))
    }

    @AfterEach
    fun removeTestUser() {
        userRepository.deleteById(testUser.id!!)
    }

    @Nested
    @DisplayName("Login Tests")
    inner class LoginTests {

        @Test
        @DisplayName("AC-001: Login returns JWT token")
        fun `login_returnsJwtToken`() {
            // Given: Valid credentials
            val request = LoginRequest(testUser.username, TestDataFactory.DEFAULT_PASSWORD)

            // When: POST to login
            val response = client.toBlocking().exchange(
                HttpRequest.POST("/api/auth/login", request),
                LoginResponse::class.java
            )

            // Then: HTTP 200 with valid response
            assertThat(response.status).isEqualTo(HttpStatus.OK)
            val body = response.body()!!
            assertThat(response.cookies.get(AuthCookieService.AUTH_COOKIE_NAME)?.value).isNotBlank()
            assertThat(body.username).isEqualTo(testUser.username)
            assertThat(body.email).isEqualTo(testUser.email)
            assertThat(body.roles).contains("ADMIN")
        }

        @Test
        @DisplayName("AC-002: Login rejects invalid credentials")
        fun `login_rejectsInvalidCredentials`() {
            // Given: Wrong password
            val request = LoginRequest(testUser.username, "wrongpassword")

            // When/Then: Should throw 401
            val exception = assertThrows<HttpClientResponseException> {
                client.toBlocking().exchange(
                    HttpRequest.POST("/api/auth/login", request),
                    LoginResponse::class.java
                )
            }

            assertThat(exception.status).isEqualTo(HttpStatus.UNAUTHORIZED)
        }

        @Test
        @DisplayName("AC-003: Login rejects empty username")
        fun `login_rejectsEmptyUsername`() {
            // Given: Empty username
            val request = LoginRequest("", TestDataFactory.DEFAULT_PASSWORD)

            // When/Then: Should throw 400
            val exception = assertThrows<HttpClientResponseException> {
                client.toBlocking().exchange(
                    HttpRequest.POST("/api/auth/login", request),
                    LoginResponse::class.java
                )
            }

            assertThat(exception.status).isEqualTo(HttpStatus.BAD_REQUEST)
        }

        @Test
        @DisplayName("AC-004: Login rejects empty password")
        fun `login_rejectsEmptyPassword`() {
            // Given: Empty password
            val request = LoginRequest(testUser.username, "")

            // When/Then: Should throw 400
            val exception = assertThrows<HttpClientResponseException> {
                client.toBlocking().exchange(
                    HttpRequest.POST("/api/auth/login", request),
                    LoginResponse::class.java
                )
            }

            assertThat(exception.status).isEqualTo(HttpStatus.BAD_REQUEST)
        }
    }

    /** Client addresses are simulated with X-Forwarded-For, which the loopback test peer is trusted to set. */
    @Nested
    @DisplayName("Login Rate Limit Tests")
    inner class LoginRateLimitTests {

        private fun attempt(username: String, password: String, ip: String): HttpStatus =
            try {
                client.toBlocking().exchange(
                    HttpRequest.POST("/api/auth/login", LoginRequest(username, password))
                        .header("X-Forwarded-For", ip),
                    String::class.java
                ).status
            } catch (e: HttpClientResponseException) {
                e.status
            }

        private fun newUser(tag: String): User {
            val name = "rl-$tag-${System.nanoTime()}"
            return userRepository.save(TestDataFactory.createRegularUser(username = name, email = "$name@example.test"))
        }

        private fun withUsers(count: Int, block: (List<User>) -> Unit) {
            val users = (1..count).map { newUser("u$it") }
            try {
                block(users)
            } finally {
                users.forEach { userRepository.deleteById(it.id!!) }
            }
        }

        @Test
        fun `account lockout applies to the offending address only`() = withUsers(1) { (victim) ->
            repeat(5) {
                assertThat(attempt(victim.username, "wrong-password", "203.0.113.10")).isEqualTo(HttpStatus.UNAUTHORIZED)
            }
            assertThat(attempt(victim.username, "wrong-password", "203.0.113.10")).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
            assertThat(attempt(victim.username, TestDataFactory.DEFAULT_PASSWORD, "203.0.113.11")).isEqualTo(HttpStatus.OK)
        }

        @Test
        fun `one address cannot spray passwords across many usernames`() = withUsers(9) { users ->
            val victims = users.take(8)
            // 30 failures, at most 4 per username, so no account pair is locked
            repeat(30) { i ->
                assertThat(attempt(victims[i % 8].username, "wrong-password", "198.51.100.20")).isEqualTo(HttpStatus.UNAUTHORIZED)
            }
            val fresh = users.last()
            assertThat(attempt(fresh.username, TestDataFactory.DEFAULT_PASSWORD, "198.51.100.20")).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
            assertThat(attempt(fresh.username, TestDataFactory.DEFAULT_PASSWORD, "198.51.100.21")).isEqualTo(HttpStatus.OK)
        }

        @Test
        fun `successful login does not reset the address budget`() = withUsers(9) { users ->
            val clientIp = "198.51.100.30"
            val sprayed = users.take(8)
            repeat(29) { i ->
                assertThat(attempt(sprayed[i % 8].username, "wrong-password", clientIp)).isEqualTo(HttpStatus.UNAUTHORIZED)
            }
            val own = users.last()
            assertThat(attempt(own.username, TestDataFactory.DEFAULT_PASSWORD, clientIp)).isEqualTo(HttpStatus.OK)
            assertThat(attempt(sprayed[0].username, "wrong-password", clientIp)).isEqualTo(HttpStatus.UNAUTHORIZED)
            assertThat(attempt(own.username, TestDataFactory.DEFAULT_PASSWORD, clientIp)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
        }
    }

    @Nested
    @DisplayName("Status Endpoint Tests")
    inner class StatusTests {

        @Test
        fun `workgroup account without current assets is available after login`() {
            val suffix = System.nanoTime()
            val group = workgroups.save(Workgroup(name = "auth-aws-$suffix"))
            val account = workgroupAccounts.save(WorkgroupAwsAccount(
                workgroup = group, awsAccountId = "123456789012", createdBy = null
            ))
            val member = userRepository.save(TestDataFactory.createRegularUser(
                username = "auth-aws-$suffix", email = "auth-aws-$suffix@example.test"
            ).apply { workgroups = mutableSetOf(group) })
            try {
                val login = client.toBlocking().exchange(
                    HttpRequest.POST("/api/auth/login", LoginRequest(member.username, TestDataFactory.DEFAULT_PASSWORD)),
                    LoginResponse::class.java
                )
                val cookie = requireNotNull(login.cookies.get(AuthCookieService.AUTH_COOKIE_NAME))

                fun status() = client.toBlocking().retrieve(
                    HttpRequest.GET<Any>("/api/auth/status").cookie(cookie), StatusResponse::class.java
                )

                assertThat(status().accountVulnsAvailable).isTrue()
                val summary = client.toBlocking().retrieve(
                    HttpRequest.GET<Any>("/api/account-vulns").cookie(cookie), AccountVulnsSummaryDto::class.java
                )
                assertThat(summary.accountGroups.single().awsAccountId).isEqualTo(account.awsAccountId)
                assertThat(summary.accountGroups.single().assets).isEmpty()

                group.enabled = false
                workgroups.update(group)
                assertThat(status().accountVulnsAvailable).isFalse()
            } finally {
                workgroupAccounts.delete(account)
                userRepository.deleteById(member.id!!)
                workgroups.deleteById(group.id!!)
            }
        }

        @Test
        @DisplayName("AC-005: Status returns user info with valid token")
        fun `status_returnsUserInfo`() {
            // Given: Valid token from login
            val loginRequest = LoginRequest(testUser.username, TestDataFactory.DEFAULT_PASSWORD)
            val loginResponse = client.toBlocking().exchange(
                HttpRequest.POST("/api/auth/login", loginRequest),
                LoginResponse::class.java
            )
            val cookie = loginResponse.cookies.get(AuthCookieService.AUTH_COOKIE_NAME)
                ?: throw IllegalStateException("Login response did not include ${AuthCookieService.AUTH_COOKIE_NAME} cookie")

            // When: GET status with login cookie
            val response = client.toBlocking().exchange(
                HttpRequest.GET<Any>("/api/auth/status").cookie(cookie),
                StatusResponse::class.java
            )

            // Then: Returns user info
            assertThat(response.status).isEqualTo(HttpStatus.OK)
            val body = response.body()!!
            assertThat(body.username).isEqualTo(testUser.username)
            assertThat(body.email).isEqualTo(testUser.email)
            assertThat(body.roles).contains("ADMIN")
        }

        @Test
        @DisplayName("AC-006: Status rejects invalid token")
        fun `status_rejectsInvalidToken`() {
            // Given: Invalid token
            val invalidToken = "invalid.jwt.token"

            // When/Then: Should throw 401
            val exception = assertThrows<HttpClientResponseException> {
                client.toBlocking().exchange(
                    HttpRequest.GET<Any>("/api/auth/status").bearerAuth(invalidToken),
                    StatusResponse::class.java
                )
            }

            assertThat(exception.status).isEqualTo(HttpStatus.UNAUTHORIZED)
        }
    }
}

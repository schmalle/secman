package com.secman.integration

import com.secman.domain.User
import com.secman.domain.UserMapping
import com.secman.repository.AssetRepository
import com.secman.repository.UserMappingRepository
import com.secman.repository.UserRepository
import com.secman.repository.VulnerabilityRepository
import com.secman.security.UserView
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.cookie.Cookie
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.UUID

/** A SECCHAMPION in user view must see and do only what their personal grants allow. */
@MicronautTest(environments = ["test"], transactional = false)
class UserViewIntegrationTest {
    @Inject @field:Client("/") lateinit var http: HttpClient
    @Inject lateinit var users: UserRepository
    @Inject lateinit var assets: AssetRepository
    @Inject lateinit var vulnerabilities: VulnerabilityRepository
    @Inject lateinit var mappings: UserMappingRepository

    private fun suffix() = UUID.randomUUID().toString().take(8)

    private fun account() = (100_000_000_000L + (Math.random() * 800_000_000_000L).toLong()).toString()

    private fun login(vararg roles: User.Role): Pair<String, String> {
        val name = "view-" + suffix()
        users.save(TestDataFactory.createUserWithRoles(name, "$name@example.test", *roles))
        return TestAuthHelper.getAuthToken(http, name) to "$name@example.test"
    }

    private fun asset(account: String) =
        assets.save(TestDataFactory.createAsset("view-" + suffix()).apply { cloudAccountId = account })

    private fun <T : Any> MutableHttpRequest<T>.auth(token: String, userView: Boolean): MutableHttpRequest<T> {
        bearerAuth(token)
        if (userView) cookie(Cookie.of(UserView.COOKIE, UserView.COOKIE_VALUE))
        return this
    }

    private fun get(path: String, token: String, userView: Boolean): Map<String, Any> =
        http.toBlocking().retrieve(
            HttpRequest.GET<Any>(path).auth(token, userView), Argument.mapOf(String::class.java, Any::class.java)
        )

    private fun status(request: HttpRequest<*>): HttpStatus = try {
        http.toBlocking().exchange(request, ByteArray::class.java).status
    } catch (e: HttpClientResponseException) {
        e.status
    }

    private fun status(path: String, token: String, userView: Boolean) =
        status(HttpRequest.GET<Any>(path).auth(token, userView))

    /** Runs one export to completion and returns its job id. */
    private fun export(token: String, userView: Boolean): Any {
        val job = http.toBlocking().retrieve(
            HttpRequest.POST("/api/vulnerabilities/export", emptyMap<String, Any>()).auth(token, userView),
            Argument.mapOf(String::class.java, Any::class.java)
        ).getValue("jobId")
        var state: Any? = null
        for (attempt in 1..100) {
            state = get("/api/vulnerabilities/export/$job/status", token, userView)["status"]
            if (state == "COMPLETED" || state == "FAILED") break
            Thread.sleep(100)
        }
        assertThat(state).isEqualTo("COMPLETED")
        return job
    }

    @Test
    fun `user view reduces a security champion to personal grants and back`() {
        val (token, email) = login(User.Role.USER, User.Role.SECCHAMPION)
        val own = account()
        mappings.save(UserMapping(email = email, awsAccountId = own, domain = null))
        val granted = asset(own)
        val foreign = asset(account())

        assertThat(status("/api/assets/${foreign.id}", token, false)).isEqualTo(HttpStatus.OK)
        assertThat(status("/api/assets/${foreign.id}", token, true)).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(status("/api/assets/${granted.id}", token, true)).isEqualTo(HttpStatus.OK)
        assertThat(status("/api/assets/owner-candidates", token, true)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status("/api/assets/owner-candidates", token, false)).isEqualTo(HttpStatus.OK)

        val view = get("/api/auth/status", token, true)
        assertThat(view["roles"] as List<*>).containsExactly("USER")
        assertThat(view["userView"]).isEqualTo(true)
        assertThat(view["canSwitchView"]).isEqualTo(true)
        assertThat(get("/api/auth/status", token, false)["roles"] as List<*>).contains("SECCHAMPION")
    }

    @Test
    fun `an exception requested in user view is not auto-approved`() {
        val (token, email) = login(User.Role.USER, User.Role.SECCHAMPION)
        val own = account()
        mappings.save(UserMapping(email = email, awsAccountId = own, domain = null))
        val finding = vulnerabilities.save(TestDataFactory.createVulnerability(asset(own), "CVE-2025-" + suffix()))

        fun request(userView: Boolean, cve: String) = http.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/vulnerability-exception-requests",
                mapOf(
                    "vulnerabilityId" to finding.id, "subject" to "CVE", "scope" to "ASSET",
                    "subjectValue" to cve, "assetId" to finding.asset.id,
                    "reason" to "Synthetic justification used only by the user view integration test.",
                    "expirationDate" to LocalDateTime.now().plusDays(30).withNano(0).toString()
                )
            ).auth(token, userView),
            Argument.mapOf(String::class.java, Any::class.java)
        )["status"]

        assertThat(request(true, finding.vulnerabilityId!!)).isEqualTo("PENDING")
    }

    @Test
    fun `an export started in user view completes and stays downloadable`() {
        val (token, email) = login(User.Role.USER, User.Role.VULN, User.Role.SECCHAMPION)
        val own = account()
        mappings.save(UserMapping(email = email, awsAccountId = own, domain = null))
        vulnerabilities.save(TestDataFactory.createVulnerability(asset(own), "CVE-2025-" + suffix()))

        val base = "/api/vulnerabilities/export/" + export(token, true)

        assertThat(status("$base/download", token, true)).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `a full-view export cannot be downloaded in user view`() {
        val (token, _) = login(User.Role.USER, User.Role.VULN, User.Role.SECCHAMPION)
        vulnerabilities.save(TestDataFactory.createVulnerability(asset(account()), "CVE-2025-" + suffix()))
        val base = "/api/vulnerabilities/export/" + export(token, false)

        assertThat(status("$base/download", token, true)).isNotEqualTo(HttpStatus.OK)
        assertThat(status("$base/download", token, false)).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `the cookie does not revive a token issued before a demotion`() {
        val (token, email) = login(User.Role.USER, User.Role.ADMIN, User.Role.SECCHAMPION)
        val user = users.findByEmail(email).orElseThrow()
        user.roles.remove(User.Role.ADMIN)
        users.update(user)

        assertThat(status("/api/auth/status", token, true)).isNotEqualTo(HttpStatus.OK)
    }

    @Test
    fun `the cookie changes nothing without the security champion role`() {
        val (token, _) = login(User.Role.USER, User.Role.ADMIN)

        val view = get("/api/auth/status", token, true)

        assertThat(view["roles"] as List<*>).contains("ADMIN")
        assertThat(view["userView"]).isEqualTo(false)
    }
}

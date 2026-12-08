package com.secman.controller

import com.secman.domain.ApplicationRegister
import com.secman.domain.User
import com.secman.repository.ApplicationRegisterRepository
import com.secman.repository.AssetRepository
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
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** What a risk concerns (asset, application or the ISMS) and who owns it (user or email). */
@MicronautTest(environments = ["test"], transactional = false)
class RiskSubjectOwnerIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var assetRepository: AssetRepository

    @Inject
    lateinit var applicationRepository: ApplicationRegisterRepository

    private lateinit var admin: User
    private var suffix = 0L

    @BeforeEach
    fun setUp() {
        suffix = System.nanoTime()
        admin = userRepository.save(TestDataFactory.createAdminUser("rs-admin-$suffix", "rs-admin-$suffix@test.com"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun send(request: MutableHttpRequest<*>): Pair<HttpStatus, Map<String, Any?>> = try {
        val token = TestAuthHelper.getAuthToken(client, admin.username)
        val response = client.toBlocking().exchange(request.bearerAuth(token) as HttpRequest<Any>, Map::class.java)
        response.status to (response.body() as Map<String, Any?>? ?: emptyMap())
    } catch (e: HttpClientResponseException) {
        e.status to emptyMap()
    }

    private fun create(vararg fields: Pair<String, Any?>) =
        send(HttpRequest.POST("/api/risks", mapOf("name" to "Risk $suffix") + fields))

    private fun application() = applicationRepository.save(
        ApplicationRegister(carId = "CAR-$suffix", name = "App $suffix", businessOwner = "o", applicationManager = "m")
    )

    @Test
    fun `a risk can concern the ISMS and have an owner outside SecMan`() {
        val (status, risk) = create("subject" to "ISMS", "ownerEmail" to " partner@example.com ")

        assertThat(status).isEqualTo(HttpStatus.CREATED)
        assertThat(risk["subjectType"]).isEqualTo("ISMS")
        assertThat(risk["subjectName"]).isEqualTo("ISMS")
        assertThat(risk["ownerEmail"]).isEqualTo("partner@example.com")
    }

    @Test
    fun `a risk can concern an application, which then cannot be deleted`() {
        val application = application()
        val (status, risk) = create("applicationId" to application.id, "ownerId" to admin.id)

        assertThat(status).isEqualTo(HttpStatus.CREATED)
        assertThat(risk["subjectType"]).isEqualTo("APPLICATION")
        assertThat(risk["subjectName"]).isEqualTo(application.name)
        assertThat(send(HttpRequest.DELETE<Any>("/api/applications/${application.id}")).first).isEqualTo(HttpStatus.CONFLICT)
    }

    @Test
    fun `changing the subject and owner replaces the previous ones`() {
        val asset = assetRepository.save(TestDataFactory.createAsset(name = "rs-asset-$suffix"))
        val created = create("assetId" to asset.id, "ownerId" to admin.id).second

        val (status, risk) = send(
            HttpRequest.PUT("/api/risks/${created["id"]}", mapOf("subject" to "ISMS", "ownerEmail" to "x@example.com"))
        )

        assertThat(status).isEqualTo(HttpStatus.OK)
        assertThat(risk["subjectType"]).isEqualTo("ISMS")
        assertThat(risk["asset"]).isNull()
        assertThat(risk["owner"]).isNull()
        assertThat(risk["ownerEmail"]).isEqualTo("x@example.com")
    }

    @Test
    fun `a missing subject, an unknown application and a bad owner are refused`() {
        assertThat(create().first).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(create("subject" to "ASSET").first).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(create("applicationId" to 999_999_999).first).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(create("subject" to "ISMS", "ownerEmail" to "not-an-address").first).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(create("subject" to "ISMS", "ownerEmail" to "a@example.com", "ownerId" to admin.id).first)
            .isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `the owner list holds ids and usernames only`() {
        val token = TestAuthHelper.getAuthToken(client, admin.username)

        val owners = client.toBlocking().retrieve(HttpRequest.GET<Any>("/api/risks/owners").bearerAuth(token), String::class.java)

        assertThat(owners).contains("\"username\":\"${admin.username}\"").doesNotContain("@test.com")
    }
}

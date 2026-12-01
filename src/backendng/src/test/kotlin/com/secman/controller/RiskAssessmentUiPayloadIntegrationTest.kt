package com.secman.controller

import com.secman.domain.User
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** Sends the exact JSON bodies RiskAssessmentManagement.tsx sends on create and edit. */
@MicronautTest(environments = ["test"], transactional = false)
class RiskAssessmentUiPayloadIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    private fun exchange(request: HttpRequest<String>): Pair<HttpStatus, String?> = try {
        val response = client.toBlocking().exchange(request, String::class.java)
        response.status to response.body()
    } catch (e: HttpClientResponseException) {
        e.status to e.response.getBody(String::class.java).orElse(null)
    }

    @Test
    fun `admin creates and edits a SAAS assessment with the UI payloads`() {
        val suffix = System.nanoTime()
        val admin = userRepository.save(TestDataFactory.createUserWithRoles(
            "ra-ui-admin-$suffix", "ra-ui-admin-$suffix@test.com", User.Role.USER, User.Role.ADMIN
        ))
        val token = TestAuthHelper.getAuthToken(client, admin.username)
        val endDate = LocalDate.now().plusDays(14)

        val createBody = """
            {"assessorRef":{"id":${admin.id}},"endDate":"$endDate","notes":"","useCaseIds":[],
             "respondentRef":{"email":"respondent-$suffix@example.com"},
             "assessmentBasisType":"SAAS","solutionName":"Example SaaS","requestorId":${admin.id}}
        """.trimIndent()
        val (createStatus, createResponse) = exchange(
            HttpRequest.POST("/api/risk-assessments", createBody)
                .contentType(MediaType.APPLICATION_JSON_TYPE).bearerAuth(token)
        )
        assertThat(createStatus).describedAs(createResponse).isEqualTo(HttpStatus.CREATED)
        val id = Regex("\"id\"\\s*:\\s*(\\d+)").find(createResponse!!)!!.groupValues[1]

        val (updateStatus, updateResponse) = exchange(
            HttpRequest.PUT("/api/risk-assessments/$id", """{"endDate":"$endDate","notes":"changed"}""")
                .contentType(MediaType.APPLICATION_JSON_TYPE).bearerAuth(token)
        )
        assertThat(updateStatus).describedAs(updateResponse).isEqualTo(HttpStatus.OK)
    }
}

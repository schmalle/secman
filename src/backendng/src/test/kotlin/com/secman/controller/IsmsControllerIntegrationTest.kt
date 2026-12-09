package com.secman.controller

import com.secman.config.IsmsControlSeeder
import com.secman.domain.User
import com.secman.repository.IsmsControlRepository
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * ISMS workspace over HTTP: role gate, Annex A seed, document lifecycle with a real upload and
 * segregation of duties, SoA justification rule, CAPA closure by a second person, export.
 */
@MicronautTest(environments = ["test"], transactional = false)
class IsmsControllerIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var controlRepository: IsmsControlRepository

    @Inject
    lateinit var seeder: IsmsControlSeeder

    private lateinit var manager: User
    private lateinit var champion: User
    private lateinit var plainUser: User
    private val suffix = System.nanoTime()

    @BeforeEach
    fun setUp() {
        manager = userRepository.save(
            TestDataFactory.createUserWithRoles("isms-mgr-$suffix-${System.nanoTime()}", "isms-mgr-${System.nanoTime()}@test.com", User.Role.USER, User.Role.ISMS_MANAGER)
        )
        champion = userRepository.save(
            TestDataFactory.createSecChampionUser("isms-sc-$suffix-${System.nanoTime()}", "isms-sc-${System.nanoTime()}@test.com")
        )
        plainUser = userRepository.save(
            TestDataFactory.createRegularUser("isms-usr-$suffix-${System.nanoTime()}", "isms-usr-${System.nanoTime()}@test.com")
        )
    }

    private fun token(user: User) = TestAuthHelper.getAuthToken(client, user.username)

    @Suppress("UNCHECKED_CAST")
    private fun call(request: io.micronaut.http.MutableHttpRequest<*>, user: User): Map<String, Any?> =
        client.toBlocking().retrieve(request.bearerAuth(token(user)) as HttpRequest<Any>, Map::class.java) as Map<String, Any?>

    private fun status(request: io.micronaut.http.MutableHttpRequest<*>, user: User): HttpStatus = try {
        @Suppress("UNCHECKED_CAST")
        client.toBlocking().exchange(request.bearerAuth(token(user)) as HttpRequest<Any>, String::class.java).status
    } catch (e: HttpClientResponseException) {
        e.status
    }

    @Test
    fun `ISMS roles can list owner candidates as bare usernames, without disabled or service accounts`() {
        val gone = userRepository.save(
            TestDataFactory.createRegularUser("isms-off-$suffix", "isms-off-$suffix@test.com").apply { enabled = false }
        )
        val robot = userRepository.save(
            TestDataFactory.createRegularUser("isms-svc-$suffix", "isms-svc-$suffix@test.com").apply { serviceAccount = true }
        )

        val names = client.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/isms/users").bearerAuth(token(manager)),
            io.micronaut.core.type.Argument.listOf(String::class.java)
        )

        assertThat(names).contains(manager.username, champion.username, plainUser.username)
            .doesNotContain(gone.username, robot.username)
        assertThat(status(HttpRequest.GET<Any>("/api/isms/users"), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `only ISMS roles reach the workspace`() {
        assertThat(status(HttpRequest.GET<Any>("/api/isms/dashboard"), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(HttpRequest.GET<Any>("/api/isms/soa"), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(HttpRequest.POST("/api/isms/documents", mapOf("docCode" to "X")), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(HttpRequest.GET<Any>("/api/isms/dashboard"), manager)).isEqualTo(HttpStatus.OK)
        assertThat(status(HttpRequest.GET<Any>("/api/isms/dashboard"), champion)).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `the seeder is idempotent and the SoA holds the Annex A catalogue`() {
        seeder.seed()
        assertThat(seeder.seed()).isZero()
        assertThat(controlRepository.count()).isEqualTo(93)
        val soa = client.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/isms/soa").bearerAuth(token(manager)), Argument.listOf(Map::class.java)
        )
        assertThat(soa).hasSize(93)
    }

    @Test
    fun `excluding a control needs a justification`() {
        seeder.seed()
        val controlId = controlRepository.findAllOrdered().first { it.controlRef == "7.4" }.id
        assertThat(status(HttpRequest.PUT("/api/isms/soa/$controlId", mapOf("applicable" to false)), manager))
            .isEqualTo(HttpStatus.BAD_REQUEST)
        val updated = call(
            HttpRequest.PUT("/api/isms/soa/$controlId", mapOf("applicable" to false, "justification" to "No own premises; cloud only")),
            manager
        )
        assertThat(updated["applicable"]).isEqualTo(false)
        assertThat(status(HttpRequest.PUT("/api/isms/soa/$controlId", mapOf("requirementIds" to listOf(999_999_999))), manager))
            .isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `a document is uploaded, submitted and approved by a second person`() {
        val code = "POL-${suffix % 100000}"
        val created = call(
            HttpRequest.POST("/api/isms/documents", mapOf("docCode" to code, "title" to "Information security policy", "docType" to "POLICY")),
            manager
        )
        val documentId = (created["id"] as Number).toLong()

        val pdf = MultipartBody.builder()
            .addPart("file", "policy.pdf", MediaType.of("application/pdf"), "%PDF-1.7 test".toByteArray())
            .addPart("versionLabel", "1.0")
            .build()
        val upload = HttpRequest.POST("/api/isms/documents/$documentId/versions", pdf).contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        assertThat(status(upload, manager)).isEqualTo(HttpStatus.CREATED)

        val disguised = MultipartBody.builder()
            .addPart("file", "policy.pdf", MediaType.of("application/pdf"), "<html><script>".toByteArray())
            .addPart("versionLabel", "1.1")
            .build()
        val badUpload = HttpRequest.POST("/api/isms/documents/$documentId/versions", disguised).contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        assertThat(status(badUpload, manager)).isEqualTo(HttpStatus.BAD_REQUEST)

        call(HttpRequest.POST("/api/isms/documents/$documentId/transition", mapOf("action" to "SUBMIT")), manager)
        assertThat(status(HttpRequest.POST("/api/isms/documents/$documentId/transition", mapOf("action" to "APPROVE")), manager))
            .isEqualTo(HttpStatus.BAD_REQUEST)
        val approved = call(HttpRequest.POST("/api/isms/documents/$documentId/transition", mapOf("action" to "APPROVE")), champion)
        assertThat(approved["status"]).isEqualTo("APPROVED")
        assertThat(approved["currentVersion"]).isEqualTo("1.0")

        val versions = client.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/isms/documents/$documentId/versions").bearerAuth(token(manager)), Argument.listOf(Map::class.java)
        )
        val versionId = (versions.single()["id"] as Number).toLong()
        val download = client.toBlocking().exchange(
            HttpRequest.GET<Any>("/api/isms/documents/$documentId/versions/$versionId/download").bearerAuth(token(champion)),
            ByteArray::class.java
        )
        assertThat(download.header("Content-Disposition")).isEqualTo("attachment; filename=\"policy.pdf\"")
        assertThat(String(download.body()!!)).startsWith("%PDF-")
    }

    @Test
    fun `a corrective action is closed only by someone other than the implementer`() {
        val created = call(
            HttpRequest.POST(
                "/api/isms/corrective-actions",
                mapOf("kind" to "NONCONFORMITY", "severity" to "MINOR", "title" to "Access review missed", "rootCause" to "No reminder")
            ),
            manager
        )
        val actionId = (created["id"] as Number).toLong()
        call(HttpRequest.PUT("/api/isms/corrective-actions/$actionId", created + mapOf("correctiveAction" to "Quarterly reminder")), manager)
        for (to in listOf("ANALYSIS", "IMPLEMENTATION", "VERIFICATION")) {
            call(HttpRequest.POST("/api/isms/corrective-actions/$actionId/transition", mapOf("to" to to)), manager)
        }
        fun close() = HttpRequest.POST("/api/isms/corrective-actions/$actionId/transition", mapOf("to" to "CLOSED", "note" to "Q3 review done"))
        assertThat(status(close(), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(call(close(), champion)["status"]).isEqualTo("CLOSED")
    }

    @Test
    fun `the SoA export is an xlsx attachment`() {
        seeder.seed()
        val response = client.toBlocking().exchange(
            HttpRequest.GET<Any>("/api/isms/soa/export").bearerAuth(token(manager)), ByteArray::class.java
        )
        assertThat(response.status).isEqualTo(HttpStatus.OK)
        assertThat(response.header("Content-Disposition")).contains("statement_of_applicability_")
        assertThat(response.body()!!.take(2)).containsExactly(0x50.toByte(), 0x4B.toByte())
        assertThatThrownBy {
            client.toBlocking().exchange(HttpRequest.GET<Any>("/api/isms/soa/export").bearerAuth(token(plainUser)), ByteArray::class.java)
        }.isInstanceOf(HttpClientResponseException::class.java)
    }
}

package com.secman.controller

import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentAiReview
import com.secman.domain.IsmsDocumentVersion
import com.secman.domain.IsmsAiVerdict
import com.secman.domain.User
import com.secman.repository.IsmsDocumentAiReviewRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsDocumentVersionRepository
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * ISMS AI endpoints over HTTP. AI is disabled by default in the test profile, so these cover the
 * role gate, status, catalogue, refusals while disabled, the local analysis and gap-to-CAPA.
 * No test reaches OpenRouter.
 */
@MicronautTest(environments = ["test"], transactional = false)
class IsmsAiControllerIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var documentRepository: IsmsDocumentRepository

    @Inject
    lateinit var versionRepository: IsmsDocumentVersionRepository

    @Inject
    lateinit var reviewRepository: IsmsDocumentAiReviewRepository

    private lateinit var manager: User
    private lateinit var plainUser: User
    private val suffix = System.nanoTime()

    @BeforeEach
    fun setUp() {
        manager = userRepository.save(
            TestDataFactory.createUserWithRoles("isms-ai-mgr-$suffix-${System.nanoTime()}", "isms-ai-mgr-${System.nanoTime()}@test.com", User.Role.USER, User.Role.ISMS_MANAGER)
        )
        plainUser = userRepository.save(
            TestDataFactory.createRegularUser("isms-ai-usr-$suffix-${System.nanoTime()}", "isms-ai-usr-${System.nanoTime()}@test.com")
        )
    }

    // A fresh request per call: a reused MutableHttpRequest keeps the previous Authorization header.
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

    private fun newDocumentWithVersion(): Pair<IsmsDocument, IsmsDocumentVersion> {
        val document = documentRepository.save(IsmsDocument(docCode = "AIT-${System.nanoTime() % 1_000_000_000}", title = "AI test policy"))
        val version = versionRepository.save(
            IsmsDocumentVersion(
                documentId = document.id!!, versionLabel = "1.0", filename = "p.txt", contentType = "text/plain",
                sizeBytes = 4, sha256 = "0".repeat(64), uploadedBy = "test"
            )
        )
        return document to version
    }

    private fun newReview(document: IsmsDocument, version: IsmsDocumentVersion, score: Int = 30): IsmsDocumentAiReview =
        reviewRepository.save(
            IsmsDocumentAiReview(
                documentId = document.id!!, versionId = version.id!!, versionLabel = "1.0", model = "test/model",
                score = score, verdict = IsmsAiVerdict.INADEQUATE, summary = "Weak",
                strengthsJson = """["Clear purpose"]""",
                gapsJson = """[{"severity":"HIGH","clause":"5.2","finding":"No review cycle","recommendation":"Add a yearly review","correctiveActionId":null},""" +
                    """{"severity":"LOW","clause":null,"finding":"Typos","recommendation":"Proofread","correctiveActionId":null}]""",
                controlRefsJson = """["5.1"]""", requestedBy = "test"
            )
        )

    @Test
    fun `only ISMS roles reach the AI endpoints`() {
        listOf("/api/isms/ai/status", "/api/isms/ai/catalogue", "/api/isms/ai/jobs", "/api/isms/ai/analysis", "/api/isms/ai/jobs/1").forEach {
            assertThat(status(HttpRequest.GET<Any>(it), plainUser)).`as`(it).isEqualTo(HttpStatus.FORBIDDEN)
        }
        assertThat(status(HttpRequest.POST("/api/isms/ai/generations", mapOf("catalogueCode" to "scope")), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(HttpRequest.POST("/api/isms/ai/generations/all", mapOf<String, Any>()), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(HttpRequest.POST("/api/isms/documents/1/versions/1/ai-review", mapOf<String, Any>()), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(HttpRequest.POST("/api/isms/ai/reviews/1/gaps/0/corrective-action", mapOf<String, Any>()), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(HttpRequest.GET<Any>("/api/isms/ai/status"), manager)).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `status shows AI off by default`() {
        val status = call(HttpRequest.GET<Any>("/api/isms/ai/status"), manager)
        assertThat(status["enabled"]).isEqualTo(false)
        assertThat(status["allowConfidential"]).isEqualTo(false)
        assertThat(status["model"] as String).isNotBlank()
        assertThat(status).containsKey("configured")
    }

    @Test
    fun `the catalogue lists the standard set and joins existing documents`() {
        val before = client.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/isms/ai/catalogue").bearerAuth(token(manager)), Argument.listOf(Map::class.java)
        )
        assertThat(before.size).isGreaterThanOrEqualTo(28)
        assertThat(before.map { it["code"] }).contains("infosec-policy", "scope")
        val target = before.first { it["code"] == "malware-protection" }
        assertThat(target["mandatory"]).isEqualTo(false)

        if (target["documentId"] == null) {
            documentRepository.save(IsmsDocument(docCode = target["docCode"] as String, title = "Malware"))
        }
        val after = client.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/isms/ai/catalogue").bearerAuth(token(manager)), Argument.listOf(Map::class.java)
        ).first { it["code"] == "malware-protection" }
        assertThat(after["documentId"]).isNotNull()
        assertThat(after["documentStatus"]).isEqualTo("DRAFT")
    }

    @Test
    fun `generation and review are refused with 400 while AI is disabled`() {
        assertThat(status(HttpRequest.POST("/api/isms/ai/generations", mapOf("catalogueCode" to "scope")), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status(HttpRequest.POST("/api/isms/ai/generations/all", mapOf<String, Any>()), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        val (document, version) = newDocumentWithVersion()
        assertThat(status(HttpRequest.POST("/api/isms/documents/${document.id}/versions/${version.id}/ai-review", mapOf("focus" to "x")), manager))
            .isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `jobs list is empty-safe and an unknown job is 404`() {
        assertThat(call(HttpRequest.GET<Any>("/api/isms/ai/jobs?page=0&size=5"), manager)).containsKeys("total", "size")
        assertThat(status(HttpRequest.GET<Any>("/api/isms/ai/jobs/999999999"), manager)).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `the analysis is computed locally from stored rows`() {
        val (document, version) = newDocumentWithVersion()
        val review = newReview(document, version, score = 5)

        val analysis = call(HttpRequest.GET<Any>("/api/isms/ai/analysis"), manager)

        @Suppress("UNCHECKED_CAST")
        val coverage = analysis["catalogueCoverage"] as Map<String, Any?>
        assertThat((coverage["catalogueTotal"] as Number).toInt()).isGreaterThanOrEqualTo(28)
        assertThat((coverage["mandatoryTotal"] as Number).toInt()).isGreaterThanOrEqualTo(12)
        assertThat(coverage["missingMandatory"] as List<*>).isNotNull()

        @Suppress("UNCHECKED_CAST")
        val reviewCoverage = analysis["reviewCoverage"] as Map<String, Any?>
        assertThat((reviewCoverage["documentsReviewed"] as Number).toInt()).isGreaterThanOrEqualTo(1)

        @Suppress("UNCHECKED_CAST")
        val lowest = analysis["lowestScored"] as List<Map<String, Any?>>
        assertThat(lowest.size).isLessThanOrEqualTo(10)
        assertThat(lowest.first()["score"] as Number).isNotNull()
        @Suppress("UNCHECKED_CAST")
        val scores = analysis["scores"] as Map<String, Any?>
        assertThat((scores["verdictCounts"] as Map<*, *>).keys).contains("ADEQUATE", "NEEDS_IMPROVEMENT", "INADEQUATE")
        @Suppress("UNCHECKED_CAST")
        val gaps = analysis["gaps"] as Map<String, Any?>
        assertThat((gaps["gapsBySeverity"] as Map<*, *>).keys).contains("HIGH", "MEDIUM", "LOW")
        assertThat(review.id).isNotNull()
    }

    @Test
    fun `a gap becomes an improvement corrective action exactly once`() {
        val (document, version) = newDocumentWithVersion()
        val review = newReview(document, version)

        val reviews = client.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/isms/documents/${document.id}/ai-reviews").bearerAuth(token(manager)), Map::class.java
        )
        assertThat(reviews["total"]).isEqualTo(1)

        val capa = call(HttpRequest.POST("/api/isms/ai/reviews/${review.id}/gaps/0/corrective-action", mapOf<String, Any>()), manager)
        assertThat(capa["kind"]).isEqualTo("IMPROVEMENT")
        assertThat(capa["source"]).isEqualTo("MONITORING")
        assertThat(capa["status"]).isEqualTo("OPEN")
        assertThat(capa["title"] as String).contains("No review cycle")
        assertThat(capa["description"] as String).contains("Add a yearly review")

        assertThat(status(HttpRequest.POST("/api/isms/ai/reviews/${review.id}/gaps/0/corrective-action", mapOf<String, Any>()), manager))
            .isEqualTo(HttpStatus.BAD_REQUEST)
        // The second gap is independent.
        assertThat(status(HttpRequest.POST("/api/isms/ai/reviews/${review.id}/gaps/1/corrective-action", mapOf<String, Any>()), manager))
            .isEqualTo(HttpStatus.OK)
        assertThat(status(HttpRequest.POST("/api/isms/ai/reviews/${review.id}/gaps/9/corrective-action", mapOf<String, Any>()), manager))
            .isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(status(HttpRequest.POST("/api/isms/ai/reviews/999999999/gaps/0/corrective-action", mapOf<String, Any>()), manager))
            .isEqualTo(HttpStatus.NOT_FOUND)

        val stored = call(
            HttpRequest.GET<Any>("/api/isms/documents/${document.id}/ai-reviews"), manager
        )
        @Suppress("UNCHECKED_CAST")
        val gaps = ((stored["items"] as List<Map<String, Any?>>).single()["gaps"] as List<Map<String, Any?>>)
        assertThat(gaps.map { it["correctiveActionId"] }).doesNotContainNull()
    }
}

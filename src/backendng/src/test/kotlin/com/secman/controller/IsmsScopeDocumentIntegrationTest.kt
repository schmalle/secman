package com.secman.controller

import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.User
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsDocumentVersionRepository
import com.secman.repository.UserRepository
import com.secman.service.IsmsDocumentService
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.apache.poi.xwpf.extractor.XWPFWordExtractor
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Approving the clause 4.3 scope files it as the controlled document ISMS-REC-01. */
@MicronautTest(environments = ["test"], transactional = false)
class IsmsScopeDocumentIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var documents: IsmsDocumentRepository

    @Inject
    lateinit var versions: IsmsDocumentVersionRepository

    @Inject
    lateinit var documentService: IsmsDocumentService

    private lateinit var author: User
    private lateinit var approver: User

    @BeforeEach
    fun setUp() {
        documents.findByDocCode(DOC_CODE).ifPresent { documents.delete(it) }
        author = manager("author")
        approver = manager("approver")
    }

    private fun manager(name: String) = userRepository.save(
        TestDataFactory.createUserWithRoles(
            "scope-$name-${System.nanoTime()}", "scope-$name-${System.nanoTime()}@test.com",
            User.Role.USER, User.Role.ISMS_MANAGER
        )
    )

    @Suppress("UNCHECKED_CAST")
    private fun status(request: io.micronaut.http.MutableHttpRequest<*>, user: User): HttpStatus = try {
        val authorized = request.bearerAuth(TestAuthHelper.getAuthToken(client, user.username)) as HttpRequest<Any>
        client.toBlocking().exchange(authorized, String::class.java).status
    } catch (e: HttpClientResponseException) {
        e.status
    }

    private var rowsCreated = false

    private fun call(request: io.micronaut.http.MutableHttpRequest<*>, user: User) =
        assertThat(status(request, user)).isIn(HttpStatus.OK, HttpStatus.CREATED)

    /** Fills every register the completeness check needs, with synthetic data only. */
    private fun fillRegisters(user: User) {
        val meta = mapOf(
            "organisationName" to "Example Corp", "ismsUnitName" to "Example Unit", "authors" to "Alex Example",
            "ownerUnit" to "Information Security", "approvingBody" to "Security Committee", "reviewCycle" to "annually"
        )
        call(HttpRequest.PUT("/api/isms/scope/meta", meta), user)
        listOf("PURPOSE", "PHYSICAL_SECURITY").forEach {
            call(HttpRequest.PUT("/api/isms/scope/sections/$it", mapOf("body" to "Example text for $it")), user)
        }
        if (rowsCreated) return
        rowsCreated = true
        call(HttpRequest.POST("/api/isms/context-issues", mapOf("kind" to "INTERNAL", "title" to "Example issue")), user)
        call(HttpRequest.POST("/api/isms/scope/processes", mapOf("area" to "Operations", "name" to "Billing", "owner" to "Sam Sample", "inScope" to true)), user)
        call(HttpRequest.POST("/api/isms/scope/system-categories", mapOf("name" to "Example platform")), user)
        call(HttpRequest.POST("/api/isms/scope/compliance", mapOf("name" to "Example regulation", "kind" to "LEGAL", "applicability" to "IN_SCOPE")), user)
        call(HttpRequest.POST("/api/isms/scope/review-triggers", mapOf("text" to "Major organisational change")), user)
    }

    private fun save(statement: String, user: User) {
        fillRegisters(user)
        val body = mapOf("scopeStatement" to statement, "boundaries" to "Cologne office", "version" to "1.0")
        assertThat(status(HttpRequest.PUT("/api/isms/scope", body), user)).isEqualTo(HttpStatus.OK)
    }

    private fun approve(user: User) = status(HttpRequest.POST("/api/isms/scope/approve", emptyMap<String, Any>()), user)

    private fun scopeDocument(): IsmsDocument = documents.findByDocCode(DOC_CODE).orElseThrow()

    private fun currentText(): String {
        val document = scopeDocument()
        val version = versions.findByDocumentIdOrderByUploadedAtDesc(document.id!!)
            .single { it.versionLabel == document.currentVersion }
        val bytes = documentService.download(document.id!!, version.id!!, "test").content
        return XWPFWordExtractor(XWPFDocument(bytes.inputStream())).use { it.text }
    }

    @Test
    fun `approval by a second person files an approved document holding the scope text`() {
        save("# Payment services\nHosting of **customer** data", author)

        assertThat(approve(approver)).isEqualTo(HttpStatus.OK)

        val document = scopeDocument()
        assertThat(document.status).isEqualTo(IsmsDocumentStatus.APPROVED)
        assertThat(document.submittedBy).isEqualTo(author.username)
        assertThat(document.approvedBy).isEqualTo(approver.username)
        assertThat(document.nextReviewOn).isNotNull()
        assertThat(currentText())
            .contains("# Payment services", "Hosting of **customer** data", "Cologne office")
            .doesNotContain("Generated by AI")
    }

    @Test
    fun `approving your own scope edit leaves the document waiting for another approver`() {
        save("Payment services", author)

        assertThat(approve(author)).isEqualTo(HttpStatus.OK)

        val document = scopeDocument()
        assertThat(document.status).isEqualTo(IsmsDocumentStatus.IN_REVIEW)
        assertThat(document.submittedBy).isEqualTo(author.username)
        assertThat(document.approvedBy).isNull()
    }

    @Test
    fun `a later approval adds a version to the same document`() {
        save("Payment services", author)
        approve(approver)
        save("Payment and billing services", author)

        assertThat(approve(approver)).isEqualTo(HttpStatus.OK)

        assertThat(versions.countByDocumentId(scopeDocument().id!!)).isEqualTo(2)
        assertThat(scopeDocument().status).isEqualTo(IsmsDocumentStatus.APPROVED)
        assertThat(currentText()).contains("Payment and billing services")
    }

    @Test
    fun `a retired scope document blocks approval and the scope stays a draft`() {
        save("Payment services", author)
        approve(approver)
        documents.update(scopeDocument().apply { status = IsmsDocumentStatus.RETIRED })
        save("Payment services, revised", author)

        assertThat(approve(approver)).isEqualTo(HttpStatus.BAD_REQUEST)

        assertThat(scopeDocument().status).isEqualTo(IsmsDocumentStatus.RETIRED)
        assertThat(versions.countByDocumentId(scopeDocument().id!!)).isEqualTo(1)
    }

    private companion object {
        const val DOC_CODE = "ISMS-REC-01"
    }
}

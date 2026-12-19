package com.secman.controller

import com.secman.domain.GithubContactConfidence
import com.secman.domain.GithubContactSource
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepository
import com.secman.domain.User
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepositoryRepository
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
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant

/**
 * RBAC and lifecycle of the owner-resolution endpoints: contact review (ADMIN/VULN/SECCHAMPION), identity
 * links (ADMIN) and the discovery job (ADMIN/VULN). Needs the disposable database.
 */
@MicronautTest(environments = ["test"], transactional = false)
class GithubOwnerDiscoveryControllerIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var repositories: GithubRepositoryRepository

    @Inject
    lateinit var contacts: GithubRepoContactRepository

    private lateinit var admin: User
    private lateinit var vuln: User
    private lateinit var champ: User
    private lateinit var regular: User

    @BeforeEach
    fun setUp() {
        val n = System.nanoTime()
        admin = userRepository.save(TestDataFactory.createAdminUser("od-admin-$n", "od-admin-$n@test.com"))
        vuln = userRepository.save(TestDataFactory.createVulnUser("od-vuln-$n", "od-vuln-$n@test.com"))
        champ = userRepository.save(TestDataFactory.createSecChampionUser("od-champ-$n", "od-champ-$n@test.com"))
        regular = userRepository.save(TestDataFactory.createRegularUser("od-user-$n", "od-user-$n@test.com"))
    }

    private fun token(user: User) = TestAuthHelper.getAuthToken(client, user.username)

    private fun seed(): Pair<GithubRepository, GithubRepoContact> {
        val n = System.nanoTime()
        val discovered = Instant.now()
        val repo = repositories.save(
            GithubRepository(githubRepoId = n, name = "od-$n", owner = "od-org", fullName = "od-org/od-$n", ownerDiscoveredAt = discovered)
        )
        val contact = contacts.save(
            GithubRepoContact(
                githubRepositoryId = repo.id!!, email = "dev-$n@corp.example", source = GithubContactSource.CODEOWNERS,
                confidence = GithubContactConfidence.HIGH, evidenceKey = "codeowners.catch_all", evidence = "CODEOWNERS catch-all rule",
                firstSeenAt = discovered, lastSeenAt = discovered
            )
        )
        return repo to contact
    }

    private fun status(block: () -> Any?): HttpStatus = try {
        block()
        HttpStatus.OK
    } catch (e: HttpClientResponseException) {
        e.status
    }

    @Test
    fun `contact review is open to ADMIN, VULN and SECCHAMPION and closed to users`() {
        val (repo, contact) = seed()
        val list = "/api/github/repositories/${repo.id}/contacts"
        listOf(admin, vuln, champ).forEach {
            val result = client.toBlocking().exchange(HttpRequest.GET<Any>(list).bearerAuth(token(it)), List::class.java)
            assertThat(result.status).describedAs(it.username).isEqualTo(HttpStatus.OK)
            assertThat(result.body()).hasSize(1)
        }
        assertThat(status { client.toBlocking().exchange(HttpRequest.GET<Any>(list).bearerAuth(token(regular)), String::class.java) }).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status {
            client.toBlocking().exchange(HttpRequest.POST("$list/${contact.id}/confirm", "").bearerAuth(token(regular)), String::class.java)
        }).isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `confirm makes the contact a recipient and reject removes it, both audited and persisted`() {
        val (repo, contact) = seed()
        val base = "/api/github/repositories/${repo.id}/contacts/${contact.id}"

        val confirmed = client.toBlocking().exchange(HttpRequest.POST("$base/confirm", "").bearerAuth(token(champ)), Map::class.java)
        assertThat(confirmed.body()!!["status"]).isEqualTo("CONFIRMED")
        assertThat(confirmed.body()!!["decidedBy"]).isEqualTo(champ.username)
        assertThat(repositories.findById(repo.id!!).get().recipients).isEqualTo(contact.email)

        client.toBlocking().exchange(HttpRequest.POST("$base/reject", "").bearerAuth(token(vuln)), Map::class.java)
        val after = repositories.findById(repo.id!!).get()
        assertThat(after.unowned).isTrue()
        assertThat(contacts.findById(contact.id!!).get().status.name).isEqualTo("REJECTED")
    }

    @Test
    fun `a contact id of another repository is a 404`() {
        val (repo, _) = seed()
        val (_, foreign) = seed()
        assertThat(status {
            client.toBlocking().exchange(HttpRequest.POST("/api/github/repositories/${repo.id}/contacts/${foreign.id}/confirm", "").bearerAuth(token(admin)), String::class.java)
        }).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `identity links are ADMIN only and validate their input`() {
        val login = "jdoe${System.nanoTime()}"
        val body = mapOf("instance" to "github.com", "login" to login, "email" to "$login@corp.example")
        listOf(vuln, champ, regular).forEach {
            assertThat(status { client.toBlocking().exchange(HttpRequest.POST("/api/github/identity-links", body).bearerAuth(token(it)), String::class.java) })
                .describedAs(it.username).isEqualTo(HttpStatus.FORBIDDEN)
            assertThat(status { client.toBlocking().exchange(HttpRequest.GET<Any>("/api/github/identity-links").bearerAuth(token(it)), String::class.java) })
                .describedAs(it.username).isEqualTo(HttpStatus.FORBIDDEN)
        }
        val created = client.toBlocking().exchange(HttpRequest.POST("/api/github/identity-links", body).bearerAuth(token(admin)), Map::class.java)
        assertThat(created.status).isEqualTo(HttpStatus.CREATED)
        val linkId = (created.body()!!["linkId"] as Number).toLong()
        assertThat(status {
            client.toBlocking().exchange(HttpRequest.POST("/api/github/identity-links", body + ("email" to "not-an-address")).bearerAuth(token(admin)), String::class.java)
        }).isEqualTo(HttpStatus.BAD_REQUEST)

        val listed = client.toBlocking().exchange(HttpRequest.GET<Any>("/api/github/identity-links?search=$login").bearerAuth(token(admin)), Map::class.java)
        assertThat((listed.body()!!["content"] as List<*>)).hasSize(1)
        val deleted = client.toBlocking().exchange(HttpRequest.DELETE<Any>("/api/github/identity-links/$linkId").bearerAuth(token(admin)), String::class.java)
        assertThat(deleted.status).isEqualTo(HttpStatus.NO_CONTENT)
        assertThat(status { client.toBlocking().exchange(HttpRequest.DELETE<Any>("/api/github/identity-links/$linkId").bearerAuth(token(admin)), String::class.java) })
            .isEqualTo(HttpStatus.NOT_FOUND)
    }

    private fun upload(name: String, type: MediaType, content: String, user: User) = client.toBlocking().exchange(
        HttpRequest.POST(
            "/api/github/identity-links/upload-csv",
            MultipartBody.builder().addPart("csvFile", name, type, content.toByteArray()).build()
        ).contentType(MediaType.MULTIPART_FORM_DATA_TYPE).bearerAuth(token(user)),
        Map::class.java
    )

    @Test
    fun `the CSV upload checks role, extension, content type, emptiness and columns before importing`() {
        val login = "csv${System.nanoTime()}"
        val csv = "instance,login,email\ngithub.com,$login,$login@corp.example\ngithub.com,bad login,x@corp.example\n"

        assertThat(status { upload("l.csv", MediaType.TEXT_CSV_TYPE, csv, vuln) }).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status { upload("l.xlsx", MediaType.TEXT_CSV_TYPE, csv, admin) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { upload("l.csv", MediaType.APPLICATION_JSON_TYPE, csv, admin) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { upload("l.csv", MediaType.TEXT_CSV_TYPE, "login,email\na,b@corp.example\n", admin) }).isEqualTo(HttpStatus.BAD_REQUEST)

        val uploaded = upload("l.csv", MediaType.TEXT_CSV_TYPE, csv, admin)
        assertThat(uploaded.status).isEqualTo(HttpStatus.OK)
        assertThat((uploaded.body()!!["created"] as Number).toInt()).isEqualTo(1)
        assertThat((uploaded.body()!!["skipped"] as Number).toInt()).isEqualTo(1)
    }

    @Test
    fun `the discovery job is closed to SECCHAMPION and users and validates the ids`() {
        val body = mapOf("dryRun" to true)
        listOf(champ, regular).forEach {
            assertThat(status { client.toBlocking().exchange(HttpRequest.POST("/api/github/owner-discovery/jobs", body).bearerAuth(token(it)), String::class.java) })
                .describedAs(it.username).isEqualTo(HttpStatus.FORBIDDEN)
        }
        assertThat(status {
            client.toBlocking().exchange(HttpRequest.POST("/api/github/owner-discovery/jobs", mapOf("repositoryIds" to emptyList<Long>())).bearerAuth(token(vuln)), String::class.java)
        }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThrows<HttpClientResponseException> {
            client.toBlocking().exchange(HttpRequest.POST("/api/github/owner-discovery/jobs", mapOf("repositoryIds" to listOf(-1))).bearerAuth(token(admin)), String::class.java)
        }
    }
}

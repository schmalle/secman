package com.secman.controller

import com.secman.domain.ApplicationRegister
import com.secman.domain.User
import com.secman.repository.ApplicationRegisterRepository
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
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** Records of processing over HTTP: role gate, activation rules, deletion rules, history, links and export. */
@MicronautTest(environments = ["test"], transactional = false)
class ProcessingActivityControllerIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var users: UserRepository

    @Inject
    lateinit var applications: ApplicationRegisterRepository

    private val base = "/api/processing-activities"
    private lateinit var tag: String
    private lateinit var manager: String
    private lateinit var admin: String

    @BeforeEach
    fun setUp() {
        tag = System.nanoTime().toString()
        manager = tokenFor(User.Role.DPMANAGER)
        admin = tokenFor(User.Role.ADMIN)
    }

    private fun tokenFor(role: User.Role): String {
        val name = "ropa-${role.name.lowercase()}-$tag"
        users.save(TestDataFactory.createUserWithRoles(name, "$name@example.test", User.Role.USER, role))
        return TestAuthHelper.getAuthToken(client, name)
    }

    @Suppress("UNCHECKED_CAST")
    private fun call(request: MutableHttpRequest<*>, token: String = manager): Map<String, Any?> =
        client.toBlocking().retrieve(request.bearerAuth(token) as HttpRequest<Any>, Map::class.java) as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun attempt(request: MutableHttpRequest<*>, token: String? = manager): Pair<HttpStatus, String> = try {
        val sent = (if (token == null) request else request.bearerAuth(token)) as HttpRequest<Any>
        client.toBlocking().exchange(sent, String::class.java).let { it.status to it.body().orEmpty() }
    } catch (e: HttpClientResponseException) {
        e.status to e.response.getBody(String::class.java).orElse("")
    }

    @Suppress("UNCHECKED_CAST")
    private fun items(page: Map<String, Any?>) = page["items"] as List<Map<String, Any?>>

    private fun complete(name: String = "Payroll $tag") = mapOf(
        "name" to name, "purpose" to "Pay salaries", "dataSubjects" to "Employees",
        "dataCategories" to "Bank details", "recipients" to "Tax office", "status" to "ACTIVE"
    )

    private fun create(body: Map<String, Any?>): Int = call(HttpRequest.POST(base, body))["id"] as Int

    private fun saveApplication(): ApplicationRegister = applications.save(
        ApplicationRegister(carId = "R$tag", name = "HR suite $tag", businessOwner = "Owner", applicationManager = "Manager")
    )

    private fun endpoints(id: Int): List<MutableHttpRequest<*>> = listOf(
        HttpRequest.GET<Any>(base), HttpRequest.POST(base, complete()), HttpRequest.PUT("$base/$id", complete()),
        HttpRequest.DELETE<Any>("$base/$id"), HttpRequest.GET<Any>("$base/$id/history"), HttpRequest.GET<Any>("$base/settings"),
        HttpRequest.PUT("$base/settings", mapOf("controller" to "x")), HttpRequest.GET<Any>("$base/export")
    )

    @Test
    fun `every other role is refused on every endpoint`() {
        val id = create(mapOf("name" to "Gate $tag"))
        val others = User.Role.entries - setOf(User.Role.ADMIN, User.Role.DPMANAGER)
        others.forEach { role ->
            val token = tokenFor(role)
            endpoints(id).forEach { assertThat(attempt(it, token).first).describedAs("$role ${it.method} ${it.path}").isEqualTo(HttpStatus.FORBIDDEN) }
        }
        endpoints(id).forEach { assertThat(attempt(it, null).first).describedAs("anonymous ${it.path}").isEqualTo(HttpStatus.UNAUTHORIZED) }
        assertThat(attempt(HttpRequest.GET<Any>(base), admin).first).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `activation needs the mandatory details`() {
        val (status, body) = attempt(HttpRequest.POST(base, mapOf("name" to "Thin $tag", "status" to "ACTIVE", "thirdCountryTransfer" to true)))
        assertThat(status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(body).contains("purpose, data subjects, data categories, recipients, third countries, safeguards")

        val id = create(mapOf("name" to "Thin $tag"))
        assertThat(attempt(HttpRequest.PUT("$base/$id", mapOf("name" to "Thin $tag", "status" to "ACTIVE"))).first).isEqualTo(HttpStatus.BAD_REQUEST)
        // The refused update must not leak through dirty checking.
        val stored = items(call(HttpRequest.GET<Any>("$base?search=thin%20$tag"))).single()
        assertThat(stored["status"]).isEqualTo("DRAFT")
    }

    @Test
    fun `only drafts can be deleted and an active entry never returns to draft`() {
        val draft = create(mapOf("name" to "Draft $tag"))
        assertThat(attempt(HttpRequest.DELETE<Any>("$base/$draft")).first).isEqualTo(HttpStatus.NO_CONTENT)
        assertThat(attempt(HttpRequest.GET<Any>("$base/$draft/history")).first).isEqualTo(HttpStatus.NOT_FOUND)

        val active = create(complete())
        assertThat(attempt(HttpRequest.DELETE<Any>("$base/$active")).first).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(attempt(HttpRequest.PUT("$base/$active", complete() + ("status" to "DRAFT"))).first).isEqualTo(HttpStatus.BAD_REQUEST)
        // An omitted status means DRAFT, so it must not be a way around the rule either.
        assertThat(attempt(HttpRequest.PUT("$base/$active", complete() - "status")).first).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(call(HttpRequest.PUT("$base/$active", complete() + ("status" to "RETIRED")))["status"]).isEqualTo("RETIRED")
        assertThat(attempt(HttpRequest.DELETE<Any>("$base/$active")).first).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `history records each changed field with its author, and nothing for an unchanged save`() {
        val id = create(complete())
        val before = call(HttpRequest.GET<Any>("$base/$id/history"))["total"]
        call(HttpRequest.PUT("$base/$id", complete()))
        assertThat(call(HttpRequest.GET<Any>("$base/$id/history"))["total"]).isEqualTo(before)

        call(HttpRequest.PUT("$base/$id", complete() + ("purpose" to "Pay wages")), admin)
        val newest = items(call(HttpRequest.GET<Any>("$base/$id/history"))).first()
        assertThat(newest).containsEntry("field", "Purpose").containsEntry("oldValue", "Pay salaries").containsEntry("newValue", "Pay wages")
        assertThat(newest["changedBy"]).isEqualTo("ropa-admin-$tag")
    }

    @Test
    fun `a linked application is named in the entry and cannot be deleted until unlinked`() {
        val application = saveApplication()
        val linked = complete() + ("applicationIds" to listOf(application.id))
        val id = create(linked)
        val stored = items(call(HttpRequest.GET<Any>("$base?search=$tag"))).single()
        assertThat(stored["applications"].toString()).contains("HR suite $tag")

        val url = "/api/applications/${application.id}"
        assertThat(attempt(HttpRequest.DELETE<Any>(url), admin).first).isEqualTo(HttpStatus.CONFLICT)
        call(HttpRequest.PUT("$base/$id", complete()))
        assertThat(items(call(HttpRequest.GET<Any>("$base/$id/history"))).first()).containsEntry("field", "Applications").containsEntry("newValue", null)
        assertThat(attempt(HttpRequest.DELETE<Any>(url), admin).first).isEqualTo(HttpStatus.NO_CONTENT)
        assertThat(attempt(HttpRequest.PUT("$base/$id", linked)).first).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `list filters by status and marks only active entries as overdue`() {
        val past = LocalDate.now().minusDays(1).toString()
        create(complete("A $tag") + ("nextReviewOn" to past))
        create(mapOf("name" to "B $tag", "nextReviewOn" to past))
        assertThat(items(call(HttpRequest.GET<Any>("$base?search=$tag"))).map { it["reviewOverdue"] }).containsExactly(true, false)
        assertThat(items(call(HttpRequest.GET<Any>("$base?search=$tag&status=DRAFT"))).map { it["name"] }).containsExactly("B $tag")
    }

    @Test
    fun `export holds the controller details and neutralises formulas`() {
        call(HttpRequest.PUT("$base/settings", mapOf("controller" to "Example Ltd $tag", "dataProtectionOfficer" to "dpo@example.test")))
        assertThat(call(HttpRequest.GET<Any>("$base/settings"))["controller"]).isEqualTo("Example Ltd $tag")
        create(complete("=1+1 $tag"))

        @Suppress("UNCHECKED_CAST")
        val bytes = client.toBlocking().retrieve(HttpRequest.GET<Any>("$base/export").bearerAuth(manager) as HttpRequest<Any>, ByteArray::class.java)
        XSSFWorkbook(bytes.inputStream()).use { workbook ->
            assertThat(workbook.getSheetAt(0).getRow(1).getCell(1).stringCellValue).isEqualTo("Example Ltd $tag")
            val names = workbook.getSheetAt(1).map { it.getCell(0).stringCellValue }
            assertThat(names.first()).isEqualTo("Name")
            assertThat(names.single { it.contains("=1+1 $tag") }).doesNotStartWith("=")
        }
    }
}

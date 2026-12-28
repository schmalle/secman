package com.secman.controller

import com.secman.domain.User
import com.secman.domain.UserMapping
import com.secman.repository.CyberdefTicketRepository
import com.secman.repository.UserMappingRepository
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The ticket REST surface over real HTTP: authentication, role gates, scoping, the workflow and error bodies. */
@MicronautTest(environments = ["test"], transactional = false)
class CyberdefTicketControllerIntegrationTest : BaseIntegrationTest() {
    @Inject @field:Client("/") lateinit var client: HttpClient
    @Inject lateinit var mapper: JsonMapper
    @Inject lateinit var users: UserRepository
    @Inject lateinit var mappings: UserMappingRepository
    @Inject lateinit var tickets: CyberdefTicketRepository

    private val tag = System.nanoTime().toString().takeLast(8)
    private val ownedAccount = "1" + tag.padStart(11, '0')
    private val foreignAccount = "2" + tag.padStart(11, '0')
    private val unroutedAccount = "3" + tag.padStart(11, '0')
    private lateinit var soc: User
    private lateinit var accountOwner: User
    private lateinit var outsider: User
    private lateinit var secChampion: User
    private val tokens = mutableMapOf<String, String>()

    /** Status and raw body of one call, whatever the status. */
    private class Reply(val status: HttpStatus, val body: String)

    @BeforeAll
    fun seed() {
        fun save(name: String, vararg roles: User.Role) =
            users.save(TestDataFactory.createUserWithRoles("$name$tag", "$name$tag@example.test", *roles))
        soc = save("tsoc", User.Role.USER, User.Role.CYBERDEF)
        accountOwner = save("towner", User.Role.USER)
        outsider = save("toutsider", User.Role.USER)
        secChampion = save("tchamp", User.Role.USER, User.Role.SECCHAMPION)
        mappings.save(UserMapping(email = accountOwner.email, user = accountOwner, awsAccountId = ownedAccount,
            awsAccountName = "payments-prod", domain = null))
        mappings.save(UserMapping(email = outsider.email, user = outsider, awsAccountId = foreignAccount, domain = null))
    }

    private fun token(user: User) = tokens.getOrPut(user.username) { TestAuthHelper.getAuthToken(client, user.username) }

    /** Always pass a fresh request: a reused MutableHttpRequest keeps its first Authorization header. */
    @Suppress("UNCHECKED_CAST")
    private fun send(request: MutableHttpRequest<*>, user: User? = null): Reply {
        val prepared = (user?.let { request.bearerAuth(token(it)) } ?: request) as HttpRequest<Any>
        return try {
            val response = client.toBlocking().exchange(prepared, String::class.java)
            Reply(response.status, response.body() ?: "")
        } catch (e: HttpClientResponseException) {
            Reply(e.status, e.response.getBody(String::class.java).orElse(""))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Reply.json(): Map<String, Any?> = mapper.readValue(body, Map::class.java) as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun Reply.jsonList(): List<Map<String, Any?>> = mapper.readValue(body,
        Argument.listOf(Argument.mapOf(Argument.STRING, Argument.OBJECT_ARGUMENT))) as List<Map<String, Any?>>

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.obj(key: String) = this[key] as Map<String, Any?>

    private fun Map<String, Any?>.long(key: String) = (this[key] as Number).toLong()

    private fun ticketJson(reference: String, account: String = ownedAccount, extra: Map<String, Any> = emptyMap()) =
        mapOf("externalReference" to reference, "awsAccountId" to account, "title" to "Finding $reference",
            "severity" to "HIGH", "description" to "Details for $reference") + extra

    private fun submit(reference: String, account: String = ownedAccount, delivery: Map<String, Any>? = null, user: User = soc): Reply {
        val body = mutableMapOf<String, Any>("ticket" to ticketJson(reference, account))
        delivery?.let { body["delivery"] = it }
        return send(HttpRequest.POST("/api/security-tickets", body), user)
    }

    private fun createTicket(reference: String): Long {
        val reply = submit(reference)
        assertThat(reply.status).describedAs(reply.body).isEqualTo(HttpStatus.CREATED)
        return reply.json().long("ticketId")
    }

    private fun detail(ticketId: Long, user: User = accountOwner) = send(HttpRequest.GET<Any>("/api/security-tickets/$ticketId"), user)

    private fun version(ticketId: Long) = detail(ticketId).json().obj("ticket").long("version")

    private val allEndpoints: List<() -> MutableHttpRequest<*>> = listOf(
        { HttpRequest.GET<Any>("/api/security-tickets") },
        { HttpRequest.GET<Any>("/api/security-tickets/summary") },
        { HttpRequest.GET<Any>("/api/security-tickets/1") },
        { HttpRequest.GET<Any>("/api/security-tickets/meta") },
        { HttpRequest.GET<Any>("/api/security-tickets/accounts") },
        { HttpRequest.GET<Any>("/api/security-tickets/1/notifications") },
        { HttpRequest.POST("/api/security-tickets", mapOf<String, Any>()) },
        { HttpRequest.POST("/api/security-tickets/batch", mapOf<String, Any>()) },
        { HttpRequest.POST("/api/security-tickets/1/transitions", mapOf("toStatus" to "CLOSED")) },
        { HttpRequest.POST("/api/security-tickets/1/comments", mapOf("comment" to "x")) },
        { HttpRequest.POST("/api/security-tickets/1/notifications/resend", mapOf<String, Any>()) }
    )

    @Test
    fun `every endpoint answers 401 without credentials`() {
        allEndpoints.forEach { request ->
            val built = request()
            assertThat(send(built).status).describedAs("%s %s", built.method, built.uri).isEqualTo(HttpStatus.UNAUTHORIZED)
        }
    }

    @Test
    fun `a plain user is refused 403 on submit, batch, meta, accounts, notifications and resend`() {
        val restricted = listOf(allEndpoints[3], allEndpoints[4], allEndpoints[5], allEndpoints[6], allEndpoints[7], allEndpoints[10])
        restricted.forEach { request ->
            val built = request()
            assertThat(send(built, outsider).status).describedAs("%s %s", built.method, built.uri).isEqualTo(HttpStatus.FORBIDDEN)
        }
    }

    @Test
    fun `a security champion may read every ticket but not submit or manage delivery`() {
        val ticketId = createTicket("HTTP-CHAMP-$tag")

        val list = send(HttpRequest.GET<Any>("/api/security-tickets?q=HTTP-CHAMP-$tag"), secChampion)
        assertThat(list.status).isEqualTo(HttpStatus.OK)
        assertThat(list.json()["content"] as List<*>).hasSize(1)
        assertThat(detail(ticketId, secChampion).status).isEqualTo(HttpStatus.OK)
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/summary"), secChampion).status).isEqualTo(HttpStatus.OK)
        assertThat(submit("HTTP-CHAMP-2-$tag", user = secChampion).status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/meta"), secChampion).status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/$ticketId/notifications"), secChampion).status).isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `creating answers 201 and the same reference again 200 DUPLICATE with the same ticket`() {
        val first = submit("HTTP-DUP-$tag")
        val again = submit("HTTP-DUP-$tag")

        assertThat(first.status).isEqualTo(HttpStatus.CREATED)
        assertThat(first.json()["outcome"]).isEqualTo("CREATED")
        assertThat(first.json()["ticketKey"] as String).matches("CD-\\d{4}-\\d{6}")
        assertThat(first.json()["recipients"]).isEqualTo(listOf(accountOwner.email))
        assertThat(again.status).isEqualTo(HttpStatus.OK)
        assertThat(again.json()["outcome"]).isEqualTo("DUPLICATE")
        assertThat(again.json().long("ticketId")).isEqualTo(first.json().long("ticketId"))
    }

    @Test
    fun `a dry run answers 200 WOULD_CREATE and stores nothing`() {
        val reply = submit("HTTP-DRY-$tag", delivery = mapOf("dryRun" to true))

        assertThat(reply.status).isEqualTo(HttpStatus.OK)
        assertThat(reply.json()["outcome"]).isEqualTo("WOULD_CREATE")
        assertThat(reply.json()["ticketId"]).isNull()
        assertThat(tickets.findByCreatedByUserIdAndExternalReference(soc.id!!, "HTTP-DRY-$tag")).isEmpty
    }

    @Test
    fun `an invalid ticket answers 400 with the offending fields named`() {
        val body = mapOf("ticket" to mapOf("awsAccountId" to "12", "severity" to "urgent", "title" to "", "description" to "d"))

        val reply = send(HttpRequest.POST("/api/security-tickets", body), soc)

        assertThat(reply.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(reply.json()["outcome"]).isEqualTo("REJECTED")
        assertThat(reply.json()["errorCode"]).isEqualTo("VALIDATION_ERROR")
        val fields = reply.json()["errors"] as List<*>
        assertThat(fields.map { (it as Map<*, *>)["field"] }).containsExactlyInAnyOrder("awsAccountId", "severity", "title")
    }

    @Test
    fun `an account nobody owns answers 422 UNROUTABLE_ACCOUNT`() {
        val reply = submit("HTTP-UNROUTED-$tag", account = unroutedAccount)

        assertThat(reply.status).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
        assertThat(reply.json()["errorCode"]).isEqualTo("UNROUTABLE_ACCOUNT")
        assertThat(tickets.findByCreatedByUserIdAndExternalReference(soc.id!!, "HTTP-UNROUTED-$tag")).isEmpty
    }

    @Test
    fun `an override to an unknown address answers 422 RECIPIENT_NOT_ALLOWED`() {
        val reply = submit("HTTP-OVR-$tag", delivery = mapOf("recipients" to listOf("nobody-$tag@unknown.example")))

        assertThat(reply.status).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
        assertThat(reply.json()["errorCode"]).isEqualTo("RECIPIENT_NOT_ALLOWED")
    }

    @Test
    fun `a batch answers 200 with one result per ticket even when one is rejected`() {
        val body = mapOf("tickets" to listOf(ticketJson("HTTP-B1-$tag"), ticketJson("HTTP-B2-$tag", account = unroutedAccount)))

        val reply = send(HttpRequest.POST("/api/security-tickets/batch", body), soc)

        assertThat(reply.status).isEqualTo(HttpStatus.OK)
        assertThat(reply.json().long("created")).isEqualTo(1L)
        assertThat(reply.json().long("rejected")).isEqualTo(1L)
        assertThat((reply.json()["results"] as List<*>).map { (it as Map<*, *>)["outcome"] }).containsExactly("CREATED", "REJECTED")
    }

    @Test
    fun `an empty batch answers 400 with the field error`() {
        val reply = send(HttpRequest.POST("/api/security-tickets/batch", mapOf("tickets" to emptyList<Any>())), soc)

        assertThat(reply.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(reply.json()["error"]).isEqualTo("VALIDATION_ERROR")
        assertThat((reply.json()["errors"] as List<*>).map { (it as Map<*, *>)["field"] }).containsExactly("tickets")
    }

    @Test
    fun `the owner sees the ticket in list, detail and summary and an outsider sees none of it`() {
        val ticketId = createTicket("HTTP-SCOPE-$tag")

        val ownerList = send(HttpRequest.GET<Any>("/api/security-tickets?q=HTTP-SCOPE-$tag"), accountOwner).json()
        assertThat((ownerList["content"] as List<*>).map { (it as Map<*, *>)["id"] as Number }.map { it.toLong() }).containsExactly(ticketId)
        assertThat(detail(ticketId).status).isEqualTo(HttpStatus.OK)
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/summary"), accountOwner).json().long("open")).isGreaterThanOrEqualTo(1L)

        assertThat(detail(ticketId, outsider).status).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets?accountId=$ownedAccount"), outsider).json().long("totalElements")).isZero()
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/summary"), outsider).json().long("total")).isZero()
    }

    @Test
    fun `an outsider gets 404 for a transition and a comment on someone else's ticket`() {
        val ticketId = createTicket("HTTP-OUTSIDER-$tag")

        val move = send(HttpRequest.POST("/api/security-tickets/$ticketId/transitions", mapOf("toStatus" to "CLOSED", "comment" to "x")), outsider)
        val comment = send(HttpRequest.POST("/api/security-tickets/$ticketId/comments", mapOf("comment" to "x")), outsider)

        assertThat(move.status).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(move.json()["error"]).isEqualTo("NOT_FOUND")
        assertThat(comment.status).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(version(ticketId)).isZero()
    }

    @Test
    fun `an unknown ticket ticketId answers 404`() {
        assertThat(detail(Long.MAX_VALUE, soc).status).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `the owner closes with a comment, is stopped by a stale version, and reopens`() {
        val ticketId = createTicket("HTTP-FLOW-$tag")
        val startVersion = version(ticketId)
        val before = detail(ticketId).json()
        assertThat(before["allowedTransitions"]).isEqualTo(listOf("CLOSED"))
        assertThat(before["commentRequiredFor"]).isEqualTo(listOf("CLOSED"))

        val bare = send(HttpRequest.POST("/api/security-tickets/$ticketId/transitions", mapOf("toStatus" to "CLOSED")), accountOwner)
        assertThat(bare.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(bare.json()["error"]).isEqualTo("COMMENT_REQUIRED")

        val stale = send(HttpRequest.POST("/api/security-tickets/$ticketId/transitions",
            mapOf("toStatus" to "CLOSED", "comment" to "done", "expectedVersion" to startVersion + 5)), accountOwner)
        assertThat(stale.status).isEqualTo(HttpStatus.CONFLICT)
        assertThat(stale.json()["error"]).isEqualTo("VERSION_CONFLICT")

        val closed = send(HttpRequest.POST("/api/security-tickets/$ticketId/transitions",
            mapOf("toStatus" to "CLOSED", "comment" to "Removed public access", "expectedVersion" to startVersion)), accountOwner)
        assertThat(closed.status).describedAs(closed.body).isEqualTo(HttpStatus.OK)
        assertThat(closed.json().obj("ticket")["status"]).isEqualTo("CLOSED")
        assertThat(closed.json()["closedAt"]).isNotNull()

        val reopened = send(HttpRequest.POST("/api/security-tickets/$ticketId/transitions",
            mapOf("toStatus" to "OPEN", "comment" to "Still reachable")), accountOwner)
        assertThat(reopened.status).isEqualTo(HttpStatus.OK)
        assertThat(reopened.json().obj("ticket")["status"]).isEqualTo("OPEN")
        assertThat(reopened.json()["closedAt"]).isNull()
        val kinds = (reopened.json()["events"] as List<*>).map { (it as Map<*, *>)["actorKind"] to it["eventType"] }
        assertThat(kinds).containsExactly("DEFENDER" to "CREATED", "OWNER" to "STATUS_CHANGED", "OWNER" to "STATUS_CHANGED")
    }

    @Test
    fun `a transition dry run reports the side and changes nothing`() {
        val ticketId = createTicket("HTTP-PREVIEW-$tag")
        val startVersion = version(ticketId)

        val reply = send(HttpRequest.POST("/api/security-tickets/$ticketId/transitions",
            mapOf("toStatus" to "CLOSED", "comment" to "fixed", "dryRun" to true, "expectedVersion" to startVersion)), accountOwner)

        assertThat(reply.status).isEqualTo(HttpStatus.OK)
        assertThat(reply.json()["actingAs"]).isEqualTo("OWNER")
        assertThat(reply.json()["dryRun"]).isEqualTo(true)
        assertThat(version(ticketId)).isEqualTo(startVersion)
        assertThat(detail(ticketId).json().obj("ticket")["status"]).isEqualTo("OPEN")
    }

    @Test
    fun `an empty comment is a validation error and a real one is recorded`() {
        val ticketId = createTicket("HTTP-COMMENT-$tag")

        val empty = send(HttpRequest.POST("/api/security-tickets/$ticketId/comments", mapOf("comment" to "   ")), accountOwner)
        val real = send(HttpRequest.POST("/api/security-tickets/$ticketId/comments", mapOf("comment" to "Which snapshot?")), accountOwner)

        assertThat(empty.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(empty.json()["error"]).isEqualTo("VALIDATION_ERROR")
        assertThat(real.status).isEqualTo(HttpStatus.OK)
        val last = (real.json()["events"] as List<*>).last() as Map<*, *>
        assertThat(last["eventType"]).isEqualTo("COMMENT")
        assertThat(last["comment"]).isEqualTo("Which snapshot?")
    }

    @Test
    fun `an oversize page request is clamped to 200 and bad filters answer 400`() {
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets?size=5000&page=-2"), soc).json().long("size")).isEqualTo(200L)
        listOf("status=BOGUS", "severity=URGENT", "updatedSince=yesterday").forEach {
            val reply = send(HttpRequest.GET<Any>("/api/security-tickets?$it"), soc)
            assertThat(reply.status).describedAs(it).isEqualTo(HttpStatus.BAD_REQUEST)
            assertThat(reply.json()["error"]).isEqualTo("VALIDATION_ERROR")
        }
    }

    @Test
    fun `defence reads the delivery state, resends and picks accounts without seeing addresses`() {
        val ticketId = createTicket("HTTP-DELIVERY-$tag")

        val rows = send(HttpRequest.GET<Any>("/api/security-tickets/$ticketId/notifications"), soc).jsonList()
        assertThat(rows.map { it["recipientEmail"] to it["kind"] }).containsExactly(accountOwner.email to "CREATED")

        val resend = send(HttpRequest.POST("/api/security-tickets/$ticketId/notifications/resend", mapOf<String, Any>()), soc).json()
        assertThat(resend.keys).containsExactlyInAnyOrder("attempted", "sent", "failed")

        val picker = send(HttpRequest.GET<Any>("/api/security-tickets/accounts?q=${ownedAccount.take(8)}&limit=5"), soc)
        assertThat(picker.status).isEqualTo(HttpStatus.OK)
        assertThat(picker.body).doesNotContain("@")
        val found = picker.jsonList().single { it["awsAccountId"] == ownedAccount }
        assertThat(found["accountName"]).isEqualTo("payments-prod")
        assertThat((found["recipientCount"] as Number).toInt()).isEqualTo(1)
        assertThat(found["routable"]).isEqualTo(true)
    }

    @Test
    fun `the meta endpoint serves the limits and severities`() {
        val meta = send(HttpRequest.GET<Any>("/api/security-tickets/meta"), soc).json()

        assertThat(meta.obj("limits")["title"]).isEqualTo(200)
        assertThat((meta["severities"] as List<*>).map { (it as Map<*, *>)["name"] }).containsExactly("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO")
    }

    @Test
    fun `the literal routes are not swallowed by the ticketId route`() {
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/summary"), outsider).json().keys)
            .containsExactlyInAnyOrder("total", "open", "closed", "overdue")
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/meta"), outsider).status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/accounts"), outsider).status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/meta"), soc).json()).containsKey("severities")
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/accounts"), soc).jsonList()).isNotNull()
        assertThat(send(HttpRequest.GET<Any>("/api/security-tickets/summary"), soc).json()).containsKey("total")
    }

    @Test
    fun `there is no delete, put or patch on a ticket or on the collection`() {
        val ticketId = createTicket("HTTP-NODELETE-$tag")

        listOf(
            HttpRequest.DELETE<Any>("/api/security-tickets/$ticketId"), HttpRequest.DELETE<Any>("/api/security-tickets"),
            HttpRequest.PUT("/api/security-tickets/$ticketId", mapOf<String, Any>()), HttpRequest.PATCH("/api/security-tickets/$ticketId", mapOf<String, Any>())
        ).forEach { request ->
            assertThat(send(request, soc).status).describedAs("%s %s", request.method, request.uri).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED)
        }
        assertThat(detail(ticketId, soc).status).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `malformed JSON answers 400 without a stack trace, SQL or class names`() {
        val reply = send(HttpRequest.POST("/api/security-tickets", "{not json").contentType(MediaType.APPLICATION_JSON_TYPE), soc)

        assertThat(reply.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(reply.body).doesNotContain("\tat ", "com.secman", "java.", "org.hibernate", "SELECT ", "Exception")
    }

    @Test
    fun `a non-numeric ticket ticketId answers 400 without internals`() {
        val reply = send(HttpRequest.GET<Any>("/api/security-tickets/not-a-number"), soc)

        assertThat(reply.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(reply.body).doesNotContain("\tat ", "com.secman", "org.hibernate", "SELECT ")
    }
}

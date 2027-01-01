package com.secman.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.Asset
import com.secman.domain.McpPermission
import com.secman.domain.User
import com.secman.domain.UserMapping
import com.secman.dto.DirectIntegrationRunRequest
import com.secman.dto.PqcObservationInput
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.tools.ImportAwsPublicIpsTool
import com.secman.mcp.tools.ListAwsPublicIpsTool
import com.secman.repository.AssetRepository
import com.secman.repository.UserMappingRepository
import com.secman.repository.UserRepository
import com.secman.service.AssetBulkDeleteService
import com.secman.service.AssetCascadeDeleteService
import com.secman.service.McpAuditService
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
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** The address register against real HTTP and MariaDB, with made-up accounts only. */
@MicronautTest(environments = ["test"], transactional = false)
class AwsPublicIpIntegrationTest {
    @Inject @field:Client("/") lateinit var http: HttpClient
    @Inject lateinit var users: UserRepository
    @Inject lateinit var assets: AssetRepository
    @Inject lateinit var mappings: UserMappingRepository
    @Inject lateinit var deletion: AssetCascadeDeleteService
    @Inject lateinit var bulkDeletion: AssetBulkDeleteService
    @Inject lateinit var importTool: ImportAwsPublicIpsTool
    @Inject lateinit var listTool: ListAwsPublicIpsTool
    @Inject lateinit var mapper: ObjectMapper
    @Inject lateinit var health: com.secman.service.IntegrationHealthRepository
    @Inject lateinit var transactions: io.micronaut.transaction.TransactionOperations<java.sql.Connection>

    private val a = "111111111111"
    private val b = "222222222222"
    private val json = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()
    private val admin by lazy { login(User.Role.ADMIN).second }

    @BeforeEach
    fun clear() {
        bulkDeletion.deleteAllAssets()
    }

    private fun login(vararg roles: User.Role): Pair<User, String> {
        val name = "ip-" + UUID.randomUUID()
        val user = users.save(TestDataFactory.createUserWithRoles(name, "$name@example.test", User.Role.USER, *roles))
        return user to TestAuthHelper.getAuthToken(http, name)
    }

    private fun csv(vararg lines: String) =
        (listOf("Timestamp;Account ID;Elastic IP;Account Owner") + lines).joinToString("\n")

    private fun line(ips: String, account: String = a, hour: Int = 10, owner: String = "owner@example.test") =
        "2026-12-01-%02d:00:00;%s;%s;%s".format(hour, account, ips, owner)

    private fun upload(text: String, token: String = admin, dryRun: Boolean = false): JsonNode {
        val body = MultipartBody.builder().addPart("csvFile", "a.csv", MediaType.of("text/csv"), text.toByteArray())
            .addPart("dryRun", dryRun.toString()).build()
        val request = HttpRequest.POST("/api/aws-public-ips/import", body)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE).bearerAuth(token)
        return json.readTree(http.toBlocking().retrieve(request, String::class.java))
    }

    private fun get(path: String, token: String = admin): JsonNode =
        json.readTree(http.toBlocking().retrieve(HttpRequest.GET<Any>(path).bearerAuth(token), String::class.java))

    private fun rows(query: String = "?state=ALL", token: String = admin) =
        get("/api/aws-public-ips$query", token)["content"].toList()

    private fun assetNamed(name: String): Asset = assets.findAll().single { it.name == name }

    private fun count(sql: String): Long = transactions.executeRead<Long> { state ->
        state.connection.prepareStatement(sql).use { s -> s.executeQuery().use { check(it.next()); it.getLong(1) } }
    }

    private fun sql(statement: String) = transactions.executeWrite<Int> { state ->
        state.connection.prepareStatement(statement).use { it.executeUpdate() }
    }

    private fun context(user: User) = McpExecutionContext(
        apiKeyId = 1L, apiKeyName = "k", delegatedUserId = user.id,
        delegatedUserEmail = user.email, delegatedUsername = user.username,
        delegatedUserRoles = setOf("ADMIN"), isAdmin = true, accessibleAssetIds = null,
        accessibleWorkgroupIds = null,
        effectivePermissions = setOf(McpPermission.ASSETS_READ, McpPermission.ASSETS_WRITE))

    private fun status(block: () -> Any): HttpStatus =
        try { block(); HttpStatus.OK } catch (e: HttpClientResponseException) { e.status }

    private fun run(assetId: Long?, ip: String, minutesAgo: Long, token: String = admin) = http.toBlocking().exchange(
        HttpRequest.POST("/api/integrations/v1/direct-runs", DirectIntegrationRunRequest(
            "pqc", "https://$ip/", null, "ip-run:" + UUID.randomUUID(), "SUCCESS", true,
            Instant.now().minusSeconds(minutesAgo * 60 + 5), Instant.now().minusSeconds(minutesAgo * 60), "{}",
            emptyList()
        ).copy(assetId = assetId, pqc = PqcObservationInput("https://$ip:443/", "NO_TLS13"))).bearerAuth(token),
        String::class.java)

    @Test
    fun `issues carry the CSV line or an explicit null`() {
        upload(csv(line("5.6.7.8", hour = 11)))
        val issues = upload(csv(line("5.6.7.8"), line("10.0.0.1", b)), dryRun = true)["issues"].toList()
        assertThat(issues.single { it["field"].asText() == "Elastic IP" }["line"].asInt()).isEqualTo(3)
        val wholeFile = issues.single { it["field"].asText() == "Timestamp" }
        assertThat(wholeFile.has("line")).isTrue()
        assertThat(wholeFile["line"].isNull).isTrue()
    }

    @Test
    fun `preview writes nothing, apply is idempotent`() {
        val text = csv(line("5.6.7.8 (web)|1.2.3.4 (NAT Gateway)|2600::1"))
        assertThat(upload(text, dryRun = true)["counts"]["created"].asInt()).isEqualTo(3)
        assertThat(assets.findAll().toList()).isEmpty()

        assertThat(upload(text)["applied"].asBoolean()).isTrue()
        val asset = assetNamed("5.6.7.8")
        assertThat(listOf(asset.type, asset.uri, asset.owner, asset.cloudAccountId, asset.lastSeen))
            .containsExactly("Public IP", "https://5.6.7.8/", "owner@example.test", a, null)
        assertThat(assetNamed("2600::1").uri).isEqualTo("https://[2600::1]/")

        val again = upload(text)
        assertThat(again["counts"]["unchanged"].asInt()).isEqualTo(3)
        assertThat(again["changesTotal"].asInt()).isZero()
        val row = rows().first { it["ip"].asText() == "5.6.7.8" }
        assertThat(row["assetCurrent"].asBoolean()).isFalse()
        assertThat(row["serverCurrent"].asBoolean()).isFalse()
        assertThat(Instant.parse(row["sourceObservedAt"].asText())).isEqualTo(Instant.parse("2026-12-01T10:00:00Z"))
        assertThat(get("/api/aws-public-ips")["counts"]["notScannable"].asInt()).isEqualTo(1)
    }

    @Test
    fun `retire and reactivate renames the asset and opens a new PQC period`() {
        upload(csv(line("5.6.7.8")))
        val id = assetNamed("5.6.7.8").id!!
        run(id, "5.6.7.8", 30)
        assertThat(rows().single()["assetCurrent"].asBoolean()).isTrue()

        upload(csv(line("", hour = 11)))
        assertThat(assetNamed("5.6.7.8 (retired $a)").id).isEqualTo(id)
        assertThat(count("SELECT COUNT(*) FROM pqc_observation")).isZero()
        assertThat(count("SELECT COUNT(*) FROM pqc_status_period WHERE ended_at IS NULL")).isZero()
        assertThat(status { run(id, "5.6.7.8", 20) }).isEqualTo(HttpStatus.CONFLICT)
        assertThat(get("/api/integrations/v1/scan-targets")["totalElements"].asInt()).isZero()
        assertThat(assets.findInternetFacingWithIp()).isEmpty()
        assertThat(get("/api/integrations/v1/summary")["staleSubjects"].asInt()).isZero()

        assertThat(upload(csv(line("5.6.7.8", hour = 12)))["counts"]["reactivated"].asInt()).isEqualTo(1)
        assertThat(assetNamed("5.6.7.8").id).isEqualTo(id)
        run(id, "5.6.7.8", 10)
        assertThat(count("SELECT COUNT(*) FROM pqc_status_period")).isEqualTo(2)
        assertThat(count("SELECT COUNT(*) FROM pqc_status_period WHERE ended_at IS NULL")).isEqualTo(1)
    }

    @Test
    fun `a move leaves findings with the old asset and out of the new account's reach`() {
        val (reader, token) = login(User.Role.VULN)
        mappings.save(UserMapping(email = reader.email, awsAccountId = b, domain = null))
        upload(csv(line("5.6.7.8")))
        val oldId = assetNamed("5.6.7.8").id!!
        run(oldId, "5.6.7.8", 30)
        assertThat(rows(token = token)).isEmpty()

        assertThat(upload(csv(line("5.6.7.8", b, hour = 11)))["counts"]["moved"].asInt()).isEqualTo(1)
        val visible = rows(token = token).single()
        assertThat(visible["accountId"].asText()).isEqualTo(b)
        assertThat(visible["assetId"].asLong()).isNotEqualTo(oldId)
        assertThat(count("SELECT COUNT(*) FROM integration_run r JOIN integration_subject s ON s.id = r.subject_id " +
            "WHERE s.asset_id = $oldId")).isEqualTo(1)
        assertThat(status { run(oldId, "5.6.7.8", 20, token) }).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(get("/api/integrations/v1/scan-targets", token)["content"].single()["assetId"].asLong())
            .isEqualTo(visible["assetId"].asLong())
    }

    @Test
    fun `adopts a matching asset, keeps others and shows them as server`() {
        val own = assets.save(TestDataFactory.createAsset("5.6.7.8").apply { cloudAccountId = a }).id!!
        val server = assets.save(TestDataFactory.createAsset("web-1", ip = "1.2.3.4")).id!!
        val foreign = assets.save(TestDataFactory.createAsset("8.8.8.8").apply { cloudAccountId = b }).id!!

        upload(csv(line("5.6.7.8|1.2.3.4|8.8.8.8")))

        val byIp = rows().associateBy { it["ip"].asText() }
        assertThat(byIp.getValue("5.6.7.8")["assetId"].asLong()).isEqualTo(own)
        assertThat(byIp.getValue("1.2.3.4")["serverAssetId"].asLong()).isEqualTo(server)
        assertThat(byIp.getValue("1.2.3.4")["serverCurrent"].asBoolean()).isTrue()
        assertThat(byIp.getValue("8.8.8.8")["assetId"].asLong()).isNotEqualTo(foreign)
        assertThat(assetNamed("8.8.8.8 (AWS $a)").cloudAccountId).isEqualTo(a)
    }

    @Test
    fun `scan targets filter addresses and mark their kind`() {
        assets.save(TestDataFactory.createAsset("web.example.test").apply { uri = "https://web.example.test/" })
        upload(csv(line("5.6.7.8|1.2.3.4 (NAT Gateway)")))
        fun targets(query: String) = get("/api/integrations/v1/scan-targets$query")["content"]
            .map { it["kind"].asText() + " " + it["assetName"].asText() }

        assertThat(targets("")).containsExactlyInAnyOrder("WEB web.example.test", "AWS_IP 5.6.7.8")
        assertThat(targets("?mode=security")).containsExactly("WEB web.example.test")
        assertThat(targets("?awsIps=only&includeUnscannable=true"))
            .containsExactlyInAnyOrder("AWS_IP 5.6.7.8", "AWS_IP 1.2.3.4")
        assertThat(targets("?awsIps=exclude")).containsExactly("WEB web.example.test")
        assertThat(assets.findInternetFacingWithIp().map { it.name }).containsExactly("5.6.7.8")
        assertThat(status { targets("?awsIps=maybe") }).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `import is ADMIN only, invalid files are 400 and the brake writes nothing`() {
        val vuln = login(User.Role.VULN).second
        assertThat(status { upload(csv(line("5.6.7.8")), vuln) }).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status { upload("nonsense") }).isEqualTo(HttpStatus.BAD_REQUEST)
        upload(csv(line((1..11).joinToString("|") { "8.8.4.$it" })))
        val blocked = upload(csv(line("", hour = 11)))
        assertThat(blocked["blocked"].asBoolean()).isTrue()
        assertThat(blocked["applied"].asBoolean()).isFalse()
        assertThat(count("SELECT COUNT(*) FROM aws_public_ip WHERE retired_at IS NULL")).isEqualTo(11)
        val export = http.toBlocking().retrieve(
            HttpRequest.GET<Any>("/api/aws-public-ips/export").bearerAuth(admin), ByteArray::class.java)
        assertThat(export.copyOf(2)).isEqualTo("PK".toByteArray())
    }

    @Test
    fun `deleting assets removes their register rows`() {
        upload(csv(line("5.6.7.8|1.2.3.4")))
        deletion.deleteAsset(assetNamed("5.6.7.8").id!!, "ip-admin")
        assertThat(count("SELECT COUNT(*) FROM aws_public_ip")).isEqualTo(1)
        bulkDeletion.deleteAllAssets()
        assertThat(count("SELECT COUNT(*) FROM aws_public_ip")).isZero()
    }

    @Test
    fun `MCP tools preview, apply and list with serialisable results`() {
        val user = login(User.Role.ADMIN).first
        val context = context(user)
        val csv = csv(line("5.6.7.8"))

        val preview = runBlocking { importTool.execute(mapOf("csv" to csv), context) }
        assertThat(preview.isError).isFalse()
        assertThat(assets.findAll().toList()).isEmpty()
        val applied = runBlocking { importTool.execute(mapOf("csv" to csv, "confirm" to true), context) }
        assertThat(mapper.writeValueAsString((applied as com.secman.mcp.tools.McpToolResult.Success).content)).contains("\"applied\":true")
        val listed = runBlocking { listTool.execute(emptyMap(), context) }
        assertThat(mapper.writeValueAsString((listed as com.secman.mcp.tools.McpToolResult.Success).content)).contains("5.6.7.8", "2026-12-01T10:00:00Z")
        assertThat(McpAuditService.auditableArguments(mapOf("csv" to csv))).containsEntry("csv", "[withheld]")
    }

    private fun xml(path: String, part: String, body: String) {
        val multipart = MultipartBody.builder()
            .addPart(part, "scan.xml", MediaType.APPLICATION_XML_TYPE, body.toByteArray()).build()
        http.toBlocking().retrieve(HttpRequest.POST(path, multipart)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE).bearerAuth(admin), String::class.java)
    }

    private fun host(ip: String, hostname: String?) =
        "<host endtime=\"1700000000\"><status state=\"up\"/><address addr=\"$ip\" addrtype=\"ipv4\"/>" +
            (hostname?.let { "<hostnames><hostname name=\"$it\"/></hostnames>" } ?: "") +
            "<ports><port protocol=\"tcp\" portid=\"443\"><state state=\"open\"/></port></ports></host>"

    private fun nmap(ip: String, hostname: String? = null) = xml("/api/scan/upload-nmap", "file",
        "<?xml version=\"1.0\"?><nmaprun scanner=\"nmap\" start=\"1700000000\">${host(ip, hostname)}</nmaprun>")

    private fun masscan(ip: String) = xml("/api/import/upload-masscan-xml", "xmlFile",
        "<?xml version=\"1.0\"?><nmaprun scanner=\"masscan\" start=\"1700000000\">${host(ip, null)}</nmaprun>")

    private fun scannedAsset() = count("SELECT asset_id FROM scan_result ORDER BY id DESC LIMIT 1")

    private fun registerAsset(account: String) =
        count("SELECT asset_id FROM aws_public_ip WHERE account_id = '$account'")

    private fun server(name: String, account: String?) =
        assets.save(TestDataFactory.createAsset(name, ip = "5.6.7.8").apply { cloudAccountId = account }).id!!

    @Test
    fun `scans after a move land on the new account's asset`() {
        upload(csv(line("5.6.7.8")))
        upload(csv(line("5.6.7.8", b, hour = 11)))
        listOf<() -> Unit>({ nmap("5.6.7.8") }, { masscan("5.6.7.8") }).forEach {
            it()
            assertThat(scannedAsset()).isEqualTo(registerAsset(b))
        }
    }

    @Test
    fun `a known server of the register's account keeps receiving scans`() {
        upload(csv(line("5.6.7.8")))
        upload(csv(line("5.6.7.8", b, hour = 11)))
        val own = server("web-own", b)
        listOf<() -> Unit>({ nmap("5.6.7.8") }, { masscan("5.6.7.8") }).forEach {
            it()
            assertThat(scannedAsset()).isEqualTo(own)
        }
    }

    @Test
    fun `a server of another account does not receive scans of a registered address`() {
        server("web-other", a)
        upload(csv(line("5.6.7.8", b)))
        listOf<() -> Unit>({ nmap("5.6.7.8") }, { masscan("5.6.7.8") }).forEach {
            it()
            assertThat(scannedAsset()).isEqualTo(registerAsset(b))
        }
    }

    @Test
    fun `a retired asset is never picked by address or host name`() {
        upload(csv(line("5.6.7.8")))
        val retired = registerAsset(a)
        upload(csv(line("", hour = 11)))
        sql("UPDATE asset SET name = 'gone.example.test' WHERE id = $retired")
        nmap("5.6.7.8", "gone.example.test")
        assertThat(scannedAsset()).isNotEqualTo(retired)
        sql("DELETE FROM scan_port")
        sql("DELETE FROM scan_result")
        bulkDeletion.deleteAllAssets()
        upload(csv(line("5.6.7.8")))
        val again = registerAsset(a)
        upload(csv(line("", hour = 11)))
        masscan("5.6.7.8")
        assertThat(scannedAsset()).isNotEqualTo(again)
    }

    @Test
    fun `an address that stops being scannable neither fails nor goes stale`() {
        upload(csv(line("5.6.7.8")))
        run(registerAsset(a), "5.6.7.8", 30)
        sql("UPDATE integration_subject SET last_status = 'FAILED', created_at = '2020-01-01', " +
            "last_successful_scan_at = NULL, last_scan_at = '2020-01-01'")
        assertThat(get("/api/integrations/v1/summary")["failedSubjects"].asInt()).isEqualTo(1)

        upload(csv(line("5.6.7.8 (NAT Gateway)", hour = 11)))
        val summary = get("/api/integrations/v1/summary")
        assertThat(summary["failedSubjects"].asInt()).isZero()
        assertThat(summary["staleSubjects"].asInt()).isZero()
        val scanner = count("SELECT scanner_id FROM integration_subject")
        assertThat(health.claimStaleSubjects(scanner, Instant.now())).isZero()
    }

    @Test
    fun `a registered scanner cannot report on a retired address`() {
        val (user, token) = login(User.Role.ADMIN)
        upload(csv(line("5.6.7.8")))
        val asset = registerAsset(a)
        fun send(path: String, body: Any) = json.readTree(http.toBlocking().retrieve(
            HttpRequest.POST("/api/integrations/v1$path", body).bearerAuth(token), String::class.java))
        val scanner = send("/scanners", com.secman.dto.IntegrationScannerRequest("ip-" + UUID.randomUUID(),
            "WEB_SECURITY", user.id!!))["id"].asLong()
        val empty = get("/api/integrations/v1/scanners/$scanner/subjects", token)
        assertThat(empty.has("content")).isTrue()
        val subject = send("/scanners/$scanner/subjects",
            com.secman.dto.IntegrationSubjectRequest(asset))["id"].asLong()
        upload(csv(line("", hour = 11)))
        val request = com.secman.dto.IntegrationRunRequest(scanner, subject, "ip-run", "SUCCESS", true,
            Instant.now().minusSeconds(60), Instant.now().minusSeconds(30))

        assertThat(status { send("/runs", request) }).isEqualTo(HttpStatus.CONFLICT)
    }

    @Test
    fun `empty scan targets still carry content`() {
        assertThat(get("/api/integrations/v1/scan-targets").has("content")).isTrue()
    }

    @Test
    fun `a wrongly typed MCP argument is an error`() {
        val user = login(User.Role.ADMIN).first
        val context = context(user)
        val listed = runBlocking { listTool.execute(mapOf("scannable" to "yes"), context) }
        assertThat(listed.isError).isTrue()
        val imported = runBlocking {
            importTool.execute(mapOf("csv" to csv(line("5.6.7.8")), "allowMassRetire" to "yes"), context)
        }
        assertThat(imported.isError).isTrue()
    }

    @Test
    fun `an IPv6 direct run without asset id finds the registered address`() {
        upload(csv(line("2600::1")))
        val registered = registerAsset(a)
        run(null, "[2600::1]", 10)
        assertThat(count("SELECT asset_id FROM integration_subject")).isEqualTo(registered)
        run(null, "[2600::2]", 10)
        assertThat(assetNamed("2600::2").name).isEqualTo("2600::2")
    }

    @Test
    fun `adoption ignores letter case, makes the asset external and is announced`() {
        val own = assets.save(TestDataFactory.createAsset("2600::ABCD")
            .apply { networkZone = com.secman.domain.NetworkZone.INTERNAL }).id!!
        val text = csv(line("2600::abcd"))
        listOf(true, false).forEach { preview ->
            val result = upload(text, dryRun = preview)
            val issue = result["issues"].single()
            assertThat(issue["message"].asText()).isEqualTo("An existing asset will be used for this address")
            assertThat(issue["value"].asText()).isEqualTo("2600::abcd")
            assertThat(issue["line"].isNull).isTrue()
            assertThat(result["counts"]["warnings"].asInt()).isEqualTo(1)
        }
        assertThat(registerAsset(a)).isEqualTo(own)
        assertThat(assets.findById(own).get().networkZone).isEqualTo(com.secman.domain.NetworkZone.EXTERNAL)
    }
}

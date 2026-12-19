package com.secman.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.nio.file.Files
import java.time.Instant

/**
 * Runs every owner-resolution case of the shared contract `docs/contracts/github-owner-resolution-v1.json`
 * against [GithubOwnerResolver]. secman_source runs the same file, so both implementations stay identical.
 */
class GithubOwnerResolutionVectorsTest {

    private val vectors: JsonNode = ObjectMapper().readTree(Files.readString(ContractFiles.locate("github-owner-resolution-v1.json")))

    @TestFactory
    fun `owner resolution cases`(): List<DynamicTest> = vectors.path("cases").map { case ->
        DynamicTest.dynamicTest(case.path("id").asText()) {
            val config = config(case.path("config"))
            val call = case.path("call")
            val actual = GithubOwnerResolver.resolve(
                repo(case.path("repository")), inputs(case.path("inputs")), config,
                RecipientCall(strings(call.path("allowedDomains")), strings(call.path("serverCeilingDomains"))),
                Instant.parse(case.path("now").asText())
            )
            assertThat(summary(actual)).isEqualTo(expected(case.path("expected")))
        }
    }

    @Test
    fun `the contract carries all seventy two owner cases`() {
        assertThat(vectors.path("cases").size()).isGreaterThanOrEqualTo(72)
    }

    @Test
    fun `contract defaults equal the resolver defaults`() {
        val defaultValues = vectors.path("defaults")
        val resolverDefaults = OwnerResolverConfig()
        assertThat(resolverDefaults.customPropertyNames).isEqualTo(strings(defaultValues.path("customPropertyNames")))
        assertThat(resolverDefaults.commitLookbackDays).isEqualTo(defaultValues.path("commitLookbackDays").asInt())
        assertThat(resolverDefaults.maxRecipients).isEqualTo(defaultValues.path("maxRecipients").asInt())
        assertThat(resolverDefaults.minCommits).isEqualTo(defaultValues.path("minCommits").asInt())
        assertThat(resolverDefaults.topCommitters).isEqualTo(defaultValues.path("topCommitters").asInt())
        assertThat(resolverDefaults.halfLifeDays).isEqualTo(defaultValues.path("halfLifeDays").asInt())
        assertThat(resolverDefaults.botLogins).isEqualTo(strings(defaultValues.path("botLogins")))
        assertThat(OwnerContract.SOURCE_ORDER).isEqualTo(strings(vectors.path("sourceOrder")))
        assertThat(OwnerContract.CONFIDENCE_ORDER).isEqualTo(strings(vectors.path("confidenceOrder")))
    }

    private fun strings(n: JsonNode): List<String>? = if (n.isMissingNode || n.isNull) null else n.map { it.asText() }

    private fun config(overrides: JsonNode): OwnerResolverConfig {
        val defaultValues = vectors.path("defaults")
        fun node(key: String) = if (overrides.has(key)) overrides.path(key) else defaultValues.path(key)
        return OwnerResolverConfig(
            customPropertyNames = strings(node("customPropertyNames"))!!,
            trustedEmailDomains = strings(node("trustedEmailDomains")) ?: emptyList(),
            commitLookbackDays = node("commitLookbackDays").asInt(),
            maxRecipients = node("maxRecipients").asInt(),
            minCommits = node("minCommits").asInt(),
            topCommitters = node("topCommitters").asInt(),
            halfLifeDays = node("halfLifeDays").asInt(),
            botLogins = strings(node("botLogins"))!!
        )
    }

    private fun repo(n: JsonNode) = OwnerRepoRef(
        n.path("instance").asText(), n.path("owner").asText(), n.path("name").asText(),
        n.path("defaultBranch").asText(null), n.path("htmlUrl").asText()
    )

    private fun inputs(n: JsonNode): OwnerInputs {
        val props = n.path("customProperties")
        return OwnerInputs(
            customProperties = when {
                props.isObject -> PropertyEvidence(values = props.properties().associate { it.key to if (it.value.isNull) null else it.value.asText() })
                props.isTextual && props.asText() == "FORBIDDEN" -> PropertyEvidence(forbidden = true)
                else -> PropertyEvidence()
            },
            manualOwnerEmail = n.path("manualOwnerEmail").asText(null),
            confirmedContacts = n.path("confirmedContacts").map(::contactRef),
            rejectedContacts = n.path("rejectedContacts").map(::contactRef),
            appRegister = n.path("appRegister").map {
                AppRegisterRow(it.path("githubRepositoryUrl").asText(), it.path("businessOwner").asText(""), it.path("applicationManager").asText(""))
            },
            secmanUsers = n.path("secmanUsers").map { SecmanUserRef(it.path("username").asText(), it.path("email").asText()) },
            codeowners = n.path("codeowners").takeIf { it.isObject }?.let { CodeownersFile(it.path("path").asText(), it.path("text").asText()) },
            codeownersFiles = n.path("codeownersFiles").map { CodeownersFile(it.path("path").asText(), it.path("text").asText()) },
            teams = n.path("teams").properties().associate { (k, v) -> k.lowercase() to v.map(::user) },
            collaboratorsAdmin = n.path("collaboratorsAdmin").map(::user),
            teamsWithPermission = n.path("teamsWithPermission").map { TeamPermission(it.path("slug").asText(), it.path("permission").asText()) },
            commits = n.path("commits").map(::commit),
            identityLinks = n.path("identityLinks").map { IdentityLinkRef(it.path("login").asText(), it.path("email").asText(), it.path("source").asText()) },
            orgMappings = n.path("orgMappings").properties().associate { it.key.lowercase() to it.value.asText() }
        )
    }

    private fun contactRef(n: JsonNode) = ContactRef(n.path("source").asText(), n.path("email").asText(""), n.path("login").asText(""))

    private fun user(n: JsonNode) = GhUser(n.path("login").asText(), if (n.has("id")) n.path("id").asLong() else null)

    private fun commit(n: JsonNode) = CommitEvidence(
        sha = n.path("sha").asText(), date = Instant.parse(n.path("date").asText()),
        authorLogin = n.path("authorLogin").asText(""), authorType = n.path("authorType").asText(""),
        committerLogin = n.path("committerLogin").asText(""),
        committerId = if (n.has("committerId")) n.path("committerId").asLong() else null,
        committerEmail = n.path("committerEmail").asText(""),
        verified = n.path("verified").asBoolean(false), verificationReason = n.path("verificationReason").asText("")
    )

    /** Contacts as the contract's `expected.contacts` spells them. */
    private fun summary(r: OwnerResolution): Map<String, Any> = mapOf(
        "contacts" to r.contacts.map { listOf(it.source, it.confidence, it.email, it.login, it.evidenceKey) },
        "recipients" to r.recipients, "unowned" to r.unowned,
        "propertyInvalid" to r.propertyInvalid, "rejectedByDomain" to r.rejectedByDomain
    )

    private fun expected(n: JsonNode): Map<String, Any> = mapOf(
        "contacts" to n.path("contacts").map {
            listOf(it.path("source").asText(), it.path("confidence").asText(), it.path("email").asText(), it.path("login").asText(), it.path("evidenceKey").asText())
        },
        "recipients" to n.path("recipients").map { it.asText() }, "unowned" to n.path("unowned").asBoolean(),
        "propertyInvalid" to n.path("propertyInvalid").asBoolean(), "rejectedByDomain" to n.path("rejectedByDomain").map { it.asText() }
    )
}

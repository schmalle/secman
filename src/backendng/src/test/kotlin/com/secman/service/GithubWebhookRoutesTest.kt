package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubWebhookRouting
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Event and action allowlist, DTO extraction and the drop of everything else. */
class GithubWebhookRoutesTest {

    private val mapper = ObjectMapper()

    private fun envelope(json: String) = GithubWebhookRoutes.parse(mapper, json.toByteArray())

    private fun route(event: String, json: String) = GithubWebhookRoutes.route(event, envelope(json))

    @ParameterizedTest
    @ValueSource(strings = ["created", "reopened", "fixed", "dismissed", "auto_dismissed", "auto_reopened", "reintroduced"])
    fun `every dependabot_alert action refreshes the repository`(action: String) {
        val route = route("dependabot_alert", """{"action":"$action","repository":{"id":7},"installation":{"id":9}}""")
        assertThat(route.routing).isEqualTo(GithubWebhookRouting.REFRESH_REPO)
        assertThat(route.queued).isTrue()
    }

    @ParameterizedTest
    @ValueSource(strings = ["archived", "unarchived", "renamed", "transferred", "deleted"])
    fun `every supported repository action refreshes the repository`(action: String) {
        assertThat(route("repository", """{"action":"$action","repository":{"id":7},"installation":{"id":9}}""").routing)
            .isEqualTo(GithubWebhookRouting.REFRESH_REPO)
    }

    @Test
    fun `unsupported actions and events are not queued`() {
        val base = ""","repository":{"id":7},"installation":{"id":9}}"""
        listOf(
            "dependabot_alert" to """{"action":"assigned"$base""",
            "repository" to """{"action":"created"$base""",
            "repository" to """{"action":"edited"$base""",
            "push" to """{"action":"created"$base""",
            "issues" to """{"action":"opened"$base""",
            "ping" to """{"zen":"x"$base"""
        ).forEach { (event, json) ->
            val route = route(event, json)
            assertThat(route.queued).describedAs("$event $json").isFalse()
            assertThat(route.routing).isEqualTo(GithubWebhookRouting.NONE)
        }
    }

    @Test
    fun `installation_repositories lists the added and removed ids, capped`() {
        val added = (1..40).joinToString(",") { """{"id":$it}""" }
        val removed = (41..80).joinToString(",") { """{"id":$it}""" }
        val env = envelope("""{"action":"added","installation":{"id":9},"repositories_added":[$added],"repositories_removed":[$removed]}""")
        assertThat(env.repoIds).hasSize(GithubWebhookRoutes.MAX_REPO_IDS)
        assertThat(env.repoIds.first()).isEqualTo(1)
        assertThat(GithubWebhookRoutes.route("installation_repositories", env).routing).isEqualTo(GithubWebhookRouting.INSTALLATION_REPOS)
    }

    @Test
    fun `installation_repositories needs an installation and at least one repository`() {
        assertThat(route("installation_repositories", """{"action":"removed","repositories_removed":[{"id":3}]}""").queued).isFalse()
        assertThat(route("installation_repositories", """{"action":"removed","installation":{"id":9}}""").queued).isFalse()
        assertThat(route("installation_repositories", """{"action":"edited","installation":{"id":9},"repositories_added":[{"id":3}]}""").queued).isFalse()
    }

    @Test
    fun `custom_property_values marks rediscovery and needs only a repository`() {
        val route = route("custom_property_values", """{"action":"updated","repository":{"id":7}}""")
        assertThat(route.routing).isEqualTo(GithubWebhookRouting.REDISCOVER)
        assertThat(route("custom_property_values", """{"action":"updated"}""").queued).isFalse()
    }

    @Test
    fun `a payload without the ids it needs is not queued`() {
        assertThat(route("dependabot_alert", """{"action":"created","installation":{"id":9}}""").queued).isFalse()
        assertThat(route("dependabot_alert", """{"action":"created","repository":{"id":7}}""").queued).isFalse()
        assertThat(route("dependabot_alert", """{"action":"created","repository":{"id":"7"},"installation":{"id":9}}""").queued).isFalse()
        assertThat(route("dependabot_alert", """{"action":"created","repository":{"id":-1},"installation":{"id":9}}""").queued).isFalse()
    }

    @Test
    fun `parsing keeps only the hint fields and ignores every other field`() {
        val env = envelope(
            """{"action":"created","alert":{"number":1,"security_advisory":{"severity":"critical"}},
               "repository":{"id":7,"full_name":"x/y","owner":{"login":"x","email":"owner@example.com"},"open_issues":99},
               "installation":{"id":9,"account":{"login":"x"}},"sender":{"login":"mallory"},"extra":[1,2,3]}"""
        )
        assertThat(env).isEqualTo(GithubWebhookEnvelope("created", 7, 9, emptyList()))
    }

    @Test
    fun `an action that is not a plain token is dropped`() {
        assertThat(envelope("""{"action":"created\nforged"}""").action).isNull()
        assertThat(envelope("""{"action":{"x":1}}""").action).isNull()
        assertThat(envelope("""{"action":"${"a".repeat(65)}"}""").action).isNull()
    }

    @Test
    fun `a payload that is not a JSON object is rejected`() {
        listOf("", "[]", "\"x\"", "not json", "{").forEach {
            assertThatThrownBy { GithubWebhookRoutes.parse(mapper, it.toByteArray()) }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }
}

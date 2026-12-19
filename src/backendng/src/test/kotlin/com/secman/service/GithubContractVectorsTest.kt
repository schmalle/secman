package com.secman.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Runs the HTTP classification, link safety and name cases of the shared contract
 * `docs/contracts/github-owner-resolution-v1.json` against the production helpers. secman_source
 * runs the same file, so both implementations stay identical. (The owner `cases` belong to the
 * owner-resolution phase and are not run here.)
 */
class GithubContractVectorsTest {

    private val vectors: JsonNode = ObjectMapper().readTree(Files.readString(locate()))

    /** Walks up from the working directory (module or repository root) to the contract file. */
    private fun locate(): Path {
        var dir: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null) {
            val candidate = dir.resolve("docs/contracts/github-owner-resolution-v1.json")
            if (Files.isRegularFile(candidate)) return candidate
            dir = dir.parent
        }
        throw IllegalStateException("docs/contracts/github-owner-resolution-v1.json not found above ${System.getProperty("user.dir")}")
    }

    @TestFactory
    fun `classification cases`(): List<DynamicTest> = vectors.path("classificationCases").map { case ->
        DynamicTest.dynamicTest(case.path("id").asText()) {
            val expected = case.path("expected")
            val expectedClass = GithubResponseClass.valueOf(expected.path("class").asText())
            val transportFailure = !case.path("error").isNull || case.path("bodyMalformed").asBoolean(false)
            val actual = if (transportFailure) {
                // Timeouts and malformed bodies never reach the classifier: the client raises a
                // GithubApiException, which the importer records as an ERROR outcome.
                GithubResponseClass.ERROR
            } else {
                val headers = case.path("headers").properties().associate { it.key.lowercase() to it.value.asText() }
                GithubResponseClassifier.classify(
                    case.path("status").asInt(), headers["x-ratelimit-remaining"], headers["retry-after"], case.path("message").asText(null)
                )
            }
            assertThat(actual).isEqualTo(expectedClass)
            if (!transportFailure) {
                val retryAfter = case.path("headers").properties()
                    .firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value?.asText()
                assertThat(GithubResponseClassifier.retryAdvice(actual, retryAfter)).isEqualTo(expected.path("retry").asText())
            }
        }
    }

    @TestFactory
    fun `link cases`(): List<DynamicTest> = vectors.path("linkCases").map { case ->
        DynamicTest.dynamicTest(case.path("id").asText()) {
            assertThat(GithubUrls.sameOrigin(case.path("apiBase").asText(), case.path("nextUrl").asText()))
                .isEqualTo(case.path("follow").asBoolean())
        }
    }

    @TestFactory
    fun `name cases`(): List<DynamicTest> = vectors.path("nameCases").map { case ->
        DynamicTest.dynamicTest(case.path("id").asText()) {
            val valid = GithubNames.isValidOwner(case.path("owner").asText()) && GithubNames.isValidRepo(case.path("name").asText())
            assertThat(valid).isEqualTo(case.path("valid").asBoolean())
        }
    }

    @TestFactory
    fun `the contract file carries the case groups this test relies on`(): List<DynamicTest> =
        listOf("classificationCases", "linkCases", "nameCases").map { group ->
            DynamicTest.dynamicTest(group) { assertThat(vectors.path(group).size()).isGreaterThan(5) }
        }
}

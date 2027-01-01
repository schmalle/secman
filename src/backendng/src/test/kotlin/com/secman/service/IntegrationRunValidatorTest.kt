package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.dto.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant

class IntegrationRunValidatorTest {
    private val validator = IntegrationRunValidator(ObjectMapper().findAndRegisterModules())
    private val time = Instant.parse("2026-09-06T10:00:00Z")
    private fun request() = IntegrationRunRequest(1, 2, "retry-key", "SUCCESS", true, time, time)

    @Test
    fun `accepts every supported integration scanner source`() {
        assertThat(IntegrationRunValidator.SOURCES)
            .containsExactlyInAnyOrder("SOURCE_CODE", "VISUAL", "WEB_SECURITY")
        assertThat(IntegrationRunValidator.RETIRED_SOURCES).containsExactly("GITHUB_AI")
    }

    @Test
    fun `shared v1 contract deserializes and validates`() {
        val mapper = ObjectMapper().findAndRegisterModules().registerModule(com.fasterxml.jackson.module.kotlin.KotlinModule.Builder().build())
        val fixture = java.nio.file.Path.of("../../docs/contracts/integration-run-v1.json")
        val body = mapper.readValue(java.nio.file.Files.readString(fixture), IntegrationRunRequest::class.java)
        val validated = validator.validate(body, time.plusSeconds(60))
        assertThat(validated.request.findings.single().severity).isEqualTo("INFO")
        assertThat(validated.attachments.single().single().bytes).isEqualTo("evidence".toByteArray())
    }

    @Test
    fun `only complete successful newer snapshots resolve`() {
        for (status in listOf("SUCCESS", "PARTIAL", "FAILED", "SKIPPED")) {
            for (complete in listOf(false, true)) {
                val run = request().copy(status = status, completeCoverage = complete)
                assertThat(IntegrationLifecycle.resolvesAbsent(run)).isEqualTo(status == "SUCCESS" && complete)
            }
        }
        assertThat(IntegrationLifecycle.isNewer(request(), time)).isFalse()
        assertThat(IntegrationLifecycle.isNewer(request(), time.minusSeconds(1))).isTrue()
        assertThat(IntegrationLifecycle.isNewer(request(), null)).isTrue()
    }

    @Test
    fun `validates zero finding snapshots and stable replay digests`() {
        val validated = validator.validate(request(), time)
        assertThat(validated.attachments).isEmpty()
        assertThat(validated.digest).isEqualTo(validator.validate(request(), time).digest)
        assertThat(validated.digest).isNotEqualTo(validator.validate(request().copy(completeCoverage = false), time).digest)
    }

    @Test
    fun `rejects oversized duplicate invalid evidence and future snapshots`() {
        val finding = IntegrationFindingInput("rule:location", severity = "INFO", title = "Observation")
        val invalid = listOf(
            request().copy(findings = List(501) { finding.copy(externalId = "rule-$it") }),
            request().copy(findings = listOf(finding, finding)),
            request().copy(completedAt = time.plusSeconds(601)),
            request().copy(findings = listOf(finding.copy(confidence = Double.NaN))),
            request().copy(findings = listOf(finding.copy(url = "javascript:alert(1)"))),
            request().copy(findings = listOf(finding.copy(attachments = listOf(IntegrationAttachmentInput("../a.txt", "text/plain", "YQ=="))))),
            request().copy(findings = listOf(finding.copy(attachments = listOf(IntegrationAttachmentInput("a.png", "image/png", "YQ=="))))),
            request().copy(findings = listOf(finding.copy(attachments = listOf(IntegrationAttachmentInput("a.txt", "text/plain", "%%%")))))
        )
        invalid.forEach { body -> assertThatThrownBy { validator.validate(body, time) }.isInstanceOf(io.micronaut.http.exceptions.HttpStatusException::class.java) }
    }

    @Test
    fun `INFO and UTF8 evidence survive validation`() {
        val run = request().copy(findings = listOf(IntegrationFindingInput("id", severity = "INFO", title = "Note",
            attachments = listOf(IntegrationAttachmentInput("note.txt", "text/plain", "ZXZpZGVuY2U=")))))
        assertThat(String(validator.validate(run, time).attachments.single().single().bytes)).isEqualTo("evidence")
    }

    @Test
    fun `validates bounded web inventory without URL query data`() {
        val inventory = WebInventoryInput(
            completeCoverage = true,
            exposure = WebExposureInput(
                "https://example.test/", "https://example.test/login", "REACHABLE",
                200, 1, "secman-web-check"
            ),
            components = listOf(WebComponentInput(
                "javascript_library:abc", "JAVASCRIPT_LIBRARY", "jQuery", "3.7.1",
                0.95, "RESOURCE_URL", "Matched jQuery resource URL",
                "https://cdn.example.test/jquery-3.7.1.min.js"
            ))
        )

        val validated = validator.validate(request().copy(inventory = inventory), time)

        assertThat(validated.inventoryJson).contains("JAVASCRIPT_LIBRARY", "REACHABLE")
        val invalid = listOf(
            inventory.copy(exposure = inventory.exposure!!.copy(configuredUrl = "https://example.test/?token=secret")),
            inventory.copy(exposure = null),
            inventory.copy(exposure = inventory.exposure.copy(reachability = "UNKNOWN")),
            inventory.copy(components = listOf(inventory.components.single().copy(category = "RUNTIME"))),
            inventory.copy(components = listOf(inventory.components.single(), inventory.components.single())),
            inventory.copy(components = listOf(inventory.components.single().copy(confidence = Double.NaN)))
        )
        invalid.forEach { value ->
            assertThatThrownBy { validator.validate(request().copy(inventory = value), time) }
                .isInstanceOf(io.micronaut.http.exceptions.HttpStatusException::class.java)
        }
    }

    private fun pqc() = PqcObservationInput("https://Example.COM/", "CLASSICAL_ONLY", "203.0.113.10", true, null, "x25519", false,
        "hybrid ML-KEM groups rejected", "RSA-2048", "sha256WithRSAEncryption", true)

    @Test
    fun `accepts a valid pqc block and normalizes the endpoint key`() {
        assertThat(validator.validate(request().copy(pqc = pqc()), time).request.pqc).isNotNull()
        assertThat(IntegrationRunValidator.pqcEndpointOrNull("https://Example.COM/")).isEqualTo("example.com" to 443)
        assertThat(IntegrationRunValidator.pqcEndpointOrNull("https://example.com:8443/x")).isEqualTo("example.com" to 8443)
        assertThat(validator.validate(request().copy(pqc = pqc().copy(ip = "2001:db8::1")), time)).isNotNull()
    }

    @Test
    fun `rejects invalid pqc blocks`() {
        val invalid = listOf(
            pqc().copy(endpoint = "http://example.com/"), pqc().copy(endpoint = "https://u:p@example.com/"),
            pqc().copy(endpoint = "https://example.com/?q=1"), pqc().copy(endpoint = "https://example.com/#f"),
            pqc().copy(endpoint = "https://example.com/" + "a".repeat(2048)), pqc().copy(endpoint = "/relative"),
            pqc().copy(status = "pq_preferred"), pqc().copy(ip = "example.com"), pqc().copy(ip = "999.1.1.1"),
            pqc().copy(ip = "1.2.3.4%eth0"), pqc().copy(pqGroup = "x25519-mlkem"), pqc().copy(preferredGroup = "a".repeat(65)),
            pqc().copy(certificateKey = "RSA\n2048"), pqc().copy(certificateSignature = "a".repeat(101)),
            pqc().copy(reason = "a".repeat(501))
        )
        invalid.forEach { pqc ->
            assertThatThrownBy { validator.validate(request().copy(pqc = pqc), time) }
                .isInstanceOf(io.micronaut.http.exceptions.HttpStatusException::class.java)
        }
    }

    @Test
    fun `pqc is absent from the digest input so existing run keys keep replaying`() {
        val mapper = ObjectMapper().findAndRegisterModules()
        assertThat(mapper.writeValueAsString(request())).doesNotContain("pqc")
        assertThat(validator.digest(request())).isNotEqualTo(validator.digest(request().copy(pqc = pqc())))
    }

    @Test
    fun `direct contract deserializes and validates as a run`() {
        val mapper = ObjectMapper().findAndRegisterModules().registerModule(com.fasterxml.jackson.module.kotlin.KotlinModule.Builder().build())
        val fixture = java.nio.file.Path.of("../../docs/contracts/integration-direct-run-v1.json")
        val body = mapper.readValue(java.nio.file.Files.readString(fixture), DirectIntegrationRunRequest::class.java)
        assertThat(com.secman.service.IntegrationDirectRunService.MODES).containsKey(body.mode)
        val run = IntegrationRunRequest(1, 1, body.runKey, body.status, body.completeCoverage, body.startedAt,
            body.completedAt, body.metadataJson, body.findings, body.inventory, body.pqc)
        assertThat(validator.validate(run, body.completedAt.plusSeconds(60)).request.pqc?.status).isEqualTo("CLASSICAL_ONLY")
    }
}

package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.dto.*
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import jakarta.inject.Singleton
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import javax.imageio.ImageIO

data class ValidatedIntegrationAttachment(val fileName: String, val contentType: String, val bytes: ByteArray, val decodedSize: Int = bytes.size)
data class ValidatedIntegrationRun(
    val request: IntegrationRunRequest, val digest: String, val findingsJson: String,
    val inventoryJson: String, val attachments: List<List<ValidatedIntegrationAttachment>>
)

object IntegrationLifecycle {
    fun resolvesAbsent(run: IntegrationRunRequest) = run.status == "SUCCESS" && run.completeCoverage
    fun isNewer(run: IntegrationRunRequest, lastScanAt: Instant?) = lastScanAt == null || run.completedAt > lastScanAt
}

@Singleton
class IntegrationRunValidator(private val mapper: ObjectMapper) {
    companion object {
        val STATUSES = setOf("SUCCESS", "PARTIAL", "FAILED", "SKIPPED")
        val SEVERITIES = setOf("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO")
        val SOURCES = setOf("GITHUB_AI", "SOURCE_CODE", "VISUAL", "WEB_SECURITY")
        /** What a scanner can be registered as: a finding source, or the Dependabot edge collector (it submits snapshots, not findings). */
        val SCANNER_KINDS = SOURCES + "DEPENDABOT_COLLECTOR"
        val COMPONENT_CATEGORIES = setOf("JAVASCRIPT_LIBRARY", "CSS_LIBRARY", "WEB_SERVER")
        val REACHABILITY = setOf("REACHABLE", "UNREACHABLE", "UNKNOWN")
        val EVIDENCE_TYPES = setOf("RESOURCE_URL", "HTTP_HEADER")
        val PQC_STATUSES = setOf("PQ_PREFERRED", "PQ_SUPPORTED", "CLASSICAL_ONLY", "NO_TLS13", "INCONCLUSIVE")
        private val GROUP_NAME = Regex("[A-Za-z0-9_]{1,64}")
        private val IPV4 = Regex("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}")
        private val IPV6_CHARS = Regex("[0-9A-Fa-f:.]{2,45}")
        /** Normalized (lower-case host, port defaulting to 443) key of a validated https endpoint, or null if invalid. */
        fun pqcEndpointOrNull(value: String): Pair<String, Int>? {
            if (value.isBlank() || value.length > 2048 || value.any(Char::isISOControl)) return null
            val uri = try { URI(value) } catch (_: Exception) { return null }
            val host = uri.host?.lowercase()
            val port = if (uri.port == -1) 443 else uri.port
            if (uri.scheme != "https" || host.isNullOrBlank() || host.length > 255 || uri.rawUserInfo != null ||
                uri.rawQuery != null || uri.rawFragment != null || port !in 1..65535) return null
            return host to port
        }
        const val MAX_FINDINGS = 500
        const val MAX_COMPONENTS = 500
        const val MAX_ATTACHMENTS_PER_FINDING = 10
        const val MAX_ATTACHMENT_BYTES = 1024 * 1024
        const val MAX_RUN_BYTES = 5 * MAX_ATTACHMENT_BYTES
    }

    fun validate(request: IntegrationRunRequest, now: Instant = Instant.now()): ValidatedIntegrationRun {
        check(request.scannerId > 0 && request.subjectId > 0, "Invalid scanner or subject")
        text(request.runKey, 128, true)
        check(request.runKey.matches(Regex("[A-Za-z0-9._:/-]+")), "Invalid run key")
        check(request.status in STATUSES, "Invalid status")
        check(request.startedAt >= Instant.parse("2000-01-01T00:00:00Z") &&
            request.startedAt <= request.completedAt && request.completedAt <= now.plusSeconds(300), "Invalid timestamps")
        check(request.findings.size <= MAX_FINDINGS, "At most $MAX_FINDINGS findings are allowed")
        check(request.findings.map { it.externalId }.toSet().size == request.findings.size, "Duplicate external IDs")
        text(request.metadataJson, 16000)
        check(parseJson(request.metadataJson).isObject, "metadataJson must be an object")
        var total = 0L
        val attachments = request.findings.map { finding ->
            validateFinding(finding)
            total += listOfNotNull(finding.description, finding.recommendation, finding.evidence).sumOf { it.toByteArray().size.toLong() }
            finding.attachments.map {
                val attachment = validateAttachment(it)
                total += maxOf(attachment.decodedSize, attachment.bytes.size)
                check(total <= MAX_RUN_BYTES, "Evidence exceeds 5 MiB")
                attachment
            }
        }
        total += request.inventory?.let(::validateInventory) ?: 0
        request.pqc?.let(::validatePqc)
        check(total <= MAX_RUN_BYTES, "Evidence exceeds 5 MiB")
        // Hash the fixed DTO representation, so HTTP and MCP retries share a digest.
        return ValidatedIntegrationRun(
            request,
            digest(request),
            mapper.writeValueAsString(request.findings.map { it.copy(attachments = emptyList()) }),
            mapper.writeValueAsString(request.inventory),
            attachments
        )
    }

    /** Replay digest over the fixed DTO representation; direct runs recompute it once the real IDs are known. */
    fun digest(request: IntegrationRunRequest): String =
        MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(request))
            .joinToString("") { "%02x".format(it) }

    private fun validatePqc(pqc: PqcObservationInput) {
        pqcEndpoint(pqc.endpoint)
        check(pqc.status in PQC_STATUSES, "Invalid PQC status")
        pqc.ip?.let { check(it.length <= 45 && (IPV4.matches(it) || validIpv6(it)), "Invalid PQC address") }
        listOf(pqc.pqGroup, pqc.preferredGroup).forEach { check(it == null || GROUP_NAME.matches(it), "Invalid PQC group") }
        listOf(pqc.certificateKey, pqc.certificateSignature).forEach {
            check(it == null || (it.length <= 100 && it.none(Char::isISOControl)), "Invalid PQC certificate field")
        }
        check(pqc.reason == null || pqc.reason.length <= 500, "PQC reason exceeds limit")
    }

    /** Literal-only parse: the character allowlist keeps InetAddress from ever resolving a hostname. */
    private fun validIpv6(value: String): Boolean = ':' in value && IPV6_CHARS.matches(value) &&
        try { java.net.InetAddress.getByName(value) is java.net.Inet6Address } catch (_: Exception) { false }

    private fun validateInventory(inventory: WebInventoryInput): Long {
        check(inventory.components.size <= MAX_COMPONENTS, "At most $MAX_COMPONENTS components are allowed")
        check(inventory.components.map { it.componentKey }.toSet().size == inventory.components.size,
            "Duplicate component keys")
        if (inventory.completeCoverage) {
            check(inventory.exposure?.reachability == "REACHABLE",
                "Complete inventory requires a reachable exposure observation")
        }
        inventory.exposure?.let { exposure ->
            inventoryUrl(exposure.configuredUrl, true)
            inventoryUrl(exposure.effectiveUrl)
            check(exposure.reachability in REACHABILITY, "Invalid reachability")
            check(exposure.httpStatus == null || exposure.httpStatus in 100..599, "Invalid HTTP status")
            check(exposure.redirectCount in 0..20, "Invalid redirect count")
            text(exposure.vantagePoint, 100, true)
            check(exposure.vantagePoint.matches(Regex("[A-Za-z0-9._:-]+")), "Invalid vantage point")
        }
        inventory.components.forEach { component ->
            text(component.componentKey, 128, true)
            check(component.componentKey.matches(Regex("[A-Za-z0-9._:-]+")), "Invalid component key")
            check(component.category in COMPONENT_CATEGORIES, "Invalid component category")
            text(component.name, 255, true)
            text(component.version, 100)
            check(component.confidence.isFinite() && component.confidence in 0.0..1.0,
                "Invalid component confidence")
            check(component.evidenceType in EVIDENCE_TYPES, "Invalid component evidence type")
            text(component.evidence, 512, true)
            inventoryUrl(component.sourceUrl)
        }
        return mapper.writeValueAsBytes(inventory).size.toLong()
    }

    private fun inventoryUrl(value: String?, required: Boolean = false) {
        text(value, 2048, required)
        if (value == null) return
        val uri = try { URI(value) } catch (_: Exception) { invalid("Invalid inventory URL") }
        check(uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null,
            "Invalid inventory URL")
    }

    private fun validateFinding(f: IntegrationFindingInput) {
        text(f.externalId, 200, true)
        check(f.severity in SEVERITIES, "Invalid severity")
        text(f.title, 500, true)
        listOf(f.description, f.recommendation, f.evidence).forEach { text(it, 16000) }
        text(f.filePath, 1024); text(f.lineRange, 100); text(f.engine, 100); text(f.model, 200)
        text(f.commitSha, 64)
        listOf(f.url, f.issueUrl, f.fixPrUrl).forEach { url ->
            text(url, 2048)
            if (url != null) {
                val uri = try { URI(url) } catch (_: Exception) { invalid("Invalid URL") }
                check(uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank() && uri.userInfo == null, "Invalid URL")
            }
        }
        check(f.confidence == null || (f.confidence.isFinite() && f.confidence in 0.0..1.0), "Invalid confidence")
        check(f.legacyIds.size <= 10 && f.legacyIds.toSet().size == f.legacyIds.size, "Invalid legacy IDs")
        f.legacyIds.forEach { text(it, 255, true) }
        check(f.attachments.size <= MAX_ATTACHMENTS_PER_FINDING, "At most $MAX_ATTACHMENTS_PER_FINDING attachments per finding")
    }

    private fun validateAttachment(input: IntegrationAttachmentInput): ValidatedIntegrationAttachment {
        text(input.fileName, 200, true)
        check(input.fileName.matches(Regex("[A-Za-z0-9][A-Za-z0-9._ -]*")) && !input.fileName.contains(".."), "Invalid file name")
        val extensions = mapOf("image/png" to setOf("png"), "image/jpeg" to setOf("jpg", "jpeg"),
            "text/plain" to setOf("txt"), "application/json" to setOf("json"))
        check(input.fileName.substringAfterLast('.').lowercase() in (extensions[input.contentType] ?: emptySet()), "Invalid attachment type")
        check(input.base64.length <= ((MAX_ATTACHMENT_BYTES + 2) / 3) * 4, "Attachment exceeds 1 MiB")
        val bytes = try { Base64.getDecoder().decode(input.base64) } catch (_: IllegalArgumentException) { invalid("Invalid base64") }
        check(bytes.isNotEmpty() && bytes.size <= MAX_ATTACHMENT_BYTES, "Invalid attachment size")
        val safeBytes = if (input.contentType.startsWith("image/")) sanitizeImage(bytes, input.contentType) else {
            val decoded = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) { invalid("Attachment must be UTF-8") }
            check(decoded.none { it == '\u0000' }, "Invalid text attachment")
            if (input.contentType == "application/json") parseJson(decoded)
            bytes
        }
        check(safeBytes.size <= MAX_ATTACHMENT_BYTES, "Attachment exceeds 1 MiB after normalization")
        return ValidatedIntegrationAttachment(input.fileName, input.contentType, safeBytes, bytes.size)
    }

    private fun sanitizeImage(bytes: ByteArray, contentType: String): ByteArray {
        try {
            ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { stream ->
                val readers = ImageIO.getImageReaders(stream)
                check(readers.hasNext(), "Invalid image")
                val reader = readers.next()
                try {
                    reader.input = stream
                    val format = reader.formatName.lowercase()
                    check(if (contentType == "image/png") format == "png" else format in setOf("jpeg", "jpg"), "Image type mismatch")
                    val width = reader.getWidth(0)
                    val height = reader.getHeight(0)
                    check(width in 1..8192 && height in 1..8192 && width.toLong() * height <= 16_000_000, "Image dimensions exceed limit")
                    val output = ByteArrayOutputStream()
                    check(ImageIO.write(reader.read(0), format, output), "Unsupported image")
                    return output.toByteArray()
                } finally { reader.dispose() }
            }
        } catch (e: HttpStatusException) { throw e
        } catch (_: Exception) { invalid("Invalid image") }
    }

    private fun pqcEndpoint(value: String): Pair<String, Int> = pqcEndpointOrNull(value) ?: invalid("Invalid PQC endpoint")

    private fun parseJson(value: String): com.fasterxml.jackson.databind.JsonNode = try {
        mapper.readerFor(com.fasterxml.jackson.databind.JsonNode::class.java)
            .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .readValue<com.fasterxml.jackson.databind.JsonNode>(value) ?: invalid("Invalid JSON")
    } catch (_: com.fasterxml.jackson.core.JsonProcessingException) { invalid("Invalid JSON") }

    private fun text(value: String?, max: Int, required: Boolean = false) {
        check(!required || !value.isNullOrBlank(), "Required text is missing")
        check(value == null || (value.length <= max && value.none { it == '\u0000' }), "Text exceeds limit or contains invalid characters")
    }
    private fun check(condition: Boolean, message: String) { if (!condition) invalid(message) }
    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)
}

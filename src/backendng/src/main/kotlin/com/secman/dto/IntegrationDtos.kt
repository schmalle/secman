package com.secman.dto

import com.fasterxml.jackson.annotation.JsonInclude
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant

@Serdeable data class IntegrationScannerRequest(val name: String, val source: String, val serviceUserId: Long, val staleAfterHours: Int = 24, val enabled: Boolean = true)
@Serdeable data class IntegrationScannerDto(val id: Long, val name: String, val source: String, val serviceUserId: Long, val staleAfterHours: Int, val enabled: Boolean)
@Serdeable data class IntegrationSubjectRequest(val assetId: Long? = null, val githubRepositoryId: Long? = null)
@Serdeable data class IntegrationRunRequest(
    val scannerId: Long, val subjectId: Long, val runKey: String, val status: String,
    val completeCoverage: Boolean, val startedAt: Instant, val completedAt: Instant,
    val metadataJson: String = "{}", val findings: List<IntegrationFindingInput> = emptyList(),
    val inventory: WebInventoryInput? = null,
    // Omitted from the digest input when null so pre-existing run keys keep replaying identically.
    @get:JsonInclude(JsonInclude.Include.NON_NULL) val pqc: PqcObservationInput? = null
)
@Serdeable data class PqcObservationInput(
    val endpoint: String, val status: String, val ip: String? = null, val tls13: Boolean? = null,
    val pqGroup: String? = null, val preferredGroup: String? = null, val draftKyber: Boolean? = null,
    val reason: String? = null, val certificateKey: String? = null, val certificateSignature: String? = null,
    val certificateQuantumVulnerable: Boolean? = null
)
@Serdeable data class DirectIntegrationRunRequest(
    val mode: String, val targetUrl: String, val awsAccountNumber: String? = null, val runKey: String,
    val status: String, val completeCoverage: Boolean, val startedAt: Instant, val completedAt: Instant,
    val metadataJson: String = "{}", val findings: List<IntegrationFindingInput> = emptyList(),
    val inventory: WebInventoryInput? = null, val pqc: PqcObservationInput? = null,
    val owner: String? = null
)
@Serdeable data class DirectIntegrationRunAck(
    val runId: Long, val scannerId: Long, val subjectId: Long, val assetId: Long, val assetCreated: Boolean,
    val status: String, val accepted: Int, val resolved: Int, val replayed: Boolean
)
@Serdeable data class PqcSummaryDto(
    val total: Long, val byStatus: Map<String, Long>, val quantumVulnerableCertificates: Long, val lastObservedAt: Instant?,
    val assetsByVerdict: Map<String, Long> = emptyMap()
)
@Serdeable data class PqcObservationDto(
    val id: Long, val assetId: Long, val assetName: String, val host: String, val port: Int, val status: String,
    val ip: String?, val tls13: Boolean?, val pqGroup: String?, val preferredGroup: String?, val draftKyber: Boolean?,
    val reason: String?, val certificateKey: String?, val certificateSignature: String?,
    val certificateQuantumVulnerable: Boolean?, val firstSeenAt: Instant, val observedAt: Instant
)
@Serdeable data class PqcObservationPage(
    val content: List<PqcObservationDto>, val page: Int, val size: Int, val totalElements: Long, val totalPages: Int
)
/** Per-asset readiness, worst first: the ordinal is the rank the queries compute. */
enum class PqcVerdict(val label: String) {
    NOT_READY("Not ready"), PARTIAL("Partly ready"), UNKNOWN("Unknown"), READY("Ready")
}
@Serdeable data class PqcAssetDto(
    val assetId: Long, val assetName: String, val owner: String?, val cloudAccountId: String?, val verdict: String,
    val endpointCount: Long, val affectedEndpointCount: Long, val lastObservedAt: Instant, val current: Boolean
)
@Serdeable data class PqcAssetPage(
    val content: List<PqcAssetDto>, val page: Int, val size: Int, val totalElements: Long, val totalPages: Int
)
/** Optional verdict and substring (asset name or owner) filters for the per-asset list. */
data class PqcAssetFilter(val verdict: String? = null, val search: String? = null)
@Serdeable data class PqcSendRequest(val dryRun: Boolean = true, val onlyEmail: String? = null, val force: Boolean = false)
@Serdeable data class PqcSendRecipient(val email: String, val assetCount: Int, val sent: Boolean, val failureReason: String?)
@Serdeable data class PqcSendResponse(
    val status: String, val dryRun: Boolean, val assetsConsidered: Int, val recipientsResolved: Int,
    val emailsSent: Int, val emailsFailed: Int, val unmappedAssets: List<String>, val recipients: List<PqcSendRecipient>
)
/** Optional status and substring filters for the PQC observation list. */
data class PqcObservationFilter(val status: String? = null, val search: String? = null)
@Serdeable data class IntegrationFindingInput(
    val externalId: String, val legacyIds: List<String> = emptyList(), val severity: String, val title: String,
    val description: String? = null, val recommendation: String? = null, val evidence: String? = null,
    val filePath: String? = null, val lineRange: String? = null, val url: String? = null,
    val confidence: Double? = null, val engine: String? = null, val model: String? = null,
    val commitSha: String? = null, val issueUrl: String? = null, val fixPrUrl: String? = null,
    val attachments: List<IntegrationAttachmentInput> = emptyList()
)
@Serdeable data class IntegrationAttachmentInput(val fileName: String, val contentType: String, val base64: String)
@Serdeable data class WebInventoryInput(
    val completeCoverage: Boolean = false,
    val exposure: WebExposureInput? = null,
    val components: List<WebComponentInput> = emptyList()
)
@Serdeable data class WebExposureInput(
    val configuredUrl: String, val effectiveUrl: String? = null, val reachability: String,
    val httpStatus: Int? = null, val redirectCount: Int = 0, val vantagePoint: String
)
@Serdeable data class WebComponentInput(
    val componentKey: String, val category: String, val name: String, val version: String? = null,
    val confidence: Double, val evidenceType: String, val evidence: String, val sourceUrl: String? = null
)
@Serdeable data class IntegrationRunAck(val id: Long, val scannerId: Long, val subjectId: Long, val status: String, val accepted: Int, val resolved: Int, val replayed: Boolean)
/** `page` repeats `number` so integration pages share the field name the PQC pages already use. */
@Serdeable data class IntegrationPage<T>(val content: List<T>, val totalElements: Long, val totalPages: Int, val number: Int, val size: Int, val page: Int = number)
/** Informative limits so clients can refuse a request early; the server still enforces every one of them. */
@Serdeable data class IntegrationCapabilitiesDto(
    val contractVersion: Int, val maxFindingsPerRun: Int, val maxComponentsPerRun: Int, val maxAttachmentsPerFinding: Int,
    val maxAttachmentBytes: Int, val maxEvidenceBytesPerRun: Int, val maxPageSize: Int,
    val sources: List<String>, val directModes: List<String>
)
@Serdeable data class IntegrationSummaryDto(val scanners: Long, val totalSubjects: Long, val healthySubjects: Long, val failedSubjects: Long, val unscannedSubjects: Long, val staleSubjects: Long, val openFindings: Long)
@Serdeable data class IntegrationSubjectDto(
    val id: Long, val scannerId: Long, val assetId: Long, val githubRepositoryId: Long?,
    val name: String, val uri: String?, val owner: String, val githubInstance: String?, val githubRepoId: Long?,
    val lastStatus: String?, val lastScanAt: Instant?, val lastSuccessfulScanAt: Instant?, val stale: Boolean, val openFindings: Long,
    val cloudAccountId: String? = null
)
@Serdeable data class IntegrationRunDto(
    val id: Long, val scannerId: Long, val subjectId: Long, val scannerName: String, val subjectName: String,
    val status: String, val completeCoverage: Boolean, val startedAt: Instant, val completedAt: Instant,
    val accepted: Int, val resolved: Int, val metadataJson: String
)
@Serdeable data class IntegrationAttachmentDto(val id: Long, val fileName: String, val contentType: String)
@Serdeable data class IntegrationRunAttachmentDto(val id: Long, val findingId: Long, val fileName: String, val contentType: String)
@Serdeable data class IntegrationRunDetailDto(
    val run: IntegrationRunDto, val findings: List<IntegrationFindingInput>,
    val attachments: List<IntegrationRunAttachmentDto>, val inventory: WebInventoryInput? = null
)
@Serdeable data class IntegrationFindingDto(
    val id: Long, val scannerId: Long, val scannerName: String, val source: String, val subjectId: Long,
    val subjectName: String, val assetId: Long, val githubRepositoryId: Long?, val owner: String,
    val externalId: String, val severity: String, val state: String, val title: String,
    val description: String?, val recommendation: String?, val evidence: String?, val filePath: String?,
    val lineRange: String?, val url: String?, val confidence: Double?, val engine: String?, val model: String?,
    val commitSha: String?, val issueUrl: String?, val fixPrUrl: String?, val firstSeenAt: Instant,
    val lastSeenAt: Instant, val resolvedAt: Instant?, val vulnerabilityId: Long?, val excepted: Boolean,
    val attachments: List<IntegrationAttachmentDto>
)
data class IntegrationFindingFilter(
    val scannerId: Long? = null, val subjectId: Long? = null, val githubRepositoryId: Long? = null,
    val source: String? = null, val owner: String? = null, val severity: String? = null,
    val state: String? = null, val search: String? = null,
    val includeHistorical: Boolean = false
)
@Serdeable data class WebExposureSummaryDto(
    val configuredAssets: Long, val scannedAssets: Long, val reachableAssets: Long,
    val unreachableAssets: Long, val unknownAssets: Long, val activeComponents: Long,
    val javascriptLibraries: Long, val cssLibraries: Long, val webServers: Long,
    val lastObservedAt: Instant?
)
@Serdeable data class WebExposureDto(
    val id: Long, val subjectId: Long, val assetId: Long, val assetName: String, val owner: String,
    val configuredUrl: String, val effectiveUrl: String?, val reachability: String,
    val httpStatus: Int?, val redirectCount: Int, val vantagePoint: String, val observedAt: Instant
)
@Serdeable data class WebComponentDto(
    val id: Long, val subjectId: Long, val assetId: Long, val assetName: String, val owner: String,
    val componentKey: String, val category: String, val name: String, val version: String?,
    val confidence: Double, val evidenceType: String, val evidence: String, val sourceUrl: String?,
    val state: String, val firstSeenAt: Instant, val lastSeenAt: Instant, val resolvedAt: Instant?
)
data class WebExposureFilter(val reachability: String? = null)
data class WebComponentFilter(
    val category: String? = null, val state: String? = "OPEN", val search: String? = null
)

/** One personal-data trace location; names a rule and category, never source text. */
@Serdeable data class PrivacyTraceLocation(
    val file: String, val line: Int? = null, val rule: String, val category: String, val severity: String
)
/** Counts only; category values are file counts. */
@Serdeable data class PrivacyInventorySummary(
    val traces: Int, val categories: Map<String, Int> = emptyMap(), val specialCategories: Boolean = false,
    val lifecycleEvidence: Boolean = false, val dataInRepository: Boolean = false
)
/**
 * Request to mail a source scanner's personal-data inventory to the privacy contacts named on its
 * command line; `tables` are SQL/ORM table names that suggest records about people.
 */
@Serdeable data class IntegrationPrivacyNotificationRequest(
    val scannerId: Long, val subjectId: Long, val recipients: List<String>,
    val revision: String? = null, val scanStatus: String? = null,
    val inventory: PrivacyInventorySummary, val locations: List<PrivacyTraceLocation> = emptyList(),
    val tables: List<String> = emptyList()
)
@Serdeable data class IntegrationPrivacyNotificationAck(val scannerId: Long, val subjectId: Long, val delivered: Int, val failed: Int)

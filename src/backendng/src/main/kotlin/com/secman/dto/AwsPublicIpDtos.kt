package com.secman.dto

import com.fasterxml.jackson.annotation.JsonInclude
import io.micronaut.serde.annotation.Serdeable

/** [line] is the CSV line (header = 1), null for an issue of the whole file. */
@Serdeable @JsonInclude(JsonInclude.Include.ALWAYS) data class AwsIpIssue(val level: String, val line: Long?, val field: String, val message: String, val value: String)

@Serdeable @JsonInclude(JsonInclude.Include.ALWAYS) data class AwsIpCounts(
    val created: Int, val updated: Int, val unchanged: Int, val reactivated: Int, val moved: Int, val retired: Int,
    val conflicts: Int, val rejected: Int, val skippedOlder: Int, val notScannable: Int, val warnings: Int
)

@Serdeable @JsonInclude(JsonInclude.Include.ALWAYS) data class AwsIpChangeDto(
    val action: String, val ip: String, val accountId: String, val previousAccountId: String?, val owner: String?,
    val label: String?, val scannable: Boolean
)

@Serdeable @JsonInclude(JsonInclude.Include.ALWAYS) data class AwsIpImportResult(
    val dryRun: Boolean, val applied: Boolean, val blocked: Boolean, val blockReason: String?,
    val rows: Int, val accounts: Int, val addresses: Int, val counts: AwsIpCounts,
    val changes: List<AwsIpChangeDto>, val changesTotal: Int, val issues: List<AwsIpIssue>, val issuesTotal: Int
)

/** Timestamps are ISO-8601 text, so every serializer in front of this can write them. */
@Serdeable @JsonInclude(JsonInclude.Include.ALWAYS) data class AwsPublicIpDto(
    val id: Long, val assetId: Long, val ip: String, val accountId: String, val label: String?, val scannable: Boolean,
    val owner: String?, val sourceObservedAt: String, val firstImportedAt: String, val lastImportedAt: String,
    val retiredAt: String?, val scanState: String?, val lastScanAt: String?, val pqcVerdict: String?,
    val serverAssetId: Long?, val serverName: String?,
    val assetCurrent: Boolean, val serverCurrent: Boolean
)

@Serdeable @JsonInclude(JsonInclude.Include.ALWAYS) data class AwsIpRegisterCounts(val active: Long, val scannable: Long, val notScannable: Long, val retired: Long)

@Serdeable @JsonInclude(JsonInclude.Include.ALWAYS) data class AwsPublicIpPage(
    val content: List<AwsPublicIpDto>, val page: Int, val size: Int, val totalElements: Long, val totalPages: Int,
    val counts: AwsIpRegisterCounts
)

/** List filters as the client sent them; validated by the read service. */
data class AwsPublicIpFilter(
    val state: String? = null, val accountId: String? = null, val scannable: Boolean? = null, val search: String? = null
)

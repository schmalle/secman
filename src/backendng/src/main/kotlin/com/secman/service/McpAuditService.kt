package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.*
import com.secman.repository.McpAuditLogRepository
import com.secman.dto.mcp.CleanupResult
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import org.slf4j.LoggerFactory

/**
 * Service for comprehensive MCP audit logging and security monitoring.
 *
 * Provides centralized audit logging, security event analysis, compliance reporting,
 * and real-time monitoring capabilities for all MCP operations.
 */
@Singleton
class McpAuditService(
    @Inject private val auditLogRepository: McpAuditLogRepository
) {
    private val logger = LoggerFactory.getLogger(McpAuditService::class.java)

    /**
     * Log a tool call execution with comprehensive details.
     *
     * @param delegatedUserEmail Email of the user on whose behalf the request was made
     * @param delegatedUserId ID of the delegated user
     */
    fun logToolCall(
        apiKeyId: Long,
        userId: Long,
        sessionId: String,
        toolName: String,
        operation: McpOperation,
        arguments: Map<String, Any>,
        success: Boolean,
        durationMs: Long? = null,
        errorCode: String? = null,
        errorMessage: String? = null,
        requestId: String? = null,
        requestSize: Long? = null,
        responseSize: Long? = null,
        resultSize: Int? = null,
        cacheHit: Boolean? = null,
        delegatedUserEmail: String? = null,
        delegatedUserId: Long? = null
    ): CompletableFuture<Void> {
        return CompletableFuture.runAsync {
            try {
                val contextData = McpAuditLog.createToolCallContext(
                    arguments = auditableArguments(arguments),
                    resultSize = resultSize,
                    cacheHit = cacheHit
                )

                val auditLog = McpAuditLog(
                    eventType = McpEventType.TOOL_CALL,
                    apiKeyId = apiKeyId,
                    userId = userId,
                    sessionId = sessionId,
                    operation = operation,
                    toolName = toolName,
                    success = success,
                    errorCode = errorCode,
                    errorMessage = errorMessage,
                    contextData = contextData,
                    requestId = requestId,
                    durationMs = durationMs,
                    requestSizeBytes = requestSize,
                    responseSizeBytes = responseSize,
                    severity = if (success) AuditSeverity.INFO else AuditSeverity.ERROR,
                    delegatedUserEmail = delegatedUserEmail,
                    delegatedUserId = delegatedUserId
                )

                auditLogRepository.save(auditLog)

                if (!success) {
                    logger.warn(
                        "Tool call failed: toolName={}, error={}, sessionId={}, delegatedUser={}",
                        toolName, errorCode, sessionId, delegatedUserEmail
                    )
                }

            } catch (e: Exception) {
                logger.error("Failed to log tool call audit: toolName={}, sessionId={}", toolName, sessionId, e)
            }
        }
    }

    /**
     * Log authentication events (success/failure).
     */
    fun logAuthenticationEvent(
        eventType: McpEventType,
        apiKeyId: Long?,
        userId: Long?,
        sessionId: String? = null,
        success: Boolean,
        errorCode: String? = null,
        errorMessage: String? = null,
        clientIp: String? = null,
        userAgent: String? = null,
        requestId: String? = null
    ): CompletableFuture<Void> {
        return CompletableFuture.runAsync {
            try {
                val auditLog = if (success && apiKeyId != null && userId != null) {
                    McpAuditLog.createAuthSuccess(
                        apiKeyId = apiKeyId,
                        userId = userId,
                        sessionId = sessionId,
                        clientIp = clientIp,
                        userAgent = userAgent,
                        requestId = requestId
                    )
                } else {
                    McpAuditLog.createAuthFailure(
                        apiKeyId = apiKeyId,
                        errorCode = errorCode ?: "UNKNOWN_ERROR",
                        errorMessage = errorMessage ?: "Authentication failed",
                        clientIp = clientIp,
                        userAgent = userAgent,
                        requestId = requestId
                    )
                }

                auditLogRepository.save(auditLog)

                if (!success) {
                    logger.warn(
                        "Authentication failed: errorCode={}, clientIp={}, apiKeyId={}",
                        errorCode, clientIp, apiKeyId
                    )
                }

            } catch (e: Exception) {
                logger.error("Failed to log authentication event: eventType={}, success={}", eventType, success, e)
            }
        }
    }

    /**
     * Log session lifecycle events.
     */
    fun logSessionEvent(
        eventType: McpEventType,
        sessionId: String,
        apiKeyId: Long,
        userId: Long,
        success: Boolean,
        errorCode: String? = null,
        errorMessage: String? = null,
        contextData: String? = null
    ): CompletableFuture<Void> {
        return CompletableFuture.runAsync {
            try {
                val auditLog = McpAuditLog.createSessionEvent(
                    eventType = eventType,
                    sessionId = sessionId,
                    apiKeyId = apiKeyId,
                    userId = userId,
                    success = success,
                    errorCode = errorCode,
                    errorMessage = errorMessage,
                    contextData = contextData
                )

                auditLogRepository.save(auditLog)

                logger.debug("Session event logged: eventType={}, sessionId={}, success={}", eventType, sessionId, success)

            } catch (e: Exception) {
                logger.error("Failed to log session event: eventType={}, sessionId={}", eventType, sessionId, e)
            }
        }
    }

    /**
     * Clean up old audit logs based on retention policy.
     */
    fun cleanupOldAuditLogs(retentionDays: Int = 90): CleanupResult {
        val startTime = System.currentTimeMillis()

        try {
            val cutoffDate = LocalDateTime.now().minusDays(retentionDays.toLong())
            val countBefore = auditLogRepository.countOlderThan(cutoffDate)

            if (countBefore == 0L) {
                return CleanupResult(
                    success = true,
                    cleanedUpCount = 0,
                    durationMs = System.currentTimeMillis() - startTime,
                    message = "No old audit logs to clean up"
                )
            }

            val deletedCount = auditLogRepository.deleteOlderThan(cutoffDate)
            val duration = System.currentTimeMillis() - startTime

            logger.info("Cleaned up {} audit log entries older than {} days in {}ms",
                       deletedCount, retentionDays, duration)

            return CleanupResult(
                success = true,
                cleanedUpCount = deletedCount,
                durationMs = duration,
                message = "Cleaned up $deletedCount audit log entries"
            )

        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startTime
            logger.error("Audit log cleanup failed after {}ms", duration, e)

            return CleanupResult(
                success = false,
                cleanedUpCount = 0,
                durationMs = duration,
                message = "Cleanup failed: ${e.message}"
            )
        }
    }

    internal companion object {
        /** File content, table names, file locations and privacy contacts never enter the audit log. */
        private val WITHHELD = setOf("base64", "locations", "tables", "recipients", "csv")
        private const val MAX_ARGUMENT_CHARS = 1500

        /** Arguments without withheld values; only their names when still too long for the audit column. */
        internal fun auditableArguments(arguments: Map<String, Any>): Map<String, Any> {
            val safe = arguments.mapValues { (key, value) -> withhold(key, value) ?: "null" }
            return if (ObjectMapper().writeValueAsString(safe).length <= MAX_ARGUMENT_CHARS) safe
            else mapOf("argumentNames" to arguments.keys.map { it.take(40) }.take(30))
        }

        private fun withhold(key: Any?, value: Any?): Any? = when {
            key in WITHHELD -> "[withheld]"
            value is Map<*, *> -> value.mapValues { withhold(it.key, it.value) }
            value is List<*> -> value.map { withhold(null, it) }
            else -> value
        }
    }
}

// Data classes for audit service responses

data class SecurityEventSummary(
    val totalEvents: Int,
    val highRiskEvents: Int,
    val eventsByType: Map<McpEventType, Int>,
    val topSourceIps: Map<String, Int>,
    val timeRange: Pair<LocalDateTime, LocalDateTime>,
    val events: List<McpAuditLog>
)

data class ComplianceReport(
    val reportPeriod: Pair<LocalDateTime, LocalDateTime>,
    val generatedAt: LocalDateTime,
    val totalEvents: Long,
    val securityEventCount: Long,
    val userActivitySummaries: List<UserActivitySummary>,
    val apiKeyUsageSummaries: List<ApiKeyUsageSummary>,
    val toolUsageSummaries: List<ToolUsageSummary>,
    val performanceMetrics: List<PerformanceMetric>
)

data class UserActivitySummary(
    val userId: Long,
    val totalEvents: Long,
    val successRate: Double,
    val lastActivity: LocalDateTime
)

data class ApiKeyUsageSummary(
    val apiKeyId: Long,
    val eventCount: Long,
    val successRate: Double,
    val lastUsed: LocalDateTime
)

data class ToolUsageSummary(
    val toolName: String,
    val callCount: Long,
    val successRate: Double,
    val avgDuration: Long?
)

data class PerformanceMetric(
    val operation: McpOperation,
    val operationCount: Long,
    val avgDuration: Long,
    val minDuration: Long,
    val maxDuration: Long
)

data class UserBehaviorAnalysis(
    val userId: Long,
    val analysisPeriod: Pair<LocalDateTime, LocalDateTime>,
    val totalEvents: Long,
    val successfulEvents: Long,
    val failedEvents: Long,
    val successRate: Double,
    val topTools: Map<String, Int>,
    val hourlyActivityPattern: Map<Int, Int>,
    val averageSessionDurationMinutes: Long?,
    val anomalies: List<String>
)

data class PerformanceOverview(
    val analysisHours: Int,
    val totalSlowOperations: Long,
    val operationMetrics: List<PerformanceMetric>,
    val hourlyTrends: List<HourlyPerformanceData>,
    val worstPerformingOperations: List<PerformanceMetric>
)

data class HourlyPerformanceData(
    val hour: Int,
    val avgDuration: Long,
    val operationCount: Long
)
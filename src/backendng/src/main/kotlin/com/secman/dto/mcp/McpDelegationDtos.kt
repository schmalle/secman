package com.secman.dto.mcp

import com.secman.domain.McpPermission
import com.secman.domain.User
import io.micronaut.serde.annotation.Serdeable
import java.time.LocalDateTime

/**
 * DTOs for MCP User Delegation feature.
 */

/**
 * Result of a delegation validation attempt.
 */
@Serdeable
data class DelegationValidationResult(
    val success: Boolean,
    val user: User? = null,
    val effectivePermissions: Set<McpPermission> = emptySet(),
    val errorCode: String? = null,
    val errorMessage: String? = null
) {
    companion object {
        fun success(user: User, permissions: Set<McpPermission>): DelegationValidationResult {
            return DelegationValidationResult(
                success = true,
                user = user,
                effectivePermissions = permissions
            )
        }

        fun failure(errorCode: String, errorMessage: String): DelegationValidationResult {
            return DelegationValidationResult(
                success = false,
                errorCode = errorCode,
                errorMessage = errorMessage
            )
        }
    }
}

/**
 * Record of a delegation failure for threshold tracking.
 */
@Serdeable
data class DelegationFailureRecord(
    val apiKeyId: Long,
    val timestamp: LocalDateTime,
    val email: String,
    val reason: String
)

/**
 * Delegation error codes for consistent error responses.
 */
object DelegationErrorCodes {
    /** Delegation is not enabled for this API key */
    const val DELEGATION_NOT_ENABLED = "DELEGATION_NOT_ENABLED"

    /** Email domain is not in the allowed list for this API key */
    const val DELEGATION_DOMAIN_REJECTED = "DELEGATION_DOMAIN_REJECTED"

    /** User with the specified email was not found */
    const val DELEGATION_USER_NOT_FOUND = "DELEGATION_USER_NOT_FOUND"

    /** User account is disabled or inactive */
    const val DELEGATION_USER_INACTIVE = "DELEGATION_USER_INACTIVE"

    /** Email format is invalid */
    const val DELEGATION_INVALID_EMAIL = "DELEGATION_INVALID_EMAIL"

    /** General delegation failure */
    const val DELEGATION_FAILED = "DELEGATION_FAILED"

    /** X-MCP-User-Email header is required but was not provided */
    const val DELEGATION_HEADER_REQUIRED = "DELEGATION_HEADER_REQUIRED"
}

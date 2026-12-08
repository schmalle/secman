package com.secman.controller

import com.secman.domain.ApplicationRegister
import com.secman.domain.Asset
import com.secman.domain.Risk
import com.secman.domain.User
import com.secman.repository.ApplicationRegisterRepository
import com.secman.repository.AssetRepository
import com.secman.repository.RiskRepository
import com.secman.repository.UserRepository
import com.secman.service.AssetFilterService
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.*
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable
import io.micronaut.transaction.annotation.Transactional
import jakarta.persistence.EntityManager
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import org.slf4j.LoggerFactory
import java.time.LocalDate

@Controller("/api/risks")
@Secured("ADMIN", "RISK", "SECCHAMPION")
@ExecuteOn(TaskExecutors.BLOCKING)
open class RiskController(
    private val riskRepository: RiskRepository,
    private val assetRepository: AssetRepository,
    private val userRepository: UserRepository,
    private val entityManager: EntityManager,
    private val assetFilterService: AssetFilterService,
    private val applicationRepository: ApplicationRegisterRepository
) {
    
    private val log = LoggerFactory.getLogger(RiskController::class.java)

    private companion object {
        val EMAIL = Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")
    }

    @Serdeable
    data class CreateRiskRequest(
        @NotBlank val name: String,
        @Nullable val description: String? = null,
        @Min(1) @Max(5) @Nullable val likelihood: Int? = 1,
        @Min(1) @Max(5) @Nullable val impact: Int? = 1,
        @Nullable val status: String? = "OPEN",
        @Nullable val severity: String? = null,
        @Nullable val deadline: LocalDate? = null,
        @Nullable val ownerId: Long? = null,
        @Nullable val assetId: Long? = null,
        @Nullable val subject: String? = null,
        @Nullable val applicationId: Long? = null,
        @Nullable val ownerEmail: String? = null
    )

    @Serdeable
    data class UpdateRiskRequest(
        @Nullable val name: String? = null,
        @Nullable val description: String? = null,
        @Min(1) @Max(5) @Nullable val likelihood: Int? = null,
        @Min(1) @Max(5) @Nullable val impact: Int? = null,
        @Nullable val status: String? = null,
        @Nullable val severity: String? = null,
        @Nullable val deadline: LocalDate? = null,
        @Nullable val ownerId: Long? = null,
        @Nullable val assetId: Long? = null,
        @Nullable val subject: String? = null,
        @Nullable val applicationId: Long? = null,
        @Nullable val ownerEmail: String? = null
    )

    /** One entry of the owner list: no email or role leaves the user directory. */
    @Serdeable
    data class OwnerOption(val id: Long, val username: String)

    /** A subject or owner the request may not set; answered with 400 and this message. */
    private class InvalidRisk(message: String) : RuntimeException(message)

    private data class Subject(val asset: Asset?, val application: ApplicationRegister?)

    private data class Owner(val user: User?, val email: String?)

    /**
     * Exactly one subject: an accessible asset, a registered application, or the ISMS itself.
     * Null when the request does not name one. ISMS has to be asked for, so a forgotten id
     * never turns into an ISMS risk.
     */
    private fun subjectOf(subject: String?, assetId: Long?, applicationId: Long?, authentication: Authentication): Subject? =
        when (subject ?: assetId?.let { "ASSET" } ?: applicationId?.let { "APPLICATION" }) {
            null -> null
            "ISMS" -> Subject(null, null)
            "APPLICATION" -> Subject(
                null,
                applicationId?.let { applicationRepository.findById(it).orElse(null) } ?: throw InvalidRisk("Application not found")
            )
            // SECURITY (A01): assetId is caller-supplied and must be resolved through the
            // unified asset-access boundary — otherwise a RISK-role user could link a risk
            // to an arbitrary asset ID and read its details back via GET /api/risks/{id}.
            "ASSET" -> Subject(
                assetId?.takeIf { assetFilterService.canAccessAsset(it, authentication) }
                    ?.let { assetRepository.findById(it).orElse(null) } ?: throw InvalidRisk("Asset not found"),
                null
            )
            else -> throw InvalidRisk("Choose an asset, an application or ISMS")
        }

    /** Null when the request does not touch the owner; an empty email removes it. */
    private fun ownerOf(ownerId: Long?, ownerEmail: String?): Owner? {
        if (ownerId == null && ownerEmail == null) return null
        val email = ownerEmail?.trim().orEmpty()
        if (ownerId != null) {
            if (email.isNotEmpty()) throw InvalidRisk("Give either an owner or an owner email")
            return Owner(userRepository.findById(ownerId).orElse(null) ?: throw InvalidRisk("Owner not found"), null)
        }
        if (email.isNotEmpty() && (email.length > 255 || !EMAIL.matches(email))) throw InvalidRisk("Owner email is not valid")
        return Owner(null, email.ifEmpty { null })
    }

    @Get("/owners")
    open fun owners(): List<OwnerOption> =
        userRepository.findAssignableUsers().map { OwnerOption(it[0] as Long, it[1] as String) }

    @Serdeable
    data class ErrorResponse(
        val error: String,
        val message: String
    )

    @Get
    @Transactional(readOnly = true)
    open fun listRisks(authentication: Authentication): HttpResponse<List<Risk>> {
        return try {
            log.debug("Fetching all risks for user: {}", authentication.name)

            val risks = entityManager.createQuery(
                """
                SELECT DISTINCT r FROM Risk r
                LEFT JOIN FETCH r.owner
                LEFT JOIN FETCH r.application
                LEFT JOIN FETCH r.asset a
                LEFT JOIN FETCH a.ipAddresses
                ORDER BY r.riskLevel DESC, r.createdAt DESC
                """,
                Risk::class.java
            ).resultList

            // SECURITY (A01): RISK is not a universal-asset-access role (Unified Asset
            // Access grants that only to ADMIN/SECCHAMPION). A risk linked to an asset
            // outside the caller's workgroup/ownership must not disclose that asset's
            // name/ip/type/owner. Risks with no linked asset carry no asset detail and
            // stay visible to any RISK-role caller.
            val accessibleAssetIds = assetFilterService.getAccessibleAssetIds(authentication)
            val visibleRisks = risks.filter { risk ->
                val assetId = risk.asset?.id
                assetId == null || accessibleAssetIds.contains(assetId)
            }

            log.debug("Found {} risks ({} visible) for user {}", risks.size, visibleRisks.size, authentication.name)
            HttpResponse.ok(visibleRisks)
        } catch (e: Exception) {
            log.error("Error fetching risks", e)
            HttpResponse.serverError<List<Risk>>()
        }
    }

    @Get("/{id}")
    @Transactional(readOnly = true)
    open fun getRisk(id: Long, authentication: Authentication): HttpResponse<*> {
        return try {
            log.debug("Fetching risk with id: {}", id)

            val risk = entityManager.createQuery(
                """
                SELECT r FROM Risk r
                LEFT JOIN FETCH r.owner
                LEFT JOIN FETCH r.application
                LEFT JOIN FETCH r.asset a
                LEFT JOIN FETCH a.ipAddresses
                WHERE r.id = :id
                """,
                Risk::class.java
            ).setParameter("id", id).resultList.firstOrNull()

            if (risk == null) {
                log.debug("Risk not found with id: {}", id)
                return HttpResponse.notFound(ErrorResponse("NOT_FOUND", "Risk not found"))
            }

            // SECURITY (A01): see listRisks() — a risk linked to an inaccessible asset
            // must not be readable by id either.
            val assetId = risk.asset?.id
            if (assetId != null && !assetFilterService.canAccessAsset(assetId, authentication)) {
                log.warn("User {} denied access to risk {} (linked asset {} not accessible)", authentication.name, id, assetId)
                return HttpResponse.notFound(ErrorResponse("NOT_FOUND", "Risk not found"))
            }

            log.debug("Found risk: {}", risk.name)
            HttpResponse.ok(risk)
        } catch (e: Exception) {
            log.error("Error fetching risk with id: {}", id, e)
            HttpResponse.serverError<Any>()
        }
    }

    @Get("/asset/{assetId}")
    @Transactional(readOnly = true)
    open fun getRisksByAsset(assetId: Long, authentication: Authentication): HttpResponse<*> {
        return try {
            log.debug("Fetching risks for asset: {}", assetId)

            // SECURITY (A01): assetId is caller-supplied; resolve it through the unified
            // access boundary before returning anything scoped to it.
            if (!assetFilterService.canAccessAsset(assetId, authentication)) {
                log.warn("User {} denied access to risks for asset {}", authentication.name, assetId)
                return HttpResponse.notFound(ErrorResponse("NOT_FOUND", "Asset not found"))
            }

            val risks = riskRepository.findByAssetId(assetId)

            // Force loading of related entities
            risks.forEach { risk ->
                risk.owner?.username // Force loading
                risk.asset?.name // Force loading
                risk.asset?.ipAddresses?.size
            }

            log.debug("Found {} risks for asset {}", risks.size, assetId)
            HttpResponse.ok(risks)
        } catch (e: Exception) {
            log.error("Error fetching risks for asset: {}", assetId, e)
            HttpResponse.serverError<Any>()
        }
    }

    @Post
    @Transactional
    open fun createRisk(@Valid @Body request: CreateRiskRequest, authentication: Authentication): HttpResponse<*> {
        return try {
            log.debug("Creating risk with name: {}", request.name)

            val trimmedName = request.name.trim()

            if (trimmedName.isBlank()) {
                return HttpResponse.badRequest(ErrorResponse("VALIDATION_ERROR", "Name cannot be empty"))
            }

            val subject = subjectOf(request.subject, request.assetId, request.applicationId, authentication)
                ?: throw InvalidRisk("Choose an asset, an application or ISMS")
            val owner = ownerOf(request.ownerId, request.ownerEmail)

            // Create risk
            val risk = Risk(
                name = trimmedName,
                description = request.description?.trim()?.takeIf { it.isNotBlank() },
                likelihood = request.likelihood ?: 1,
                impact = request.impact ?: 1,
                status = request.status ?: "OPEN",
                severity = request.severity?.trim()?.takeIf { it.isNotBlank() },
                deadline = request.deadline,
                owner = owner?.user,
                ownerEmail = owner?.email,
                asset = subject.asset,
                application = subject.application
            )
            
            val savedRisk = riskRepository.save(risk)
            
            // Force loading of related entities for response
            entityManager.refresh(savedRisk)
            savedRisk.owner?.username
            savedRisk.asset?.name
            savedRisk.asset?.ipAddresses?.size // serialized with the reply, after the session closes
            
            log.info("Created risk: {} with id: {} and risk level: {}", 
                savedRisk.name, savedRisk.id, savedRisk.getRiskLevelText())
            HttpResponse.status<Risk>(HttpStatus.CREATED).body(savedRisk)
        } catch (e: InvalidRisk) {
            HttpResponse.badRequest(ErrorResponse("VALIDATION_ERROR", e.message!!))
        } catch (e: Exception) {
            log.error("Error creating risk", e)
            HttpResponse.serverError<Any>()
        }
    }

    @Put("/{id}")
    @Transactional
    open fun updateRisk(id: Long, @Valid @Body request: UpdateRiskRequest, authentication: Authentication): HttpResponse<*> {
        return try {
            log.debug("Updating risk with id: {}", id)

            val risk = riskRepository.findById(id).orElse(null)
                ?: return HttpResponse.notFound(ErrorResponse("NOT_FOUND", "Risk not found"))

            // SECURITY (A01): same unified-access check as getRisk() — a risk already
            // linked to an asset outside the caller's access must not be readable/writable
            // via update either.
            val currentAssetId = risk.asset?.id
            if (currentAssetId != null && !assetFilterService.canAccessAsset(currentAssetId, authentication)) {
                log.warn("User {} denied update of risk {} (linked asset {} not accessible)", authentication.name, id, currentAssetId)
                return HttpResponse.notFound(ErrorResponse("NOT_FOUND", "Risk not found"))
            }

            // Resolved before any change: the entity is managed, so a late refusal would still be flushed.
            val subject = subjectOf(request.subject, request.assetId, request.applicationId, authentication)
            val owner = ownerOf(request.ownerId, request.ownerEmail)

            // Update name if provided
            request.name?.let { newName ->
                val trimmedName = newName.trim()
                if (trimmedName.isBlank()) {
                    return HttpResponse.badRequest(ErrorResponse("VALIDATION_ERROR", "Name cannot be empty"))
                }
                risk.name = trimmedName
            }
            
            // Update other fields if provided
            request.description?.let { risk.description = it.trim().takeIf { it.isNotBlank() } }
            request.likelihood?.let { risk.likelihood = it }
            request.impact?.let { risk.impact = it }
            request.status?.let { risk.status = it }
            request.severity?.let { risk.severity = it.trim().takeIf { it.isNotBlank() } }
            request.deadline?.let { risk.deadline = it }
            
            owner?.let {
                risk.owner = it.user
                risk.ownerEmail = it.email
            }
            subject?.let {
                risk.asset = it.asset
                risk.application = it.application
            }

            val updatedRisk = riskRepository.update(risk)
            
            // Write first: refresh() reloads the row and would otherwise discard the pending changes.
            entityManager.flush()
            entityManager.refresh(updatedRisk)
            updatedRisk.owner?.username
            updatedRisk.asset?.name
            updatedRisk.asset?.ipAddresses?.size // serialized with the reply, after the session closes
            
            log.info("Updated risk: {} with id: {} and risk level: {}", 
                updatedRisk.name, updatedRisk.id, updatedRisk.getRiskLevelText())
            HttpResponse.ok(updatedRisk)
        } catch (e: InvalidRisk) {
            HttpResponse.badRequest(ErrorResponse("VALIDATION_ERROR", e.message!!))
        } catch (e: Exception) {
            log.error("Error updating risk with id: {}", id, e)
            HttpResponse.serverError<Any>()
        }
    }

    @Delete("/{id}")
    @Transactional
    open fun deleteRisk(id: Long, authentication: Authentication): HttpResponse<*> {
        return try {
            log.debug("Deleting risk with id: {}", id)

            val risk = riskRepository.findById(id).orElse(null)
                ?: return HttpResponse.notFound(ErrorResponse("NOT_FOUND", "Risk not found"))

            // SECURITY (A01): same unified-access check as getRisk()/updateRisk().
            val assetId = risk.asset?.id
            if (assetId != null && !assetFilterService.canAccessAsset(assetId, authentication)) {
                log.warn("User {} denied delete of risk {} (linked asset {} not accessible)", authentication.name, id, assetId)
                return HttpResponse.notFound(ErrorResponse("NOT_FOUND", "Risk not found"))
            }

            riskRepository.delete(risk)
            
            log.info("Deleted risk: {} with id: {}", risk.name, id)
            HttpResponse.ok(mapOf("message" to "Risk deleted successfully"))
        } catch (e: Exception) {
            log.error("Error deleting risk with id: {}", id, e)
            
            // Check if it's a constraint violation (risk in use)
            if (e.message?.contains("constraint", ignoreCase = true) == true ||
                e.message?.contains("foreign key", ignoreCase = true) == true) {
                return HttpResponse.status<ErrorResponse>(HttpStatus.CONFLICT)
                    .body(ErrorResponse("CONFLICT", "Cannot delete risk - it may be in use"))
            }
            
            HttpResponse.serverError<Any>()
        }
    }
}
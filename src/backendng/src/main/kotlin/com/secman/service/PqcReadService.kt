package com.secman.service

import com.secman.domain.Asset
import com.secman.domain.PqcObservation
import com.secman.dto.*
import com.secman.repository.IntegrationPageQuery
import com.secman.repository.IntegrationRepository
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional

/** Post-quantum TLS readiness reads, scoped to stored-record asset authorization and paged at the query. */
@Singleton
@Transactional
open class PqcReadService(private val repository: IntegrationRepository, private val access: IntegrationAccessService) {
    /** Counts per status, quantum-vulnerable certificates and latest observation within the caller's scope. */
    open fun summary(auth: Authentication): PqcSummaryDto {
        val scope = scope(auth)
        val counts = repository.pqcStatusCounts(scope.unscoped, scope.assets)
        val byStatus = IntegrationRunValidator.PQC_STATUSES.associateWith { counts[it] ?: 0L }
        return PqcSummaryDto(byStatus.values.sum(), byStatus, repository.pqcVulnerableCertificates(scope.unscoped, scope.assets),
            repository.pqcLastObserved(scope.unscoped, scope.assets))
    }

    /** One page of observations, severity-ordered, validated and scoped before the query runs. */
    open fun observations(page: Int, size: Int, filter: PqcObservationFilter, auth: Authentication): PqcObservationPage {
        if (page !in 0..100000 || size !in 1..100) invalid("Invalid pagination")
        if (filter.status != null && filter.status !in IntegrationRunValidator.PQC_STATUSES ||
            (filter.search?.length ?: 0) > 200) invalid("Invalid PQC filter")
        val scope = scope(auth)
        if (!scope.unscoped && scope.assets.isEmpty()) return PqcObservationPage(emptyList(), page, size, 0, 0)
        val result = repository.page(PqcObservation::class.java, IntegrationPageQuery.PQC_OBSERVATIONS,
            mapOf("unscoped" to scope.unscoped, "assets" to scope.assets.ifEmpty { setOf(-1L) },
                "status" to filter.status, "search" to filter.search?.takeIf { it.isNotBlank() }?.let(::likePattern)), page, size)
        val assets = repository.findMany(Asset::class.java, result.content.map { it.assetId }).associateBy { it.id }
        return PqcObservationPage(result.content.map { o ->
            PqcObservationDto(o.id!!, o.assetId, assets.getValue(o.assetId).name, o.host, o.port, o.status, o.ipAddress, o.tls13,
                o.pqGroup, o.preferredGroup, o.draftKyber, o.reason, o.certificateKey, o.certificateSignature,
                o.certificateQuantumVulnerable, o.firstSeenAt, o.observedAt)
        }, page, size, result.totalElements, result.totalPages)
    }

    /** Either every asset (ADMIN, SECCHAMPION) or an explicit authorized ID set. */
    private data class Scope(val unscoped: Boolean, val assets: Set<Long>)

    /** ADMIN and SECCHAMPION are global, so no ID list is materialized for them. */
    private fun scope(auth: Authentication) =
        if ("ADMIN" in auth.roles || "SECCHAMPION" in auth.roles) Scope(true, emptySet()) else Scope(false, access.assetIds(auth))

    /** Lower-cased substring pattern with LIKE wildcards escaped; matches the query's ESCAPE '!'. */
    private fun likePattern(search: String) =
        "%" + search.lowercase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"

    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)
}

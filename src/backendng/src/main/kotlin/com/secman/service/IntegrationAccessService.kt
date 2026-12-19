package com.secman.service

import com.secman.domain.IntegrationScanner
import com.secman.repository.UserRepository
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton

/** Removes CR/LF and other control characters from a caller-controlled value before it reaches a log line. */
fun logSafe(value: String?, max: Int = 255): String = (value ?: "").filterNot { it.isISOControl() }.take(max)

/** Which assets a stored-record read may touch: everything (`unscoped`), or exactly [assetIds]. */
data class StoredScope(val unscoped: Boolean, val assetIds: Set<Long>)

@Singleton
class IntegrationAccessService(private val assets: AssetFilterService, private val users: UserRepository) {
    private val log = org.slf4j.LoggerFactory.getLogger(IntegrationAccessService::class.java)
    fun requireAdmin(auth: Authentication) {
        if ("ADMIN" !in auth.roles) throw HttpStatusException(HttpStatus.FORBIDDEN, "Administrator required")
    }
    fun requireAsset(assetId: Long, auth: Authentication) {
        if (!assets.canAccessAsset(assetId, auth)) notFound()
    }
    /**
     * Stored-record scope for paged reads. ADMIN and SECCHAMPION see every asset, so they skip the ID list
     * (which would otherwise load and bind every asset ID on each page); everyone else keeps the exact IDs.
     * The IDs stay the authorization boundary: `unscoped` is true only for the two global roles.
     */
    fun storedScope(auth: Authentication): StoredScope =
        if ("ADMIN" in auth.roles || "SECCHAMPION" in auth.roles) StoredScope(true, setOf(-1L))
        else StoredScope(false, assets.getAuthorizedAssetIds(auth).ifEmpty { setOf(-1L) })
    fun currentAssetIds(auth: Authentication): Set<Long> = assets.getAccessibleAssetIds(auth)
    fun assetIds(auth: Authentication): Set<Long> = assets.getAuthorizedAssetIds(auth)
    fun requireWriter(scanner: IntegrationScanner, auth: Authentication) {
        val user = users.findByUsername(auth.name).orElse(null)
        // System scanners accept submissions only through the role-checked direct-run endpoint.
        if (scanner.systemKey != null || !scanner.enabled || user?.id != scanner.serviceUserId) {
            log.warn("Integration submission denied: actorId={} scannerId={} outcome=denied", user?.id, scanner.id)
            throw HttpStatusException(HttpStatus.FORBIDDEN, "Scanner submission is not permitted")
        }
    }
    /**
     * The collector endpoint's writer check: the scanner kind is DEPENDABOT_COLLECTOR, then exactly the assigned-service-user
     * rule of [requireWriter] (an enabled, non-system scanner whose service user is the caller; ADMIN alone is not enough).
     */
    fun requireCollectorWriter(scanner: IntegrationScanner, auth: Authentication) {
        if (scanner.source != GithubCollectorStore.COLLECTOR_KIND) {
            log.warn("Collector submission denied: actor={} scannerId={} outcome=denied reason=kind", logSafe(auth.name), scanner.id)
            throw HttpStatusException(HttpStatus.FORBIDDEN, "Scanner submission is not permitted")
        }
        requireWriter(scanner, auth)
    }
    /** Direct runs: any ADMIN or VULN caller may write to an enabled system scanner; asset access is checked separately. */
    fun requireDirectWriter(scanner: IntegrationScanner, auth: Authentication) {
        if (scanner.systemKey == null || !scanner.enabled || ("ADMIN" !in auth.roles && "VULN" !in auth.roles)) {
            log.warn("Direct integration submission denied: actor={} scannerId={} outcome=denied", logSafe(auth.name), scanner.id)
            throw HttpStatusException(HttpStatus.FORBIDDEN, "Scanner submission is not permitted")
        }
    }
    fun notFound(): Nothing = throw HttpStatusException(HttpStatus.NOT_FOUND, "Integration resource not found")
}

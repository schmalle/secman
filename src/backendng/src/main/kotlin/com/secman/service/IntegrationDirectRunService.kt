package com.secman.service

import com.secman.domain.Asset
import com.secman.domain.IntegrationScanner
import com.secman.domain.IntegrationSubject
import com.secman.dto.*
import com.secman.repository.IntegrationRepository
import com.secman.repository.UserRepository
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.net.URI
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap

/** Internal scanner behind each direct-run mode; separate scanners keep snapshot lifecycles isolated. */
data class DirectMode(val systemKey: String, val source: String)

/** System scanner resolved for a direct run: its ID, switch state and source. */
data class DirectProvision(val scannerId: Long, val enabled: Boolean, val source: String)
/** Asset and subject a direct run applies to, and whether this call created the asset. */
data class DirectSubject(val assetId: Long, val subjectId: Long, val assetCreated: Boolean)

/** Owner of an auto-created asset until someone names a real one. */
private const val PLACEHOLDER_OWNER = "CLI-IMPORT"

/** Short transactions that must commit before the run itself is applied. */
@Singleton
open class IntegrationDirectProvisioner(
    private val repository: IntegrationRepository,
    private val access: IntegrationAccessService,
    private val assets: AssetFilterService,
    private val users: UserRepository
) {
    private val log = LoggerFactory.getLogger(IntegrationDirectProvisioner::class.java)

    @Transactional
    open fun findScanner(systemKey: String): DirectProvision? =
        repository.scannerBySystemKey(systemKey)?.let { DirectProvision(it.id!!, it.enabled, it.source) }

    /** Provisions the system scanner on first use; the unique system key rejects a concurrent duplicate. */
    @Transactional
    open fun createScanner(mode: String, systemKey: String, source: String, auth: Authentication): DirectProvision {
        val caller = users.findByUsername(auth.name).orElseThrow { HttpStatusException(HttpStatus.FORBIDDEN, "Scanner submission is not permitted") }
        val scanner = IntegrationScanner(name = "secman-web-check direct ($mode)", source = source,
            serviceUserId = caller.id!!, staleAfterHours = 24, enabled = true, systemKey = systemKey)
        repository.persist(scanner)
        repository.flush()
        log.info("Direct integration scanner provisioned: actorId={} scannerId={} systemKey={} outcome=success", caller.id, scanner.id, systemKey)
        return DirectProvision(scanner.id!!, true, source)
    }

    /** Resolves the single accessible asset for the host, auto-creating it for ADMIN callers only. */
    @Transactional
    open fun resolveSubject(scannerId: Long, hostname: String, request: DirectIntegrationRunRequest, auth: Authentication): DirectSubject {
        val account = request.awsAccountNumber
        val owner = request.owner?.trim()?.takeIf { it.isNotEmpty() }
        val accessible = repository.assetIdsByName(hostname, account).filter { assets.canAccessAsset(it, auth) }
        var created = false
        val assetId = when {
            accessible.size > 1 -> {
                log.warn("Direct integration asset ambiguous: actor={} target={} matches={} outcome=conflict", logSafe(auth.name), logSafe(hostname), accessible.size)
                throw HttpStatusException(HttpStatus.CONFLICT, "Multiple accessible assets match the target")
            }
            accessible.size == 1 -> accessible.single()
            "ADMIN" in auth.roles -> {
                val caller = users.findByUsername(auth.name).orElseThrow { access.notFound() }
                val asset = Asset(name = hostname, type = "SERVER", owner = owner ?: PLACEHOLDER_OWNER, uri = request.targetUrl, cloudAccountId = account)
                asset.manualCreator = caller
                asset.lastSeen = LocalDateTime.now()
                repository.persist(asset)
                repository.flush()
                created = true
                log.info("Direct integration asset created: actorId={} assetId={} target={} outcome=success", caller.id, asset.id, logSafe(hostname))
                asset.id!!
            }
            else -> {
                log.warn("Direct integration asset not accessible: actor={} target={} outcome=not-found", logSafe(auth.name), logSafe(hostname))
                access.notFound()
            }
        }
        if (!created && owner != null && "ADMIN" in auth.roles) replacePlaceholderOwner(assetId, owner, auth)
        val subject = repository.boundSubject(scannerId, assetId)
            ?: IntegrationSubject(scannerId = scannerId, assetId = assetId).also { repository.persist(it); repository.flush() }
        return DirectSubject(assetId, subject.id!!, created)
    }

    /** An owner somebody set is never overwritten. */
    private fun replacePlaceholderOwner(assetId: Long, owner: String, auth: Authentication) {
        val asset = repository.find(Asset::class.java, assetId)?.takeIf { it.owner == PLACEHOLDER_OWNER } ?: return
        asset.owner = owner
        log.info("Direct integration asset owner set: actor={} assetId={} outcome=success", logSafe(auth.name), assetId)
    }
}

/** Direct web-check import: no scanner registration; reuses the regular validator and writer. */
@Singleton
class IntegrationDirectRunService(
    private val validator: IntegrationRunValidator,
    private val writer: IntegrationRunWriter,
    private val provisioner: IntegrationDirectProvisioner
) {
    companion object {
        val MODES = mapOf(
            "security" to DirectMode("web-check-direct:security", "WEB_SECURITY"),
            "security-extended" to DirectMode("web-check-direct:security-extended", "WEB_SECURITY"),
            "visual" to DirectMode("web-check-direct:visual", "VISUAL"),
            "pqc" to DirectMode("web-check-direct:pqc", "WEB_SECURITY")
        )
        private val ACCOUNT = Regex("\\d{9,12}")
    }

    private val log = LoggerFactory.getLogger(IntegrationDirectRunService::class.java)
    // Per-host locks serialize find-or-create of assets in this JVM, as the CLI add path does.
    private val hostLocks = ConcurrentHashMap<String, Any>()

    /** Validates, provisions scanner/asset/subject, then applies the run through the regular writer. */
    fun submit(request: DirectIntegrationRunRequest, auth: Authentication): DirectIntegrationRunAck {
        val actor = logSafe(auth.name)
        try {
            val mode = MODES[request.mode] ?: invalid("Invalid mode")
            val hostname = hostname(request.targetUrl)
            if (request.awsAccountNumber != null && !ACCOUNT.matches(request.awsAccountNumber)) invalid("Invalid AWS account number")
            if (request.owner != null && (request.owner.length > 255 || request.owner.any(Char::isISOControl))) invalid("Invalid owner")
            if (request.pqc != null && mode.source != "WEB_SECURITY") invalid("PQC observations are only accepted from WEB_SECURITY scanners")
            // Validate (and decode evidence) once with placeholder IDs, before anything is created.
            val validated = validator.validate(toRun(request, 1, 1))
            val scanner = scanner(request, mode, auth)
            if (!scanner.enabled) {
                log.warn("Direct integration denied: actor={} scannerId={} outcome=scanner-disabled", actor, scanner.scannerId)
                throw HttpStatusException(HttpStatus.FORBIDDEN, "Scanner submission is not permitted")
            }
            val lock = hostLocks.computeIfAbsent(hostname) { Any() }
            val subject = synchronized(lock) {
                provisioner.resolveSubject(scanner.scannerId, hostname, request, auth)
            }
            val bound = validated.request.copy(scannerId = scanner.scannerId, subjectId = subject.subjectId)
            val ack = writer.apply(validated.copy(request = bound, digest = validator.digest(bound)), auth, direct = true)
            log.info("Direct integration run accepted: actor={} mode={} target={} assetId={} runId={} assetCreated={} replayed={} outcome=success",
                actor, request.mode, logSafe(hostname), subject.assetId, ack.id, subject.assetCreated, ack.replayed)
            return DirectIntegrationRunAck(ack.id, ack.scannerId, ack.subjectId, subject.assetId,
                subject.assetCreated && !ack.replayed, ack.status, ack.accepted, ack.resolved, ack.replayed)
        } catch (e: HttpStatusException) {
            log.warn("Direct integration run rejected: actor={} mode={} target={} status={} outcome=rejected",
                actor, logSafe(request.mode, 32), logSafe(request.targetUrl, 200), e.status.code)
            throw e
        }
    }

    private fun scanner(request: DirectIntegrationRunRequest, mode: DirectMode, auth: Authentication): DirectProvision =
        provisioner.findScanner(mode.systemKey) ?: try {
            provisioner.createScanner(request.mode, mode.systemKey, mode.source, auth)
        } catch (e: Exception) {
            // A concurrent first run may have created it; the unique system key makes the re-read authoritative.
            provisioner.findScanner(mode.systemKey)?.also { log.info("Direct integration scanner created concurrently: systemKey={}", mode.systemKey) }
                ?: throw e
        }

    private fun toRun(r: DirectIntegrationRunRequest, scannerId: Long, subjectId: Long) = IntegrationRunRequest(
        scannerId, subjectId, r.runKey, r.status, r.completeCoverage, r.startedAt, r.completedAt,
        r.metadataJson, r.findings, r.inventory, r.pqc
    )

    private fun hostname(target: String): String {
        if (target.isBlank() || target.length > 2048 || target.any(Char::isISOControl)) invalid("Invalid target URL")
        val uri = try { URI(target) } catch (_: Exception) { invalid("Invalid target URL") }
        val host = uri.host?.lowercase()
        if (uri.scheme?.lowercase() !in setOf("http", "https") || host.isNullOrBlank() || host.length > 255 ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) invalid("Invalid target URL")
        return host
    }

    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)
}

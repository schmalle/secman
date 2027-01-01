package com.secman.service

import com.secman.domain.Asset
import com.secman.domain.GithubRepository
import com.secman.domain.IntegrationScanner
import com.secman.domain.IntegrationSubject
import com.secman.dto.*
import com.secman.repository.AwsPublicIpRepository
import com.secman.repository.IntegrationRepository
import com.secman.repository.UserRepository
import com.secman.util.PLACEHOLDER_OWNER
import com.secman.util.repositoryUrlKey
import com.secman.util.repositoryUrlVariants
import com.secman.util.targetKey
import com.secman.util.urlHost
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
data class DirectMode(val systemKey: String, val source: String, val name: String)

/** System scanner resolved for a direct run: its ID, switch state and source. */
data class DirectProvision(val scannerId: Long, val enabled: Boolean, val source: String)
/** Asset and subject a direct run applies to, and whether this call created the asset. */
data class DirectSubject(val assetId: Long, val subjectId: Long, val assetCreated: Boolean)

/** The checked target of a direct run; [endpointOnly] marks modes that judge an endpoint, not a page. */
data class DirectTarget(val host: String, val key: String, val endpointOnly: Boolean)
/** The asset a direct run resolved to, before its subject is chosen. */
private data class ResolvedAsset(val assetId: Long, val created: Boolean = false, val repositoryId: Long? = null)

/** Short transactions that must commit before the run itself is applied. */
@Singleton
open class IntegrationDirectProvisioner(
    private val repository: IntegrationRepository,
    private val access: IntegrationAccessService,
    private val assets: AssetFilterService,
    private val users: UserRepository,
    private val admin: IntegrationAdminService,
    private val register: AwsPublicIpRepository
) {
    private val log = LoggerFactory.getLogger(IntegrationDirectProvisioner::class.java)

    @Transactional
    open fun findScanner(systemKey: String): DirectProvision? =
        repository.scannerBySystemKey(systemKey)?.let { DirectProvision(it.id!!, it.enabled, it.source) }

    /** Provisions the system scanner on first use; the unique system key rejects a concurrent duplicate. */
    @Transactional
    open fun createScanner(mode: DirectMode, auth: Authentication): DirectProvision {
        val systemKey = mode.systemKey
        val source = mode.source
        val caller = users.findByUsername(auth.name).orElseThrow { HttpStatusException(HttpStatus.FORBIDDEN, "Scanner submission is not permitted") }
        val scanner = IntegrationScanner(name = mode.name, source = source,
            serviceUserId = caller.id!!, staleAfterHours = 192, enabled = true, systemKey = systemKey)
        repository.persist(scanner)
        repository.flush()
        log.info("Direct integration scanner provisioned: actorId={} scannerId={} systemKey={} outcome=success", caller.id, scanner.id, systemKey)
        return DirectProvision(scanner.id!!, true, source)
    }

    /** Resolves the asset and subject a direct run applies to; only an ADMIN can cause an asset to be created. */
    @Transactional
    open fun resolveSubject(scannerId: Long, target: DirectTarget, request: DirectIntegrationRunRequest, auth: Authentication): DirectSubject {
        val resolved = when {
            request.assetId != null -> withRepository(namedAsset(request, target, auth), request)
            request.mode == IntegrationDirectRunService.SOURCE_MODE -> repositoryAsset(target, request, auth)
            else -> hostAsset(target.host, request, auth)
        }
        val owner = requestedOwner(request)
        if (!resolved.created && owner != null && "ADMIN" in auth.roles) replacePlaceholderOwner(resolved.assetId, owner, auth)
        val subject = subjectFor(scannerId, resolved, target, request.targetUrl)
        return DirectSubject(resolved.assetId, subject.id!!, resolved.created)
    }

    /** A caller-named asset is untrusted: it must be accessible and must be the one the target URL points at. */
    private fun namedAsset(request: DirectIntegrationRunRequest, target: DirectTarget, auth: Authentication): Long {
        val asset = request.assetId!!.takeIf { assets.canAccessAsset(it, auth) }
            ?.let { repository.find(Asset::class.java, it) } ?: access.notFound()
        val matches = if (request.mode == IntegrationDirectRunService.SOURCE_MODE) {
            repositoryUrlKey(asset.uri) == repositoryUrlKey(request.targetUrl)
        } else {
            target.host.equals(urlHost(asset.uri)?.removeSurrounding("[", "]"), ignoreCase = true) || target.host.equals(asset.name, ignoreCase = true)
        }
        if (asset.id!! in register.retiredAmong(listOf(asset.id!!))) {
            log.warn("Direct integration to a retired address: actor={} assetId={} outcome=rejected", logSafe(auth.name), asset.id)
            throw HttpStatusException(HttpStatus.CONFLICT, "The address is retired")
        }
        if (!matches) {
            log.warn("Direct integration asset mismatch: actor={} assetId={} outcome=rejected", logSafe(auth.name), asset.id)
            throw HttpStatusException(HttpStatus.BAD_REQUEST, "The target URL does not belong to the asset")
        }
        return asset.id!!
    }

    /** The single accessible asset named like the target host, auto-created for ADMIN callers only. */
    private fun hostAsset(hostname: String, request: DirectIntegrationRunRequest, auth: Authentication): ResolvedAsset {
        val named = repository.assetIdsByName(hostname, request.awsAccountNumber).filter { assets.canAccessAsset(it, auth) }
        val accessible = named - register.retiredAmong(named)
        single(accessible, hostname, auth)?.let { return ResolvedAsset(it) }
        return createAsset(Asset(name = hostname, type = "SERVER", owner = ownerOf(request),
            uri = request.targetUrl, cloudAccountId = request.awsAccountNumber), hostname, auth)
    }

    /**
     * The asset the inventory already stands for, then an asset with exactly that URI, and only then a
     * new one, so that no repository gets a second asset. Never matched by host name.
     */
    private fun repositoryAsset(target: DirectTarget, request: DirectIntegrationRunRequest, auth: Authentication): ResolvedAsset {
        val key = repositoryUrlKey(request.targetUrl)!!
        val inventory = inventoryRepository(request.targetUrl)
            ?.let { repository.lock(GithubRepository::class.java, it.id!!) ?: access.notFound() }
        inventory?.let { admin.repositoryAsset(it, auth, mayCreate = false) }?.let {
            access.requireAsset(it.asset.id!!, auth)
            return ResolvedAsset(it.asset.id!!, repositoryId = inventory.id)
        }
        val accessible = repository.assetsByUri(repositoryUrlVariants(request.targetUrl))
            .filter { repositoryUrlKey(it.uri) == key && assets.canAccessAsset(it.id!!, auth) }.map { it.id!! }
        single(accessible, target.host, auth)?.let { return ResolvedAsset(it, repositoryId = inventory?.id) }
        if (inventory != null && "ADMIN" in auth.roles) {
            val created = admin.repositoryAsset(inventory, auth, mayCreate = true, owner = requestedOwner(request))!!
            return ResolvedAsset(created.asset.id!!, created.created, inventory.id)
        }
        val name = key.substringAfter('/').take(255)
        return createAsset(Asset(name = name, type = "REPOSITORY", owner = ownerOf(request), uri = request.targetUrl), target.host, auth)
    }

    private fun inventoryRepository(url: String): GithubRepository? {
        val key = repositoryUrlKey(url)
        return repository.repositoriesByUrl(repositoryUrlVariants(url)).firstOrNull { repositoryUrlKey(it.htmlUrl) == key }
    }

    /** A caller-named asset is linked to the inventory repository unless that stands for another asset. */
    private fun withRepository(assetId: Long, request: DirectIntegrationRunRequest): ResolvedAsset {
        if (request.mode != IntegrationDirectRunService.SOURCE_MODE) return ResolvedAsset(assetId)
        val repositoryId = inventoryRepository(request.targetUrl)?.id
            ?.takeIf { id -> repository.repositorySubject(id).let { it == null || it.assetId == assetId } }
        return ResolvedAsset(assetId, repositoryId = repositoryId)
    }

    private fun single(accessible: List<Long>, target: String, auth: Authentication): Long? {
        if (accessible.size > 1) {
            log.warn("Direct integration asset ambiguous: actor={} target={} matches={} outcome=conflict", logSafe(auth.name), logSafe(target), accessible.size)
            throw HttpStatusException(HttpStatus.CONFLICT, "Multiple accessible assets match the target")
        }
        return accessible.singleOrNull()
    }

    private fun createAsset(asset: Asset, target: String, auth: Authentication): ResolvedAsset {
        if ("ADMIN" !in auth.roles) {
            log.warn("Direct integration asset not accessible: actor={} target={} outcome=not-found", logSafe(auth.name), logSafe(target))
            access.notFound()
        }
        val caller = users.findByUsername(auth.name).orElseThrow { access.notFound() }
        asset.manualCreator = caller
        asset.lastSeen = LocalDateTime.now()
        repository.persist(asset)
        repository.flush()
        log.info("Direct integration asset created: actorId={} assetId={} target={} outcome=success", caller.id, asset.id, logSafe(target))
        return ResolvedAsset(asset.id!!, created = true)
    }

    /**
     * The subject of this exact URL. A subject from before URLs were told apart (empty key) is adopted
     * when its recorded exposure is the same URL or it recorded none; otherwise a new one is created.
     */
    private fun subjectFor(scannerId: Long, resolved: ResolvedAsset, target: DirectTarget, targetUrl: String): IntegrationSubject {
        val keyed = repository.boundSubject(scannerId, resolved.assetId, target.key)
        val adopted = keyed ?: repository.boundSubject(scannerId, resolved.assetId)?.takeIf { legacy ->
            val recorded = repository.webExposure(legacy.id!!)?.configuredUrl
            recorded == null || targetKey(recorded, target.endpointOnly) == target.key
        }
        val subject = adopted ?: IntegrationSubject(scannerId = scannerId, assetId = resolved.assetId)
        subject.targetKey = target.key
        subject.targetUrl = targetUrl
        if (subject.githubRepositoryId == null) {
            // One repository can be bound once per scanner.
            subject.githubRepositoryId = resolved.repositoryId?.takeIf { repository.repositoryBinding(scannerId, it) == null }
        }
        if (subject.id == null) repository.persist(subject)
        repository.flush()
        return subject
    }

    private fun ownerOf(request: DirectIntegrationRunRequest) = requestedOwner(request) ?: PLACEHOLDER_OWNER

    private fun requestedOwner(request: DirectIntegrationRunRequest) = request.owner?.trim()?.takeIf { it.isNotEmpty() }

    /** An owner somebody set is never overwritten. */
    private fun replacePlaceholderOwner(assetId: Long, owner: String, auth: Authentication) {
        val asset = repository.find(Asset::class.java, assetId)?.takeIf { it.owner == PLACEHOLDER_OWNER } ?: return
        asset.owner = owner
        log.info("Direct integration asset owner set: actor={} assetId={} outcome=success", logSafe(auth.name), assetId)
    }
}

/** Direct import by the web and source checkers: no scanner registration; reuses the regular validator and writer. */
@Singleton
class IntegrationDirectRunService(
    private val validator: IntegrationRunValidator,
    private val writer: IntegrationRunWriter,
    private val provisioner: IntegrationDirectProvisioner
) {
    companion object {
        const val SOURCE_MODE = "source"
        const val SOURCE_SYSTEM_KEY = "source-direct"
        private const val PQC_MODE = "pqc"
        val MODES = listOf(
            "security" to "WEB_SECURITY", "security-extended" to "WEB_SECURITY", "visual" to "VISUAL", PQC_MODE to "WEB_SECURITY"
        ).associate { (mode, source) ->
            mode to DirectMode("web-check-direct:$mode", source, "secman-web-check direct ($mode)")
        } + (SOURCE_MODE to DirectMode(SOURCE_SYSTEM_KEY, "SOURCE_CODE", "secman-source direct"))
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
            val target = target(request)
            val hostname = target.host
            if (request.awsAccountNumber != null && !ACCOUNT.matches(request.awsAccountNumber)) invalid("Invalid AWS account number")
            if (request.owner != null && (request.owner.length > 255 || request.owner.any(Char::isISOControl))) invalid("Invalid owner")
            requireSupportedBlocks(mode.source, request.toRun(1, 1))
            // Validate (and decode evidence) once with placeholder IDs, before anything is created.
            val validated = validator.validate(request.toRun(1, 1))
            val scanner = scanner(mode, auth)
            if (!scanner.enabled) {
                log.warn("Direct integration denied: actor={} scannerId={} outcome=scanner-disabled", actor, scanner.scannerId)
                throw HttpStatusException(HttpStatus.FORBIDDEN, "Scanner submission is not permitted")
            }
            val lock = hostLocks.computeIfAbsent(hostname) { Any() }
            val subject = synchronized(lock) {
                provisioner.resolveSubject(scanner.scannerId, target, request, auth)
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

    private fun scanner(mode: DirectMode, auth: Authentication): DirectProvision =
        provisioner.findScanner(mode.systemKey) ?: try {
            provisioner.createScanner(mode, auth)
        } catch (e: Exception) {
            // A concurrent first run may have created it; the unique system key makes the re-read authoritative.
            provisioner.findScanner(mode.systemKey)?.also { log.info("Direct integration scanner created concurrently: systemKey={}", mode.systemKey) }
                ?: throw e
        }

    private fun target(request: DirectIntegrationRunRequest): DirectTarget {
        val url = request.targetUrl
        if (url.isBlank() || url.length > 2048 || url.any(Char::isISOControl)) invalid("Invalid target URL")
        val uri = try { URI(url) } catch (_: Exception) { invalid("Invalid target URL") }
        // URI keeps the brackets of an IPv6 host; assets are named and matched without them.
        val host = uri.host?.lowercase()?.removeSurrounding("[", "]")
        if (uri.scheme?.lowercase() !in setOf("http", "https") || host.isNullOrBlank() || host.length > 255 ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) invalid("Invalid target URL")
        if (request.mode == SOURCE_MODE && repositoryUrlKey(url)?.substringAfter('/', "").isNullOrEmpty())
            invalid("A repository URL needs a path")
        val endpointOnly = request.mode == PQC_MODE
        // A repository is the same target with and without a trailing slash or `.git`.
        val keyUrl = if (request.mode != SOURCE_MODE) url else url.trimEnd('/').removeSuffix(".git").trimEnd('/')
        return DirectTarget(host, targetKey(keyUrl, endpointOnly)!!, endpointOnly)
    }

    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)
}

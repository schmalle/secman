package com.secman.service

import com.secman.crowdstrike.dto.CrowdStrikeDeviceSelection
import com.secman.crowdstrike.dto.CrowdStrikeDeviceRecord
import com.secman.crowdstrike.dto.hostnameScope
import com.secman.crowdstrike.dto.isForeignEc2Hardware
import com.secman.crowdstrike.dto.selectLatestCrowdStrikeDevices
import com.secman.domain.Asset
import com.secman.domain.CrowdStrikeAssetIdentity
import com.secman.dto.CrowdStrikeVulnerabilityBatchDto
import com.secman.repository.AssetRepository
import com.secman.repository.CrowdStrikeAssetIdentityRepository
import com.secman.repository.InstalledProductRepository
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.slf4j.LoggerFactory
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

/** Called only inside the ADMIN import's per-host transaction. */
@Singleton
class CrowdStrikeDeviceReplacementService(
    private val assetRepository: AssetRepository,
    private val identityRepository: CrowdStrikeAssetIdentityRepository,
    private val installedProductRepository: InstalledProductRepository,
    private val cascadeDeleteService: AssetCascadeDeleteService,
    private val entityManager: EntityManager
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val importLocks = Array(64) { Any() }

    data class Replacement(val asset: Asset?, val duplicates: List<Asset>, val snapshotChanged: Boolean,
        val formerInstanceId: String? = null,
        val relocatedBindings: List<CrowdStrikeAssetIdentity> = emptyList(),
        val preservedHistoricalAids: Set<String> = emptySet(),
        val azureSubscriptionMove: CrowdStrikeAssetIdentity? = null,
        val retainedContact: LocalDateTime? = null,
        val foreignIdentityCleared: Boolean = false)

    /** Includes transaction completion, so concurrent first imports cannot create two assets. */
    fun <T> withSelectionLocks(selection: CrowdStrikeDeviceSelection?, action: () -> T): T =
        withSelectionLocks(selection, null, action)

    fun <T> withSelectionLocks(selection: CrowdStrikeDeviceSelection?, hostname: String?, action: () -> T): T {
        val records = selection?.let { listOf(it.selected) + it.superseded }.orEmpty()
        val identityKeys = records.flatMap { device ->
            val scope = device.hostnameScope()
            listOf(listOf("hostname") + scope, listOf("aid", device.aid)) + listOfNotNull(device.instanceId?.takeIf(String::isNotBlank)?.let {
                listOf("instance", it.trim().lowercase(), scope.last())
            })
        }
        // Recovery resolves by hostname across all accounts/domains. Every import,
        // including legacy payloads, must share this lock for the entire recovery loop.
        val hostnameKeys = (records.map { it.hostname } + listOfNotNull(hostname)).map {
            listOf("hostname-global", it.trim().lowercase(java.util.Locale.ROOT))
        }
        val stripes = (identityKeys + hostnameKeys).map { Math.floorMod(it.hashCode(), importLocks.size) }.distinct().sorted()
        fun locked(index: Int): T = if (index == stripes.size) action() else
            synchronized(importLocks[stripes[index]]) { locked(index + 1) }
        return locked(0)
    }

    fun prepare(batch: CrowdStrikeVulnerabilityBatchDto, selection: CrowdStrikeDeviceSelection, hostnameRecovery: Boolean = false): Replacement {
        lockIdentity(selection)
        val records = listOf(selection.selected) + selection.superseded
        val verified = selectLatestCrowdStrikeDevices(records).singleOrNull()
        require(verified != null && verified.selected == selection.selected && verified.superseded.toSet() == selection.superseded.toSet()) {
            "Invalid latest Falcon device selection"
        }
        val selected = selection.selected
        require(batch.crowdStrikeAids == setOf(selected.aid) &&
            listOf(batch.hostname, batch.adDomain.orEmpty(), batch.cloudAccountId.orEmpty())
                .map { it.trim().lowercase() } == selected.hostnameScope() &&
            batch.cloudInstanceId.orEmpty().trim().equals(selected.instanceId.orEmpty().trim(), ignoreCase = true)) {
            "Import metadata does not match selected Falcon device"
        }
        val ids = records.map { it.aid }.toSet()
        val discoveredIdentities = identityRepository.findByCrowdStrikeAidIn(ids)
        if (hostnameRecovery && discoveredIdentities.any { it.crowdStrikeAid == selected.aid &&
                !(it.asset.crowdStrikeHostname ?: it.asset.name).equals(batch.hostname, ignoreCase = true) })
            throw CrowdStrikeIdentityConflict("CONFLICT_OUTSIDE_HOSTNAME", "Selected Falcon identity is bound outside the hostname cleanup scope")
        // Historical AIDs outside the explicitly requested hostname are neither
        // replacement candidates nor bindings to retire during destructive recovery.
        val preservedHistoricalAids = if (hostnameRecovery) discoveredIdentities.filter {
            !(it.asset.crowdStrikeHostname ?: it.asset.name).equals(batch.hostname, ignoreCase = true)
        }.map { it.crowdStrikeAid }.toSet() else emptySet()
        val identities = discoveredIdentities.filterNot { it.crowdStrikeAid in preservedHistoricalAids }
        val candidateHostnames = if (hostnameRecovery) listOf(batch.hostname) else records.map { it.hostname }
        val hostnameCandidates = candidateHostnames.map { it.trim().lowercase() }.distinct().flatMap { hostname ->
            val page = assetRepository.findCrowdStrikeReplacementCandidates(hostname, Pageable.from(0, 102))
            if (page.totalSize > 101) throw CrowdStrikeIdentityConflict("TOO_MANY_HOSTNAME_MATCHES", "Ambiguous stored Falcon hostname")
            page.content
        }
        // Identity-key locks serialize competing claims. Discover owners without locking
        // the scan, then lock only their primary keys; a scan with FOR UPDATE also locks
        // unrelated assets and deadlocks parallel imports that already hold those rows.
        val instanceCandidates = records.filter { !it.instanceId.isNullOrBlank() && !it.cloudAccountId.isNullOrBlank() }
            .flatMap { device ->
                val ownerQuery = if (hostnameRecovery) {
                    entityManager.createNativeQuery("""
                        SELECT id FROM asset WHERE cloud_instance_id = :instance
                            AND cloud_account_id = :account
                            AND LOWER(COALESCE(crowdstrike_hostname, name)) = LOWER(:hostname)
                            ORDER BY id LIMIT 102
                    """).setParameter("hostname", batch.hostname)
                } else {
                    entityManager.createNativeQuery("""
                        SELECT id FROM asset WHERE cloud_instance_id = :instance
                            AND cloud_account_id = :account ORDER BY id LIMIT 102
                    """)
                }
                val ownerIds = ownerQuery.setParameter("instance", device.instanceId)
                    .setParameter("account", device.cloudAccountId).resultList
                if (ownerIds.size > 101) throw CrowdStrikeIdentityConflict("TOO_MANY_INSTANCE_MATCHES", "Ambiguous stored cloud instance")
                ownerIds.map { id ->
                    val owner = entityManager.find(Asset::class.java, (id as Number).toLong(), LockModeType.PESSIMISTIC_WRITE)
                        ?: error("Cloud instance owner disappeared")
                    entityManager.refresh(owner)
                    owner
                }
            }.distinctBy { it.id }
        val knownWinner = identities.firstOrNull { it.crowdStrikeAid == selected.aid }
        // A superseded enrollment can now report a different instance than its old
        // inventory row. Retire that binding, never merge the two physical assets.
        val relocatedBindings = identities.filter { binding ->
            val device = selection.superseded.firstOrNull { it.aid == binding.crowdStrikeAid }
            device != null && !binding.asset.cloudInstanceId.isNullOrBlank() &&
                !binding.asset.cloudInstanceId.equals(device.instanceId, ignoreCase = true)
        }
        relocatedBindings.forEach { binding ->
            val device = selection.superseded.first { it.aid == binding.crowdStrikeAid }
            val asset = binding.asset
            val firstSeen = device.firstSeen?.toFalconEnrollmentTime()
            val lastSeen = device.lastSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) }
            val observed = LocalDateTime.ofInstant(selection.observedAt, ZoneOffset.UTC)
            val verifiedCloudMove = (device.instanceId?.matches(EC2_ID) == true &&
                !asset.cloudAccountId.isNullOrBlank() && sameIdentityValue(asset.cloudAccountId, device.cloudAccountId)) ||
                verifiesAzureMove(binding, device, selection.observedAt)
            if (!verifiedCloudMove ||
                binding.falconFirstSeenAt == null || binding.falconFirstSeenAt != firstSeen || lastSeen == null ||
                binding.falconLastSeenAt?.let { it > lastSeen } == true ||
                binding.identityObservedAt?.let { it >= observed } == true) {
                throw CrowdStrikeIdentityConflict("SUPERSEDED_IDENTITY_CONFLICT",
                    "Superseded Falcon enrollment needs verified account, enrollment and newer observation",
                    asset.id, asset.cloudInstanceId, device.instanceId, device.aid, asset.updatedAt)
            }
        }
        val relocatedAssetIds = relocatedBindings.map { it.asset.id }.toSet()
        if (relocatedAssetIds.isNotEmpty() && identityRepository.findByAssetIdIn(relocatedAssetIds.map { requireNotNull(it) })
                .any { it.crowdStrikeAid !in relocatedBindings.map { binding -> binding.crowdStrikeAid } }) {
            throw CrowdStrikeIdentityConflict("UNEXPLAINED_AID", "Stored asset has an unverified Falcon device identity")
        }
        // Falcon stamped an EC2 identity onto non-Amazon hardware that an earlier import stored.
        val foreignCorrection = knownWinner?.takeIf { verifiesForeignIdentity(it, selection) }?.asset
        val changingInstance = foreignCorrection == null && knownWinner?.asset?.let {
            !it.cloudInstanceId.isNullOrBlank() && !it.cloudInstanceId.equals(selected.instanceId, ignoreCase = true)
        } == true
        // A roaming enrollment lands on an instance that first booted with a short-lived
        // bootstrap sensor. Falcon reports that sensor as superseded on the same instance,
        // so an asset bound only to it is this machine's duplicate, not a competing owner.
        val bootstrapAids = selection.superseded
            .filter { !it.instanceId.isNullOrBlank() && it.instanceId.equals(selected.instanceId, ignoreCase = true) }
            .map { it.aid }.toSet()
        fun heldByBootstrap(holder: Asset) = identities.filter { it.asset.id == holder.id }
            .let { bindings -> bindings.isNotEmpty() && bindings.all { it.crowdStrikeAid in bootstrapAids } }
        requireFreshObservation(identities, selection, changingInstance)
        val incomingFirst = requireNotNull(selected.firstSeen).toFalconEnrollmentTime()
        val incomingContact = selected.lastSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) }
        val observed = LocalDateTime.ofInstant(selection.observedAt, ZoneOffset.UTC)
        val validContact = incomingContact?.takeIf {
            it >= incomingFirst && selected.lastSeen?.isBefore(selection.observedAt) == true
        }
        if (changingInstance) {
            val asset = requireNotNull(knownWinner).asset
            fun conflict(code: String, message: String): Nothing = throw CrowdStrikeIdentityConflict(code, message,
                asset.id, asset.cloudInstanceId, selected.instanceId, selected.aid, asset.updatedAt)
            val azure = isAzureMove(asset, selected)
            if (!azure && selected.instanceId?.matches(EC2_ID) != true)
                conflict("INCOMPLETE_IDENTITY", "A valid EC2 instance ID or verified Azure VM identity is required")
            if (selected.lastSeen == null)
                conflict("INCOMPLETE_IDENTITY", "Provider contact time is required for an instance change")
            if (asset.cloudAccountId.isNullOrBlank() || selected.cloudAccountId.isNullOrBlank())
                conflict("INCOMPLETE_IDENTITY", "Verified stored and incoming cloud accounts are required for an instance change")
            val accountChanged = !sameIdentityValue(asset.cloudAccountId, selected.cloudAccountId)
            if (accountChanged && !azure)
                conflict("CLOUD_ACCOUNT_CONFLICT", "Falcon device conflicts with stored cloud account")
            if (!asset.adDomain.orEmpty().trim().equals(selected.adDomain.orEmpty().trim(), ignoreCase = true))
                conflict("AD_DOMAIN_CONFLICT", "Falcon device conflicts with stored AD domain")
            if (knownWinner.falconFirstSeenAt != incomingFirst)
                conflict("ENROLLMENT_MISMATCH", "An instance change requires the same verified Falcon enrollment")
            if (accountChanged) {
                // Keep the former subscription's inventory and access grants on its own asset.
                if (!verifiesAzureMove(knownWinner, selected, selection.observedAt))
                    conflict("CLOUD_ACCOUNT_CONFLICT", "An Azure subscription move requires a verified enrollment and newer contact")
                if (identityRepository.findByAssetIdIn(listOf(requireNotNull(asset.id))).singleOrNull()?.crowdStrikeAid != selected.aid)
                    conflict("UNEXPLAINED_AID", "An Azure subscription move requires one current Falcon binding")
                if (instanceCandidates.isNotEmpty())
                    conflict("INSTANCE_ALREADY_BOUND", "Incoming Azure VM already belongs to another asset")
                return Replacement(null, emptyList(), false, formerInstanceId = asset.cloudInstanceId,
                    relocatedBindings = relocatedBindings, preservedHistoricalAids = preservedHistoricalAids,
                    azureSubscriptionMove = knownWinner)
            }
            if (instanceCandidates.any { it.id != asset.id && !heldByBootstrap(it) })
                conflict("INSTANCE_ALREADY_BOUND", "Incoming cloud instance already belongs to another asset")
        }
        fun compatible(asset: Asset): Boolean {
            if (asset.id == foreignCorrection?.id) return true
            fun compatibleValue(stored: String?, incoming: String?) = stored.isNullOrBlank() ||
                (!incoming.isNullOrBlank() && stored.trim().equals(incoming.trim(), ignoreCase = true))
            val provenIdentity = identities.any { it.asset.id == asset.id }
            val provenInstance = !asset.cloudInstanceId.isNullOrBlank() && !asset.cloudAccountId.isNullOrBlank() &&
                records.any { it.instanceId.equals(asset.cloudInstanceId, ignoreCase = true) &&
                    it.cloudAccountId.equals(asset.cloudAccountId, ignoreCase = true) }
            return (compatibleValue(asset.cloudInstanceId, selected.instanceId) ||
                (changingInstance && knownWinner.asset.id == asset.id)) &&
                compatibleValue(asset.cloudAccountId, selected.cloudAccountId) &&
                (compatibleValue(asset.adDomain, selected.adDomain) || provenIdentity || provenInstance)
        }
        // A hostname-only record is not evidence for a separately identified cloud instance.
        // A matching AID still enters through identities and must pass every identity guard.
        // Names discover legacy records but never prove that another AID is this machine.
        val boundHostnameIds = if (hostnameCandidates.isEmpty()) emptySet() else
            identityRepository.findByAssetIdIn(hostnameCandidates.map { requireNotNull(it.id) })
                .map { it.asset.id }.toSet()
        val matchingHostnameCandidates = hostnameCandidates.filter { asset ->
            compatible(asset) && asset.id !in boundHostnameIds &&
                !selected.instanceId.isNullOrBlank() && !selected.cloudAccountId.isNullOrBlank() &&
                asset.cloudInstanceId.equals(selected.instanceId, ignoreCase = true) &&
                asset.cloudAccountId.equals(selected.cloudAccountId, ignoreCase = true)
        }
        val candidates = (identities.filterNot { it in relocatedBindings }.map { it.asset } + matchingHostnameCandidates +
            instanceCandidates.filter(::compatible)).distinctBy { it.id }
        if (candidates.size > 101) throw CrowdStrikeIdentityConflict("TOO_MANY_REPLACEMENT_CANDIDATES", "Too many stored Falcon replacement candidates")
        val locked = candidates.sortedBy { it.id }.map { asset ->
            entityManager.find(Asset::class.java, asset.id, LockModeType.PESSIMISTIC_WRITE)
                ?: error("Falcon replacement candidate disappeared")
        }
        locked.firstOrNull { !compatible(it) }?.let { asset ->
            val code = when {
                (!asset.cloudInstanceId.isNullOrBlank() && selected.instanceId.isNullOrBlank()) ||
                    (!asset.cloudAccountId.isNullOrBlank() && selected.cloudAccountId.isNullOrBlank()) -> "INCOMPLETE_IDENTITY"
                !asset.cloudInstanceId.isNullOrBlank() &&
                    !asset.cloudInstanceId.equals(selected.instanceId, ignoreCase = true) -> "INSTANCE_IDENTITY_CONFLICT"
                !asset.cloudAccountId.isNullOrBlank() &&
                    !asset.cloudAccountId.orEmpty().trim().equals(selected.cloudAccountId?.trim(), ignoreCase = true) -> "CLOUD_ACCOUNT_CONFLICT"
                selected.adDomain.isNullOrBlank() -> "INCOMPLETE_IDENTITY"
                else -> "AD_DOMAIN_CONFLICT"
            }
            val message = when (code) {
                "INCOMPLETE_IDENTITY" -> "Selected Falcon device is missing identity metadata required by the stored asset"
                "CLOUD_ACCOUNT_CONFLICT" -> "Falcon device conflicts with stored cloud account"
                "INSTANCE_IDENTITY_CONFLICT" -> "Falcon device conflicts with stored cloud instance"
                else -> "Falcon device conflicts with stored AD domain"
            }
            throw CrowdStrikeIdentityConflict(code, message, asset.id, asset.cloudInstanceId, selected.instanceId, selected.aid, asset.updatedAt)
        }
        val current = if (locked.isEmpty()) emptyList() else
            identityRepository.findByAssetIdIn(locked.map { requireNotNull(it.id) })
        if (current.any { it.crowdStrikeAid !in ids }) throw CrowdStrikeIdentityConflict("UNEXPLAINED_AID",
            "Stored asset has an unverified Falcon device identity")
        if (!identities.filterNot { it in relocatedBindings }.all { binding -> current.any { it.crowdStrikeAid == binding.crowdStrikeAid && it.asset.id == binding.asset.id } })
            throw CrowdStrikeIdentityConflict("IDENTITY_CHANGED", "Falcon identity changed while acquiring replacement locks")
        val storedWinner = current.firstOrNull { it.crowdStrikeAid == selected.aid }
        requireFreshObservation(current, selection, changingInstance)
        if (changingInstance) {
            val (own, others) = current.partition { it.asset.id == requireNotNull(knownWinner).asset.id }
            if (own.size != 1 || own.single().crowdStrikeAid != selected.aid || others.any { it.crowdStrikeAid !in bootstrapAids })
                throw CrowdStrikeIdentityConflict("UNEXPLAINED_AID", "An instance change requires one current Falcon binding")
        }
        if (current.any { binding ->
            binding.crowdStrikeAid != selected.aid &&
                (binding.falconLastSeenAt ?: LocalDateTime.MIN) >=
                (selected.lastSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) } ?: LocalDateTime.MIN)
        }) throw CrowdStrikeIdentityConflict("STALE_IDENTITY_OBSERVATION", "An older or tied Falcon device cannot replace the current device")
        val sameMachine = storedWinner != null && current.size == 1 && records.size == 1 &&
            sameIdentityValue(storedWinner.sourceHostname, selected.hostname) &&
            sameIdentityValue(storedWinner.asset.cloudInstanceId, selected.instanceId) &&
            sameIdentityValue(storedWinner.asset.cloudAccountId, selected.cloudAccountId) &&
            sameIdentityValue(storedWinner.asset.adDomain, selected.adDomain)
        val newerObservation = storedWinner?.identityObservedAt?.let { observed > it } == true
        // The new findings fetch has its own observation time. Keep the highest verified contact.
        val retainedContact = storedWinner?.falconLastSeenAt?.takeIf {
            sameMachine && newerObservation && validContact != null && storedWinner.falconFirstSeenAt == incomingFirst &&
                validContact < it
        }
        if (retainedContact == null && current.any { binding -> binding.falconLastSeenAt?.let { prior ->
            incomingContact == null || incomingContact < prior
        } == true }) throw CrowdStrikeIdentityConflict("STALE_IDENTITY_OBSERVATION", "An older Falcon device contact cannot overwrite newer data")
        val renewedEnrollment = sameMachine && newerObservation && validContact != null &&
            selected.instanceId.isNullOrBlank() && selected.cloudAccountId.isNullOrBlank() &&
            storedWinner.falconLastSeenAt?.let { incomingFirst > it } == true &&
            storedWinner.falconFirstSeenAt?.let { incomingFirst > it } == true
        if (storedWinner?.falconFirstSeenAt != null) {
            if (storedWinner.falconFirstSeenAt != incomingFirst && !renewedEnrollment)
                throw CrowdStrikeIdentityConflict("ENROLLMENT_MISMATCH", "Falcon enrollment timestamp changed for an existing device",
                    storedWinner.asset.id, storedWinner.asset.cloudInstanceId, selected.instanceId, selected.aid, storedWinner.asset.updatedAt)
        }
        val canonical = storedWinner?.asset?.let { winner -> locked.first { it.id == winner.id } }
            ?: locked.singleOrNull()
            ?: locked.firstOrNull { it.cloudInstanceId.equals(selected.instanceId, ignoreCase = true) }
            ?: locked.firstOrNull()
        val duplicates = locked.filter { it.id != canonical?.id }
        if (!duplicates.all { duplicate ->
            val bindings = current.filter { it.asset.id == duplicate.id }
            if (bindings.isNotEmpty()) bindings.all { binding -> selection.superseded.any { it.aid == binding.crowdStrikeAid } }
            else duplicate.owner == com.secman.constants.AssetOwners.CROWDSTRIKE_IMPORT &&
                !duplicate.cloudInstanceId.isNullOrBlank() && selection.superseded.any {
                    it.instanceId.equals(duplicate.cloudInstanceId, ignoreCase = true)
                }
        }) throw CrowdStrikeIdentityConflict("DUPLICATE_ASSET_CONFLICT",
            "Duplicate assets do not have proven superseded Falcon identities", instanceId = selected.instanceId, aid = selected.aid)
        if (canonical != null && canonical.id != foreignCorrection?.id && !canonical.cloudInstanceId.isNullOrBlank() &&
            !canonical.cloudInstanceId.equals(selected.instanceId, ignoreCase = true)) {
            if (selected.instanceId.isNullOrBlank()) throw CrowdStrikeIdentityConflict("INCOMPLETE_IDENTITY",
                "Missing replacement cloud instance metadata", canonical.id, canonical.cloudInstanceId, selected.instanceId, selected.aid, canonical.updatedAt)
            if (!(storedWinner?.asset?.id == canonical.id ||
                current.any { it.asset.id == canonical.id && it.crowdStrikeAid in selection.superseded.map { old -> old.aid } } ||
                selection.superseded.any { !it.instanceId.isNullOrBlank() && it.instanceId.equals(canonical.cloudInstanceId, ignoreCase = true) }))
                throw CrowdStrikeIdentityConflict("INSTANCE_IDENTITY_CONFLICT", "Unverified cloud instance replacement",
                    canonical.id, canonical.cloudInstanceId, selected.instanceId, selected.aid, canonical.updatedAt)
        }
        return Replacement(canonical, duplicates, canonical != null &&
            (renewedEnrollment || current.filter { it.asset.id == canonical.id }.let { bindings ->
                bindings.size != 1 || bindings.singleOrNull()?.crowdStrikeAid != selected.aid ||
                    bindings.singleOrNull()?.falconFirstSeenAt == null
            }), canonical?.cloudInstanceId?.takeIf { changingInstance }, relocatedBindings, preservedHistoricalAids,
            retainedContact = retainedContact,
            foreignIdentityCleared = canonical != null && canonical.id == foreignCorrection?.id)
    }

    /** Every condition must hold; anything missing keeps the ordinary rejection codes. */
    private fun verifiesForeignIdentity(binding: CrowdStrikeAssetIdentity, selection: CrowdStrikeDeviceSelection): Boolean {
        val selected = selection.selected
        val rejected = selected.rejectedCloudIdentity ?: return false
        val asset = binding.asset
        fun clearable(stored: String?, reported: String?) = stored.isNullOrBlank() || sameIdentityValue(stored, reported)
        val observed = LocalDateTime.ofInstant(selection.observedAt, ZoneOffset.UTC)
        return selected.instanceId.isNullOrBlank() && selected.cloudAccountId.isNullOrBlank() &&
            isForeignEc2Hardware(selected.serviceProvider, rejected.systemManufacturer) &&
            (!asset.cloudInstanceId.isNullOrBlank() || !asset.cloudAccountId.isNullOrBlank()) &&
            clearable(asset.cloudInstanceId, rejected.instanceId) && clearable(asset.cloudAccountId, rejected.cloudAccountId) &&
            binding.falconFirstSeenAt != null && binding.falconFirstSeenAt == selected.firstSeen?.toFalconEnrollmentTime() &&
            sameIdentityValue(asset.adDomain, selected.adDomain) &&
            binding.identityObservedAt?.let { observed > it } == true &&
            identityRepository.findByAssetIdIn(listOf(requireNotNull(asset.id))).singleOrNull()?.crowdStrikeAid == selected.aid
    }

    /**
     * The persistent AID that already absorbed this instance's bootstrap sensor, or null.
     * Falcon keeps listing a bootstrap AID after its machine roams on; importing it again
     * would create a phantom asset or collide with the machine's binding. Evidence must
     * still hold: the successor has reported more recently. Enrollment order is not
     * evidence; a fresh machine's persistent AID enrolls seconds after its bootstrap.
     */
    fun supersedingEnrollment(selection: CrowdStrikeDeviceSelection): String? {
        val selected = selection.selected
        val instanceId = selected.instanceId?.takeIf(String::isNotBlank) ?: return null
        val lastSeen = selected.lastSeen ?: return null
        return entityManager.createNativeQuery("""
            SELECT h.superseded_by FROM crowdstrike_enrollment_history h
            JOIN crowdstrike_asset_identity i ON i.crowdstrike_aid = h.superseded_by
            WHERE h.crowdstrike_aid = :aid AND LOWER(h.instance_id) = LOWER(:instance)
              AND i.falcon_last_seen_at > :lastSeen
            LIMIT 1
        """).setParameter("aid", selected.aid).setParameter("instance", instanceId)
            .setParameter("lastSeen", LocalDateTime.ofInstant(lastSeen, ZoneOffset.UTC))
            .resultList.firstOrNull() as String?
    }

    companion object {
        private val EC2_ID = Regex("i-(?:[0-9a-f]{8}|[0-9a-f]{17})")
        private val AZURE_ID = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)

        private fun sameIdentityValue(stored: String?, incoming: String?): Boolean =
            stored.orEmpty().trim().equals(incoming.orEmpty().trim(), ignoreCase = true)

        private fun isAzureMove(asset: Asset, device: CrowdStrikeDeviceRecord): Boolean =
            device.serviceProvider.equals("AZURE", ignoreCase = true) &&
                listOf(asset.cloudInstanceId, asset.cloudAccountId, device.instanceId, device.cloudAccountId)
                    .all { it?.matches(AZURE_ID) == true }

        private fun verifiesAzureMove(binding: CrowdStrikeAssetIdentity, device: CrowdStrikeDeviceRecord,
            observedAt: java.time.Instant): Boolean {
            val contact = device.lastSeen?.takeIf { it.isBefore(observedAt) } ?: return false
            return isAzureMove(binding.asset, device) &&
                sameIdentityValue(binding.sourceHostname, device.hostname) &&
                sameIdentityValue(binding.asset.adDomain, device.adDomain) &&
                binding.falconLastSeenAt?.let { LocalDateTime.ofInstant(contact, ZoneOffset.UTC) > it } == true &&
                binding.identityObservedAt?.let { LocalDateTime.ofInstant(observedAt, ZoneOffset.UTC) > it } == true
        }

        internal fun requireFreshObservation(
            bindings: List<CrowdStrikeAssetIdentity>,
            selection: CrowdStrikeDeviceSelection,
            changingInstance: Boolean
        ) {
            val selected = selection.selected
            val storedWinner = bindings.firstOrNull { it.crowdStrikeAid == selected.aid }
            val observed = LocalDateTime.ofInstant(selection.observedAt, ZoneOffset.UTC)
            require(!selection.observedAt.isAfter(java.time.Instant.now().plusSeconds(60))) { "Future identity observation" }
            if (bindings.any { it.identityObservedAt?.let { prior -> prior > observed || (changingInstance && prior == observed) } == true } ||
                (changingInstance && storedWinner?.falconLastSeenAt?.let { prior ->
                    selected.lastSeen == null || LocalDateTime.ofInstant(selected.lastSeen, ZoneOffset.UTC) < prior
                } == true)) {
                throw CrowdStrikeIdentityConflict("STALE_IDENTITY_OBSERVATION", "An older Falcon identity observation cannot replace newer data",
                    storedWinner?.asset?.id, storedWinner?.asset?.cloudInstanceId, selected.instanceId)
            }
        }
    }

    internal fun lockIdentity(selection: CrowdStrikeDeviceSelection) {
        val records = listOf(selection.selected) + selection.superseded
        val stored = identityRepository.findByCrowdStrikeAidIn(records.map { it.aid })
        val keys = (records.flatMap { device ->
            listOf("hostname:" + device.hostname.trim().lowercase(), "aid:" + device.aid) +
                listOfNotNull(device.instanceId?.takeIf(String::isNotBlank)?.let {
                    "instance:${it.trim().lowercase()}"
                })
        } + stored.map { "hostname:" + (it.asset.crowdStrikeHostname ?: it.asset.name).trim().lowercase() } + stored.mapNotNull { it.asset.cloudInstanceId?.takeIf(String::isNotBlank)?.let { id -> "instance:${id.trim().lowercase()}" } })
            .map { key -> java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) } }.distinct().sorted()
        keys.forEach { key ->
            entityManager.createNativeQuery("INSERT INTO crowdstrike_identity_lock (identity_key) VALUES (:key) ON DUPLICATE KEY UPDATE identity_key = VALUES(identity_key)")
                .setParameter("key", key).executeUpdate()
            entityManager.createNativeQuery("SELECT identity_key FROM crowdstrike_identity_lock WHERE identity_key = :key FOR UPDATE")
                .setParameter("key", key).singleResult
        }
        // The pre-lock lookup can be cached by Hibernate while another import commits.
        stored.sortedBy { it.asset.id }.forEach { binding ->
            val asset = entityManager.find(Asset::class.java, binding.asset.id, LockModeType.PESSIMISTIC_WRITE)
                ?: error("Falcon replacement candidate disappeared")
            entityManager.refresh(asset)
            entityManager.refresh(binding)
        }
    }

    private fun clearForeignIdentity(asset: Asset, selection: CrowdStrikeDeviceSelection, actor: String) {
        val selected = selection.selected
        val safeActor = actor.replace('\r', '_').replace('\n', '_').take(255)
        entityManager.persist(com.secman.domain.CrowdStrikeInstanceTransition(
            assetId = requireNotNull(asset.id), crowdStrikeAid = selected.aid,
            formerInstanceId = asset.cloudInstanceId ?: requireNotNull(selected.rejectedCloudIdentity).instanceId,
            instanceId = null, cloudAccountId = asset.cloudAccountId, adDomain = selected.adDomain,
            falconFirstSeenAt = requireNotNull(selected.firstSeen).toFalconEnrollmentTime(),
            falconLastSeenAt = selected.lastSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) },
            observedAt = LocalDateTime.ofInstant(selection.observedAt, ZoneOffset.UTC),
            actor = safeActor, reason = "FOREIGN_EC2_IDENTITY_CLEARED"))
        asset.cloudInstanceId = null
        asset.cloudAccountId = null
        assetRepository.update(asset)
        log.info("Falcon foreign EC2 identity actor={} assetId={} aid={} outcome=cleared-in-import-transaction",
            safeActor, asset.id, selected.aid)
    }

    private fun canDeleteDuplicate(asset: Asset): Boolean {
        if (asset.manualCreator != null || asset.scanUploader != null ||
            asset.owner != com.secman.constants.AssetOwners.CROWDSTRIKE_IMPORT || asset.workgroups.isNotEmpty()) return false
        val linked = entityManager.createNativeQuery("""
            SELECT (SELECT COUNT(*) FROM integration_subject WHERE asset_id = :id)
                 + (SELECT COUNT(*) FROM vulnerability WHERE asset_id = :id AND source <> :source)
                 + (SELECT COUNT(*) FROM asset_tag WHERE asset_id = :id)
                 + (SELECT COUNT(*) FROM application_register_asset WHERE asset_id = :id)
                 + (SELECT COUNT(*) FROM risk WHERE asset_id = :id)
                 + (SELECT COUNT(*) FROM risk_assessment WHERE asset_id = :id)
                 + (SELECT COUNT(*) FROM demand WHERE existing_asset_id = :id)
                 + (SELECT COUNT(*) FROM scan_result WHERE asset_id = :id)
        """).setParameter("id", asset.id).setParameter("source", com.secman.constants.VulnerabilitySources.CROWDSTRIKE).singleResult as Number
        return linked.toLong() == 0L
    }

    fun finish(asset: Asset, replacement: Replacement, selection: CrowdStrikeDeviceSelection, actor: String) {
        replacement.relocatedBindings.forEach { binding ->
            val device = selection.superseded.first { it.aid == binding.crowdStrikeAid }
            entityManager.persist(com.secman.domain.CrowdStrikeInstanceTransition(
                assetId = requireNotNull(binding.asset.id), crowdStrikeAid = binding.crowdStrikeAid,
                formerInstanceId = requireNotNull(binding.asset.cloudInstanceId), instanceId = requireNotNull(device.instanceId),
                cloudAccountId = requireNotNull(device.cloudAccountId), adDomain = device.adDomain,
                falconFirstSeenAt = requireNotNull(binding.falconFirstSeenAt),
                falconLastSeenAt = device.lastSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) },
                observedAt = LocalDateTime.ofInstant(selection.observedAt, ZoneOffset.UTC),
                actor = actor.replace('\r', '_').replace('\n', '_').take(255), reason = "SUPERSEDED_ENROLLMENT_MOVED"))
            identityRepository.delete(binding)
        }
        val formerSubscriptionAsset = replacement.azureSubscriptionMove?.asset
        (replacement.relocatedBindings.map { it.asset } + listOfNotNull(formerSubscriptionAsset)).distinctBy { it.id }.forEach { retired ->
            // Keep the former machine and all inventory relationships. Its moved agent
            // no longer supplies a current vulnerability or installed-product snapshot.
            entityManager.createNativeQuery("DELETE FROM vulnerability WHERE asset_id = :id AND source = :source")
                .setParameter("id", retired.id).setParameter("source", com.secman.constants.VulnerabilitySources.CROWDSTRIKE).executeUpdate()
            installedProductRepository.deleteByAssetId(requireNotNull(retired.id))
            entityManager.createNativeQuery("UPDATE crowdstrike_snapshot SET active = 0 WHERE asset_id = :id")
                .setParameter("id", retired.id).executeUpdate()
            log.info("Falcon moved enrollment actor={} assetId={} destinationAssetId={} outcome=retired-binding-inventory-preserved",
                actor.replace('\r', '_').replace('\n', '_'), retired.id, asset.id)
        }
        replacement.formerInstanceId?.let { former ->
            val selected = selection.selected
            entityManager.persist(com.secman.domain.CrowdStrikeInstanceTransition(
                assetId = requireNotNull((formerSubscriptionAsset ?: asset).id), crowdStrikeAid = selected.aid, formerInstanceId = former,
                instanceId = requireNotNull(selected.instanceId), cloudAccountId = requireNotNull(selected.cloudAccountId),
                adDomain = selected.adDomain, falconFirstSeenAt = requireNotNull(selected.firstSeen).toFalconEnrollmentTime(),
                falconLastSeenAt = selected.lastSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) },
                observedAt = LocalDateTime.ofInstant(selection.observedAt, ZoneOffset.UTC),
                actor = actor.replace('\r', '_').replace('\n', '_').take(255),
                reason = if (formerSubscriptionAsset != null) "AZURE_SUBSCRIPTION_MOVE" else "SAME_ENROLLMENT_INSTANCE_CHANGE"))
            log.info("Falcon instance change actor={} assetId={} formerInstanceId={} instanceId={} outcome=staged-in-import-transaction",
                actor.replace('\r', '_').replace('\n', '_'), asset.id,
                former.replace('\r', '_').replace('\n', '_'), selected.instanceId)
        }
        if (replacement.foreignIdentityCleared) clearForeignIdentity(asset, selection, actor)
        // Historical evidence is separate from the single current binding used for matching.
        (listOf(selection.selected) + selection.superseded).filterNot {
            it.aid in replacement.preservedHistoricalAids
        }.forEach { device ->
            entityManager.createNativeQuery("""
                INSERT INTO crowdstrike_enrollment_history
                    (crowdstrike_aid, asset_id, hostname, instance_id, cloud_account_id, product_type,
                     falcon_first_seen_at, falcon_last_seen_at, superseded_by, observed_at)
                VALUES (:aid, :assetId, :hostname, :instanceId, :accountId, :productType,
                        :firstSeen, :lastSeen, :supersededBy, UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE asset_id=VALUES(asset_id), hostname=VALUES(hostname),
                    instance_id=VALUES(instance_id), cloud_account_id=VALUES(cloud_account_id),
                    product_type=VALUES(product_type), falcon_first_seen_at=VALUES(falcon_first_seen_at),
                    falcon_last_seen_at=VALUES(falcon_last_seen_at), superseded_by=VALUES(superseded_by),
                    observed_at=VALUES(observed_at)
            """).setParameter("aid", device.aid).setParameter("assetId", asset.id)
                .setParameter("hostname", device.hostname).setParameter("instanceId", device.instanceId)
                .setParameter("accountId", device.cloudAccountId).setParameter("productType", device.productType)
                .setParameter("firstSeen", device.firstSeen?.toFalconEnrollmentTime())
                .setParameter("lastSeen", replacement.retainedContact?.takeIf { device.aid == selection.selected.aid }
                    ?: device.lastSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) })
                .setParameter("supersededBy", selection.selected.aid.takeIf { it != device.aid })
                .executeUpdate()
        }
        val operationId = UUID.randomUUID().toString()
        replacement.duplicates.forEach { duplicate ->
            identityRepository.findByAssetIdIn(listOf(requireNotNull(duplicate.id))).forEach(identityRepository::delete)
            entityManager.flush()
            if (canDeleteDuplicate(duplicate)) {
                cascadeDeleteService.deleteAsset(requireNotNull(duplicate.id), actor, bulkOperationId = operationId)
            } else {
                entityManager.createNativeQuery("DELETE FROM vulnerability WHERE asset_id = :id AND source = :source")
                    .setParameter("id", duplicate.id).setParameter("source", com.secman.constants.VulnerabilitySources.CROWDSTRIKE).executeUpdate()
                installedProductRepository.deleteByAssetId(requireNotNull(duplicate.id))
                entityManager.createNativeQuery("UPDATE crowdstrike_snapshot SET active = 0 WHERE asset_id = :id")
                    .setParameter("id", duplicate.id).executeUpdate()
                log.info("Falcon duplicate actor={} assetId={} outcome=retired-findings-inventory-preserved",
                    actor.replace('\r', '_').replace('\n', '_'), duplicate.id)
            }
        }
        if (replacement.snapshotChanged) installedProductRepository.deleteByAssetId(requireNotNull(asset.id))
        val bindings = identityRepository.findByAssetIdIn(listOf(requireNotNull(asset.id)))
        bindings.filter { it.crowdStrikeAid != selection.selected.aid }.forEach(identityRepository::delete)
        val now = LocalDateTime.now()
        val winner = bindings.firstOrNull { it.crowdStrikeAid == selection.selected.aid }
            ?: replacement.azureSubscriptionMove?.also { it.asset = asset }
            ?: CrowdStrikeAssetIdentity(asset = asset, crowdStrikeAid = selection.selected.aid,
                sourceHostname = selection.selected.hostname)
        winner.sourceHostname = selection.selected.hostname
        winner.lastSeenAt = now
        winner.falconFirstSeenAt = requireNotNull(selection.selected.firstSeen).toFalconEnrollmentTime()
        winner.identityObservedAt = LocalDateTime.ofInstant(selection.observedAt, ZoneOffset.UTC)
        winner.falconLastSeenAt = listOfNotNull(winner.falconLastSeenAt,
            selection.selected.lastSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) }).maxOrNull()
        identityRepository.save(winner)
        log.info("Falcon replacement actor={} assetId={} selectedAid={} firstSeen={} lastSeen={} retiredAids={} deletedAssetIds={} outcome=staged-in-import-transaction",
            actor.replace('\r', '_').replace('\n', '_'), asset.id, winner.crowdStrikeAid,
            winner.falconFirstSeenAt, winner.falconLastSeenAt, selection.superseded.map { it.aid },
            replacement.duplicates.map { it.id })
    }
}

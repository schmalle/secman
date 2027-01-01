package com.secman.service.awsip

import com.secman.domain.Asset
import com.secman.domain.AwsPublicIp
import com.secman.domain.NetworkZone
import com.secman.domain.User
import com.secman.repository.AwsPublicIpRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.Instant

/** Loads the register, plans, and writes the plan, all in one transaction. */
@Singleton
open class AwsPublicIpApplier(private val repository: AwsPublicIpRepository) {
    /** The loaded rows and their assets. */
    private class Register(val rows: Map<Long, AwsPublicIp>, val assets: MutableMap<Long, Asset>)

    /** A null [creator] makes it a preview. */
    @Transactional
    open fun run(file: ParsedFile, allowMassRetire: Boolean, creator: User?): AwsIpPlan {
        val rows = repository.forAccountsOrIps(file.accounts.keys, file.accounts.values.flatMap { it.addresses.keys }.toSet())
        val assets = repository.assets(rows.map { it.assetId })
        val named = repository.assetsNamed(file.accounts.values.flatMap { it.addresses.keys }.toSet())
        val plan = AwsPublicIpPlanner.plan(
            file, rows.map { snapshot(it, assets.getValue(it.assetId)) }, allowMassRetire, candidates(named))
        if (creator != null && !plan.blocked) {
            val known = (assets + named.associateBy { it.id!! }).toMutableMap()
            apply(plan, Register(rows.associateBy { it.id!! }, known), creator)
        }
        return plan
    }

    private fun candidates(named: List<Asset>): List<NamedAsset> {
        val registered = repository.byAssetIds(named.map { it.id!! }).associate { it.assetId to it.id }
        return named.map {
            NamedAsset(it.id!!, it.name, it.crowdStrikeManaged, it.cloudAccountId, it.owner, registered[it.id])
        }
    }

    private fun snapshot(row: AwsPublicIp, asset: Asset) = RegisterRow(row.id!!, row.ip, row.accountId, row.label,
        row.scannable, asset.owner, row.importedOwner, row.sourceObservedAt, row.retiredAt != null)

    private fun apply(plan: AwsIpPlan, register: Register, creator: User) {
        val now = Instant.now()
        plan.changes.forEach { change ->
            if (change.action == AwsIpAction.RETIRE) retire(register, change.rowId!!, change.observedAt, now)
            change.previousRowId?.takeIf { change.action == AwsIpAction.MOVE }
                ?.let { retire(register, it, change.previousObservedAt, now) }
        }
        // Retired rows must reach the database first: an address has one active row and names are looked up.
        repository.flush()
        val written = plan.changes.filter { it.action != AwsIpAction.RETIRE && it.action != AwsIpAction.CONFLICT }
        val taken = repository.assetsNamed(written.map { it.ip }).map { it.name.lowercase() }.toSet()
        written.forEach { change ->
            val row = change.rowId?.let(register.rows::getValue)
            if (row == null) create(change, register, change.ip in taken, creator, now)
            else update(change, row, register.assets.getValue(row.assetId), change.ip in taken, now)
        }
    }

    private fun retire(register: Register, rowId: Long, observedAt: Instant?, now: Instant) {
        val row = register.rows.getValue(rowId)
        val asset = register.assets.getValue(row.assetId)
        repository.lock(asset)
        row.lastImportedAt = now
        observedAt?.let { row.sourceObservedAt = it }
        row.retiredAt = now
        // Renamed so that a lookup by the address cannot hit the released one.
        if (asset.name.equals(row.ip, ignoreCase = true)) asset.name = retiredName(row)
        asset.networkZone = NetworkZone.UNKNOWN
        repository.endPqc(row.assetId, now)
    }

    private fun update(change: PlannedChange, row: AwsPublicIp, asset: Asset, nameTaken: Boolean, now: Instant) {
        if (row.retiredAt != null) {
            row.retiredAt = null
            if (asset.name == retiredName(row))
                asset.name = if (nameTaken) suffixedName(row.ip, row.accountId) else row.ip
            asset.networkZone = NetworkZone.EXTERNAL
        }
        row.label = change.label
        row.scannable = change.scannable
        row.importedOwner = change.importedOwner
        row.sourceObservedAt = change.observedAt!!
        row.lastImportedAt = now
        change.owner?.let { if (asset.owner != it) asset.owner = it }
        if (asset.uri.isNullOrBlank()) asset.uri = uri(row.ip)
    }

    private fun create(change: PlannedChange, register: Register, nameTaken: Boolean, creator: User, now: Instant) {
        val asset = change.adoptAssetId?.let(register.assets::getValue)?.also { adopt(it, change) }
            ?: newAsset(change, nameTaken, creator)
        repository.persist(AwsPublicIp(assetId = asset.id!!, ip = change.ip, accountId = change.accountId,
            label = change.label, scannable = change.scannable, importedOwner = change.importedOwner,
            sourceObservedAt = change.observedAt!!, firstImportedAt = now, lastImportedAt = now))
    }

    private fun adopt(asset: Asset, change: PlannedChange) {
        // The address is internet facing whatever was recorded before.
        if (asset.networkZone != NetworkZone.DMZ) asset.networkZone = NetworkZone.EXTERNAL
        if (asset.cloudAccountId.isNullOrBlank()) asset.cloudAccountId = change.accountId
        if (asset.ip.isNullOrBlank()) asset.ip = change.ip
        if (asset.uri.isNullOrBlank()) asset.uri = uri(change.ip)
        change.owner?.let { asset.owner = it }
    }

    /** Neither lastSeen nor an observation time: an import is not an observation. */
    private fun newAsset(change: PlannedChange, nameTaken: Boolean, creator: User): Asset {
        val asset = Asset(name = if (nameTaken) suffixedName(change.ip, change.accountId) else change.ip,
            type = "Public IP", ip = change.ip, ipAddresses = mutableSetOf(change.ip), uri = uri(change.ip),
            owner = change.owner!!, cloudAccountId = change.accountId, networkZone = NetworkZone.EXTERNAL)
        asset.manualCreator = creator
        repository.persist(asset)
        return asset
    }

    private fun uri(ip: String) = if (':' in ip) "https://[$ip]/" else "https://$ip/"
    private fun suffixedName(ip: String, accountId: String) = "$ip (AWS $accountId)"
    private fun retiredName(row: AwsPublicIp) = "${row.ip} (retired ${row.accountId})"
}

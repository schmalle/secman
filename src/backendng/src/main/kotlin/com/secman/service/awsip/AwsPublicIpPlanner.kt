package com.secman.service.awsip

import com.secman.dto.AwsIpCounts
import com.secman.dto.AwsIpIssue
import com.secman.util.PLACEHOLDER_OWNER
import java.time.Instant

/** A register row as the planner sees it; [owner] is the current owner of its asset. */
data class RegisterRow(
    val id: Long,
    val ip: String,
    val accountId: String,
    val label: String?,
    val scannable: Boolean,
    val owner: String,
    val importedOwner: String?,
    val sourceObservedAt: Instant,
    val retired: Boolean
)

/** An existing asset named like an address of the file: a candidate for adoption. */
data class NamedAsset(
    val assetId: Long,
    val name: String,
    val crowdStrikeManaged: Boolean,
    val cloudAccountId: String?,
    val owner: String,
    /** Set when the asset already belongs to a register entry. */
    val registerRowId: Long?
)

/** UNCHANGED only refreshes timestamps and is not reported. */
enum class AwsIpAction { CREATE, UPDATE, REACTIVATE, MOVE, RETIRE, CONFLICT, UNCHANGED }

/** One step of a plan. [rowId] is the row of [accountId]; [previousRowId] the one a move retires. */
data class PlannedChange(
    val action: AwsIpAction,
    val ip: String,
    val accountId: String,
    val owner: String?,
    val label: String?,
    val scannable: Boolean,
    val rowId: Long? = null,
    val previousRowId: Long? = null,
    val previousAccountId: String? = null,
    /** New source timestamp of the row of [accountId]; null keeps it. */
    val observedAt: Instant? = null,
    val previousObservedAt: Instant? = null,
    val importedOwner: String? = null,
    /** The existing asset a new register entry takes over instead of creating one. */
    val adoptAssetId: Long? = null
)

/** What an apply would do, and whether the brake stops it. */
data class AwsIpPlan(
    val changes: List<PlannedChange>,
    val issues: List<AwsIpIssue>,
    val counts: AwsIpCounts,
    val blocked: Boolean,
    val blockReason: String?
)

/** Pure: the same plan serves the preview and the apply. */
object AwsPublicIpPlanner {
    private const val BRAKE_MIN = 10
    private const val BRAKE_SHARE = 0.2

    /** Lookups and results of one planning pass. */
    private class Context(val file: ParsedFile, rows: List<RegisterRow>) {
        private val watermarks = rows.groupBy { it.accountId }.mapValues { (_, r) -> r.maxOf { it.sourceObservedAt } }
        val older = file.accounts.values.filter { a -> watermarks[a.accountId]?.let { a.observedAt < it } == true }
            .map { it.accountId }.toSet()
        val current = file.accounts.filterKeys { it !in older }
        val byKey = rows.associateBy { it.ip to it.accountId }
        val holders = rows.filter { !it.retired }.associateBy { it.ip }
        val active = rows.filter { !it.retired }
        val issues = file.issues.toMutableList()
        val claims: Map<String, List<Pair<ParsedAccount, ParsedAddress>>> = current.values.flatMap { account ->
            account.addresses.values.filter { fresh(account, it) }.map { account to it }
        }.groupBy { it.second.ip }
        val changes = mutableListOf<PlannedChange>()
        val handled = HashSet<Long>()

        /** A row may carry an older time than its account, so only the address's own register row can outdate it. */
        private fun fresh(account: ParsedAccount, address: ParsedAddress): Boolean {
            val own = byKey[address.ip to account.accountId] ?: return true
            if (address.observedAt >= own.sourceObservedAt) return true
            warn("Address skipped: the register has newer data", address.ip)
            return false
        }

        fun warn(message: String, value: String) {
            issues += AwsIpIssue("WARNING", null, "Elastic IP", message, value)
        }
    }

    /** Claims are resolved before retirements, so a moved address is not also retired. */
    fun plan(
        file: ParsedFile, rows: List<RegisterRow>, allowMassRetire: Boolean, named: List<NamedAsset> = emptyList()
    ): AwsIpPlan {
        val context = Context(file, rows)
        context.older.forEach {
            context.issues += AwsIpIssue("WARNING", null, "Timestamp", "Account skipped: the register has newer data", it)
        }
        context.claims.forEach { (ip, claims) -> resolve(context, ip, claims) }
        retire(context)
        adopt(context, named)
        return finish(context, allowMassRetire)
    }

    /** Newest timestamp wins between the file's claims and the account holding the address. */
    private fun resolve(context: Context, ip: String, claims: List<Pair<ParsedAccount, ParsedAddress>>) {
        val holder = context.holders[ip]
        val competing = holder?.takeIf { h -> claims.none { it.first.accountId == h.accountId } && !released(context, h) }
        val newest = (claims.map { it.second.observedAt } + listOfNotNull(competing?.sourceObservedAt)).max()
        val winners = claims.filter { it.second.observedAt == newest }
        val holderWins = competing?.sourceObservedAt == newest
        if (winners.size + (if (holderWins) 1 else 0) > 1) {
            context.changes += PlannedChange(AwsIpAction.CONFLICT, ip, winners.first().first.accountId, null,
                winners.first().second.label, winners.first().second.scannable, previousAccountId = holder?.accountId)
            context.warn("Claimed by several accounts at the same time; left unchanged", ip)
            holder?.let { context.handled += it.id }
            return
        }
        if (claims.size > 1 || competing != null) context.warn("Listed by several accounts; the newest wins", ip)
        val (account, address) = winners.singleOrNull() ?: return
        context.changes += claim(context, account, address, holder)
    }

    /** A complete newer snapshot of the holder that omits the address gives it up. */
    private fun released(context: Context, holder: RegisterRow): Boolean {
        val account = context.current[holder.accountId] ?: return false
        return !account.hasRejection && holder.ip !in account.addresses && holder.ip !in context.file.unattributed
    }

    private fun claim(context: Context, account: ParsedAccount, address: ParsedAddress, holder: RegisterRow?): PlannedChange {
        val own = context.byKey[address.ip to account.accountId]
        val previous = holder?.takeIf { it.accountId != account.accountId }
        val owner = owner(account.owner, own)
        val importedOwner = account.owner ?: own?.importedOwner
        own?.let { context.handled += it.id }
        previous?.let { context.handled += it.id }
        val action = when {
            previous != null -> AwsIpAction.MOVE
            own == null -> AwsIpAction.CREATE
            own.retired -> AwsIpAction.REACTIVATE
            own.label != address.label || own.scannable != address.scannable || own.owner != owner -> AwsIpAction.UPDATE
            else -> AwsIpAction.UNCHANGED
        }
        return PlannedChange(action, address.ip, account.accountId, owner, address.label, address.scannable,
            rowId = own?.id, previousRowId = previous?.id, previousAccountId = previous?.accountId,
            observedAt = address.observedAt,
            previousObservedAt = previous?.let { context.current[it.accountId]?.observedAt },
            importedOwner = importedOwner)
    }

    /** An owner somebody set stays, and a placeholder never replaces a real one. */
    private fun owner(imported: String?, row: RegisterRow?): String {
        if (row == null) return imported ?: PLACEHOLDER_OWNER
        val replaceable = row.owner == PLACEHOLDER_OWNER || row.owner == row.importedOwner
        return if (imported != null && replaceable) imported else row.owner
    }

    private fun retire(context: Context) {
        context.active.forEach { row ->
            val account = context.current[row.accountId] ?: return@forEach
            if (account.hasRejection || row.id in context.handled) return@forEach
            if (row.ip in account.addresses || row.ip in context.file.unattributed) return@forEach
            context.changes += PlannedChange(AwsIpAction.RETIRE, row.ip, row.accountId, row.owner, row.label,
                row.scannable, rowId = row.id, observedAt = account.observedAt)
        }
    }

    /** Exactly one free asset named like the address is used instead of a new one. */
    private fun adopt(context: Context, named: List<NamedAsset>) {
        val retiring = context.changes.mapNotNull {
            if (it.action == AwsIpAction.RETIRE) it.rowId else it.previousRowId.takeIf { _ -> it.action == AwsIpAction.MOVE }
        }.toSet()
        val byName = named.groupBy { it.name.lowercase() }
        context.changes.replaceAll { change ->
            if (change.rowId != null || (change.action != AwsIpAction.CREATE && change.action != AwsIpAction.MOVE))
                return@replaceAll change
            // An asset this plan retires is renamed before anything is created.
            val sameName = byName[change.ip].orEmpty().filter { it.registerRowId == null || it.registerRowId !in retiring }
            val asset = sameName.singleOrNull()?.takeIf {
                it.registerRowId == null && !it.crowdStrikeManaged &&
                    (it.cloudAccountId.isNullOrBlank() || it.cloudAccountId == change.accountId)
            } ?: return@replaceAll change
            context.warn("An existing asset will be used for this address", change.ip)
            val owner = if (asset.owner == PLACEHOLDER_OWNER) change.importedOwner ?: PLACEHOLDER_OWNER else asset.owner
            change.copy(adoptAssetId = asset.assetId, owner = owner)
        }
    }

    private fun finish(context: Context, allowMassRetire: Boolean): AwsIpPlan {
        val byAction = context.changes.groupingBy { it.action }.eachCount()
        fun count(action: AwsIpAction) = byAction[action] ?: 0
        val retired = count(AwsIpAction.RETIRE)
        val inFile = context.active.count { it.accountId in context.file.accounts }
        val blocked = !allowMassRetire && retired > BRAKE_MIN && retired > inFile * BRAKE_SHARE
        val counts = AwsIpCounts(
            created = count(AwsIpAction.CREATE), updated = count(AwsIpAction.UPDATE),
            unchanged = count(AwsIpAction.UNCHANGED), reactivated = count(AwsIpAction.REACTIVATE),
            moved = count(AwsIpAction.MOVE), retired = retired, conflicts = count(AwsIpAction.CONFLICT),
            rejected = context.file.rejected, skippedOlder = context.older.size,
            notScannable = context.changes.count {
                !it.scannable && it.action != AwsIpAction.RETIRE && it.action != AwsIpAction.CONFLICT
            },
            warnings = context.issues.count { it.level == "WARNING" })
        val reason = "$retired of $inFile active addresses would be retired. Check that the file is complete."
        return AwsIpPlan(context.changes, context.issues, counts, blocked, reason.takeIf { blocked })
    }
}

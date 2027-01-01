package com.secman.service

import com.secman.domain.Asset
import com.secman.repository.AssetRepository
import com.secman.repository.AwsPublicIpRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional

/** Which existing asset a scanned host belongs to; shared by the nmap and masscan imports. */
@Singleton
@Transactional
open class ScanAssetLookup(private val assets: AssetRepository, private val register: AwsPublicIpRepository) {
    /**
     * Several assets can carry one address after a move. A released one never receives results, and while
     * an account holds the address only its own known server or register asset does.
     */
    open fun byIp(ip: String): Asset? {
        val active = register.forAccountsOrIps(emptyList(), listOf(ip)).firstOrNull { it.retiredAt == null }
        val candidates = assets.findByIp(ip).sortedBy { it.id }
        val registered = register.byAssetIds(candidates.map { it.id!! }).associateBy { it.assetId }
        val usable = candidates.filter { registered[it.id]?.retiredAt == null }
        if (active == null) return usable.firstOrNull()
        return usable.firstOrNull {
            it.id !in registered && (it.cloudAccountId.isNullOrBlank() || it.cloudAccountId == active.accountId)
        } ?: assets.findById(active.assetId).orElse(null)
    }

    open fun byHostname(hostname: String): Asset? =
        assets.findByNameIgnoreCase(hostname)?.takeIf { register.retiredAmong(listOf(it.id!!)).isEmpty() }
}

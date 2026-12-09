package com.secman.service

import com.secman.dto.IsmsAssetCategorySuggestion
import com.secman.dto.IsmsAssetSuggestions
import com.secman.dto.IsmsAssetTypeCount
import com.secman.repository.AssetRepository
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton

/**
 * Suggests system categories for chapter 4.4 from the asset inventory, without AI. The asset ids come
 * from [AssetFilterService], so the figures cover only what the caller may see; the answer holds counts
 * and asset type names, never an asset name, address or owner.
 */
@Singleton
open class IsmsScopeAssetSuggestionService(
    private val assetFilter: AssetFilterService,
    private val assetRepository: AssetRepository,
    private val registers: IsmsScopeRegisterService
) {
    private companion object {
        const val CHUNK = 1000
        const val MAX_CATEGORIES = 20
        val CONTROL_CHARS = Regex("[\\p{Cntrl}]")
    }

    /** Aggregates the caller's accessible assets by type and proposes categories not yet in the register. */
    open fun suggest(authentication: Authentication): IsmsAssetSuggestions {
        val ids = assetFilter.getAccessibleAssetIds(authentication).toList()
        val counts = sortedMapOf<String, Long>()
        val accounts = mutableSetOf<String>()
        val domains = mutableSetOf<String>()
        for (chunk in ids.chunked(CHUNK)) {
            assetRepository.countByTypeForIds(chunk).forEach { row ->
                val type = clean(row[0]?.toString())
                counts.merge(type, (row[1] as Number).toLong(), Long::plus)
            }
            accounts += assetRepository.findDistinctCloudAccountsForIds(chunk)
            domains += assetRepository.findDistinctAdDomainsForIds(chunk).map { it.lowercase() }
        }
        val existing = registers.listSystemCategories().mapTo(mutableSetOf()) { it.name.trim().lowercase() }
        val byType = counts.map { IsmsAssetTypeCount(it.key, it.value) }.sortedByDescending { it.count }
        val categories = byType.filter { it.type.lowercase() !in existing }.take(MAX_CATEGORIES)
            .map { IsmsAssetCategorySuggestion(it.type, "${it.count} assets of type ${it.type} in the inventory you can see") }
        return IsmsAssetSuggestions(ids.size.toLong(), byType, accounts.size, domains.size, categories)
    }

    private fun clean(type: String?): String = CONTROL_CHARS.replace(type.orEmpty(), "").trim().ifEmpty { "Unclassified" }.take(100)
}

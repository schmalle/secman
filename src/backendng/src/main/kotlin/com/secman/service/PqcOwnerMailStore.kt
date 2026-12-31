package com.secman.service

import com.secman.domain.PqcObservation
import com.secman.repository.IntegrationRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.Instant

/** An asset that may need a mail, with the endpoints that make it so. */
data class PqcMailAsset(
    val assetId: Long, val name: String, val owner: String?, val cloudAccountId: String?,
    val endpoints: List<PqcObservation>
)
/** One page of candidates and who was already mailed about them. */
data class PqcMailBatch(val assets: List<PqcMailAsset>, val lastMailed: Map<Pair<Long, String>, Instant>)

/** The short read transaction behind the owner mail, so none is open while SMTP runs. */
@Singleton
open class PqcOwnerMailStore(private val repository: IntegrationRepository) {
    /** Loads endpoints and earlier mail for the whole page at once, not per asset. */
    @Transactional
    open fun batch(afterAssetId: Long, since: Instant, limit: Int): PqcMailBatch {
        val rows = repository.pqcMailCandidates(afterAssetId, since, limit)
        if (rows.isEmpty()) return PqcMailBatch(emptyList(), emptyMap())
        val ids = rows.map { it[0] as Long }
        val endpoints = repository.pqcAffectedEndpoints(ids, since).groupBy { it.assetId }
        val assets = rows.map {
            val id = it[0] as Long
            PqcMailAsset(id, it[1] as String, it[2] as String?, it[3] as String?, endpoints[id].orEmpty())
        }
        return PqcMailBatch(assets, repository.pqcLastMailed(ids))
    }
}

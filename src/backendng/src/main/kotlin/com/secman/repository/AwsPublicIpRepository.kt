package com.secman.repository

import com.secman.domain.Asset
import com.secman.domain.AwsPublicIp
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType

/** A validated filter with the caller's scope. */
data class AwsPublicIpQuery(
    val unscoped: Boolean, val assetIds: Set<Long>, val state: String, val accountId: String,
    val scannable: Boolean?, val search: String
)

/** Closed query templates: callers supply values only, never query fragments. */
private object AwsPublicIpSql {
    const val PAGE = "FROM AwsPublicIp r WHERE (:unscoped = true OR r.assetId IN :assets) " +
        "AND (:state = 'ALL' OR (:state = 'ACTIVE' AND r.retiredAt IS NULL) " +
        "OR (:state = 'RETIRED' AND r.retiredAt IS NOT NULL)) " +
        "AND (:account = '' OR r.accountId = :account) " +
        "AND (:anyScannable = true OR r.scannable = :scannable) " +
        "AND (:search = '' OR LOWER(r.ip) LIKE :search ESCAPE '!' OR r.accountId LIKE :search ESCAPE '!' " +
        "OR EXISTS (SELECT a.id FROM Asset a WHERE a.id = r.assetId AND LOWER(a.owner) LIKE :search ESCAPE '!')) " +
        "ORDER BY r.ip, r.accountId"
    const val COUNT = "SELECT COUNT(r) " +
        "FROM AwsPublicIp r WHERE (:unscoped = true OR r.assetId IN :assets) " +
        "AND (:state = 'ALL' OR (:state = 'ACTIVE' AND r.retiredAt IS NULL) " +
        "OR (:state = 'RETIRED' AND r.retiredAt IS NOT NULL)) " +
        "AND (:account = '' OR r.accountId = :account) " +
        "AND (:anyScannable = true OR r.scannable = :scannable) " +
        "AND (:search = '' OR LOWER(r.ip) LIKE :search ESCAPE '!' OR r.accountId LIKE :search ESCAPE '!' " +
        "OR EXISTS (SELECT a.id FROM Asset a WHERE a.id = r.assetId AND LOWER(a.owner) LIKE :search ESCAPE '!'))"
}

/** Bound, chunked queries of the address register; callers supply the transaction. */
@Singleton
class AwsPublicIpRepository(private val em: EntityManager) {
    private companion object {
        const val CHUNK = 1000
    }

    fun forAccountsOrIps(accounts: Collection<String>, ips: Collection<String>): List<AwsPublicIp> =
        (chunked("FROM AwsPublicIp r WHERE r.accountId IN :values", accounts) +
            chunked("FROM AwsPublicIp r WHERE r.ip IN :values", ips)).distinctBy { it.id }

    private fun chunked(query: String, values: Collection<String>): List<AwsPublicIp> = values.chunked(CHUNK).flatMap {
        em.createQuery(query, AwsPublicIp::class.java).setParameter("values", it).resultList
    }

    /** Tells which of these assets are register entries. */
    fun byAssetIds(assetIds: Collection<Long>): List<AwsPublicIp> = assetIds.chunked(CHUNK).flatMap {
        em.createQuery("FROM AwsPublicIp r WHERE r.assetId IN :ids", AwsPublicIp::class.java)
            .setParameter("ids", it).resultList
    }

    fun retiredAmong(assetIds: Collection<Long>): Set<Long> =
        byAssetIds(assetIds).filter { it.retiredAt != null }.map { it.assetId }.toSet()

    /** Reads the committed state under a row lock: the caller's snapshot may predate a retirement. */
    fun retiredNow(assetId: Long): Boolean = byAssetIds(listOf(assetId)).any {
        em.refresh(it, LockModeType.PESSIMISTIC_WRITE)
        it.retiredAt != null
    }

    /** Taken before a row changes, in the order the run writer locks: asset, then register row. */
    fun lock(asset: Asset) = em.lock(asset, LockModeType.PESSIMISTIC_WRITE)

    fun assets(ids: Collection<Long>): Map<Long, Asset> = ids.chunked(CHUNK).flatMap {
        em.createQuery("FROM Asset a WHERE a.id IN :ids", Asset::class.java).setParameter("ids", it).resultList
    }.associateBy { it.id!! }

    fun assetsNamed(names: Collection<String>): List<Asset> = names.chunked(CHUNK).flatMap {
        em.createQuery("FROM Asset a WHERE a.name IN :names", Asset::class.java).setParameter("names", it).resultList
    }

    /** Assets outside the register that report one of [ips], limited to the caller's scope. */
    fun serversByIp(ips: Collection<String>, unscoped: Boolean, assetIds: Set<Long>): List<Asset> {
        if (ips.isEmpty()) return emptyList()
        return em.createQuery(
            "FROM Asset a WHERE a.ip IN :ips AND (:unscoped = true OR a.id IN :assets) " +
                "AND NOT EXISTS (SELECT r.id FROM AwsPublicIp r WHERE r.assetId = a.id) ORDER BY a.id", Asset::class.java
        ).setParameter("ips", ips).setParameter("unscoped", unscoped).setParameter("assets", assetIds).resultList
    }

    /** Paged at the query, in a stable order. */
    fun page(query: AwsPublicIpQuery, offset: Int, limit: Int): List<AwsPublicIp> {
        val typed = em.createQuery(AwsPublicIpSql.PAGE, AwsPublicIp::class.java)
        return bind(typed, query).setFirstResult(offset).setMaxResults(limit).resultList
    }

    fun total(query: AwsPublicIpQuery): Long =
        bind(em.createQuery(AwsPublicIpSql.COUNT, Long::class.javaObjectType), query).singleResult

    /** Rows of (retired, scannable, count) over the scope. */
    fun stateCounts(unscoped: Boolean, assetIds: Set<Long>): List<Triple<Boolean, Boolean, Long>> = em.createQuery(
        "SELECT CASE WHEN r.retiredAt IS NULL THEN 0 ELSE 1 END, r.scannable, COUNT(r) FROM AwsPublicIp r " +
            "WHERE (:unscoped = true OR r.assetId IN :assets) GROUP BY 1, 2", Array<Any>::class.java
    ).setParameter("unscoped", unscoped).setParameter("assets", assetIds).resultList
        .map { Triple((it[0] as Number).toInt() == 1, it[1] as Boolean, (it[2] as Number).toLong()) }

    private fun <T> bind(query: jakarta.persistence.TypedQuery<T>, filter: AwsPublicIpQuery) = query
        .setParameter("unscoped", filter.unscoped).setParameter("assets", filter.assetIds)
        .setParameter("state", filter.state).setParameter("account", filter.accountId)
        .setParameter("anyScannable", filter.scannable == null).setParameter("scannable", filter.scannable ?: true)
        .setParameter("search", filter.search)

    fun persist(value: Any) = em.persist(value)
    fun flush() = em.flush()

    /** A retired address has no current readiness; the trend history stays. */
    fun endPqc(assetId: Long, now: java.time.Instant) {
        em.createQuery("DELETE FROM PqcObservation o WHERE o.assetId = :asset").setParameter("asset", assetId).executeUpdate()
        em.createQuery("UPDATE PqcStatusPeriod p SET p.endedAt = :now WHERE p.assetId = :asset AND p.endedAt IS NULL")
            .setParameter("asset", assetId).setParameter("now", now).executeUpdate()
    }
}

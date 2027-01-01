package com.secman.repository

import com.secman.domain.*
import com.secman.dto.IntegrationPage
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import java.time.Instant

/** Which assets the per-asset PQC queries return; `rank` below zero means every verdict. */
data class PqcAssetQuery(val unscoped: Boolean, val assetIds: Set<Long>, val search: String?, val rank: Int = -1)
/** One grouped row of the per-asset list. */
data class PqcAssetRow(
    val assetId: Long, val assetName: String, val owner: String?, val cloudAccountId: String?, val rank: Int,
    val endpointCount: Long, val affectedCount: Long, val lastObservedAt: Instant
)

/** Scope and mode of one scan-target read. */
data class ScanTargetQuery(
    val unscoped: Boolean, val assetIds: Set<Long>, val scannerId: Long, val endpointOnly: Boolean,
    val staleHours: Int, val now: Instant,
    val awsIps: String = "include", val includeUnscannable: Boolean = false
)
/** An asset with the subject of its own URL, if any, and the resulting state. */
data class ScanTargetRow(val assetId: Long, val subjectId: Long?, val state: String)

/** Persistence operations used inside the integration services' transactions. */
@Singleton
class IntegrationRepository(private val em: EntityManager) {
    fun invalidateCurrentInventoryCaches() {
        em.createNativeQuery("UPDATE vulnerability_statistics_cache SET valid_until = NULL").executeUpdate()
    }

    fun <T : Any> findMany(type: Class<T>, ids: Collection<Long>): List<T> {
        if (ids.isEmpty()) return emptyList()
        val sql = when (type) {
            Asset::class.java -> "FROM Asset x WHERE x.id IN :ids"
            IntegrationScanner::class.java -> "FROM IntegrationScanner x WHERE x.id IN :ids"
            IntegrationSubject::class.java -> "FROM IntegrationSubject x WHERE x.id IN :ids"
            GithubRepository::class.java -> "FROM GithubRepository x WHERE x.id IN :ids"
            Vulnerability::class.java -> "FROM Vulnerability x WHERE x.id IN :ids"
            IntegrationRun::class.java -> "FROM IntegrationRun x WHERE x.id IN :ids"
            else -> error("Unsupported integration lookup")
        }
        return em.createQuery(sql, type).setParameter("ids", ids).resultList
    }
    fun attachmentMetadata(findingIds: Collection<Long>): List<Array<Any>> {
        if (findingIds.isEmpty()) return emptyList()
        @Suppress("UNCHECKED_CAST")
        return em.createQuery("SELECT a.findingId, a.id, a.fileName, a.contentType FROM IntegrationAttachment a, IntegrationFinding f WHERE a.findingId = f.id AND a.runId = f.lastRunId AND f.id IN :ids ORDER BY a.id")
            .setParameter("ids", findingIds).resultList as List<Array<Any>>
    }
    fun runAttachmentMetadata(runId: Long): List<Array<Any>> {
        @Suppress("UNCHECKED_CAST")
        return em.createQuery("SELECT a.id, a.findingId, a.fileName, a.contentType FROM IntegrationAttachment a WHERE a.runId = :run AND a.findingId IS NOT NULL ORDER BY a.id")
            .setParameter("run", runId).setMaxResults(5000).resultList as List<Array<Any>>
    }
    fun openCounts(subjectIds: Collection<Long>): Map<Long, Long> {
        if (subjectIds.isEmpty()) return emptyMap()
        return em.createQuery("SELECT f.subjectId, COUNT(f) FROM IntegrationFinding f WHERE f.subjectId IN :ids AND f.state = 'OPEN' GROUP BY f.subjectId")
            .setParameter("ids", subjectIds).resultList.associate { row ->
                val values = row as Array<*>
                (values[0] as Long) to (values[1] as Long)
            }
    }
    fun <T : Any> find(type: Class<T>, id: Long): T? = em.find(type, id)
    fun <T : Any> lock(type: Class<T>, id: Long): T? = em.find(type, id, LockModeType.PESSIMISTIC_WRITE)
    fun scannerForSubmission(id: Long): IntegrationScanner? =
        em.find(IntegrationScanner::class.java, id, LockModeType.PESSIMISTIC_READ)
    fun persist(entity: Any) { em.persist(entity) }
    fun remove(entity: Any) { em.remove(entity) }
    fun flush() { em.flush() }

    fun replay(scannerId: Long, subjectId: Long, key: String): IntegrationRun? =
        em.createQuery("FROM IntegrationRun r WHERE r.scannerId = :scanner AND r.subjectId = :subject AND r.runKey = :key", IntegrationRun::class.java)
            .setParameter("scanner", scannerId).setParameter("subject", subjectId).setParameter("key", key).resultList.singleOrNull()

    fun finding(subjectId: Long, externalId: String): IntegrationFinding? =
        em.createQuery("FROM IntegrationFinding f WHERE f.subjectId = :subject AND f.externalId = :external", IntegrationFinding::class.java)
            .setParameter("subject", subjectId).setParameter("external", externalId).resultList.singleOrNull()

    fun webExposure(subjectId: Long): WebExposure? =
        em.createQuery("FROM WebExposure x WHERE x.subjectId = :subject", WebExposure::class.java)
            .setParameter("subject", subjectId).resultList.singleOrNull()

    fun pqcObservation(assetId: Long, host: String, port: Int): PqcObservation? =
        em.createQuery("FROM PqcObservation x WHERE x.assetId = :asset AND x.host = :host AND x.port = :port", PqcObservation::class.java)
            .setParameter("asset", assetId).setParameter("host", host).setParameter("port", port).resultList.singleOrNull()

    fun pqcStatusCounts(unscoped: Boolean, assetIds: Set<Long>): Map<String, Long> = em.createQuery(
        "SELECT x.status, COUNT(x) FROM PqcObservation x WHERE (:unscoped = true OR x.assetId IN :assets) GROUP BY x.status")
        .setParameter("unscoped", unscoped).setParameter("assets", assetIds.ifEmpty { setOf(-1L) }).resultList
        .associate { row -> val values = row as Array<*>; (values[0] as String) to (values[1] as Long) }

    fun pqcVulnerableCertificates(unscoped: Boolean, assetIds: Set<Long>): Long = em.createQuery(
        "SELECT COUNT(x) FROM PqcObservation x WHERE x.certificateQuantumVulnerable = true AND (:unscoped = true OR x.assetId IN :assets)",
        Long::class.javaObjectType).setParameter("unscoped", unscoped).setParameter("assets", assetIds.ifEmpty { setOf(-1L) }).singleResult

    fun pqcLastObserved(unscoped: Boolean, assetIds: Set<Long>): Instant? = em.createQuery(
        "SELECT MAX(x.observedAt) FROM PqcObservation x WHERE (:unscoped = true OR x.assetId IN :assets)", Instant::class.java)
        .setParameter("unscoped", unscoped).setParameter("assets", assetIds.ifEmpty { setOf(-1L) }).singleResult

    /** One row per scanned asset, worst verdict first, grouped, filtered and paged by the database. */
    fun pqcAssetRows(query: PqcAssetQuery, offset: Int, limit: Int): List<PqcAssetRow> =
        em.createQuery(PqcAssetSql.ROWS, Array<Any?>::class.java)
            .setParameter("unscoped", query.unscoped).setParameter("assets", query.assetIds.ifEmpty { setOf(-1L) })
            .setParameter("search", query.search).setParameter("rank", query.rank)
            .setFirstResult(offset).setMaxResults(limit).resultList.map {
                PqcAssetRow(it[0] as Long, it[1] as String, it[2] as String?, it[3] as String?, (it[4] as Number).toInt(),
                    (it[5] as Number).toLong(), (it[6] as Number).toLong(), it[7] as Instant)
            }

    fun pqcAssetCount(query: PqcAssetQuery): Long = em.createQuery(PqcAssetSql.COUNT, Long::class.javaObjectType)
        .setParameter("unscoped", query.unscoped).setParameter("assets", query.assetIds.ifEmpty { setOf(-1L) })
        .setParameter("search", query.search).setParameter("rank", query.rank).singleResult

    /** Which of these assets are in the current (24-hour) inventory. */
    fun currentAssetIdsAmong(ids: Collection<Long>): Set<Long> {
        if (ids.isEmpty()) return emptySet()
        return em.createQuery(PqcAssetSql.CURRENT_AMONG, Long::class.javaObjectType).setParameter("ids", ids).resultList.toSet()
    }

    /** Keyset page of assets whose endpoints observed since [since] make them not or only partly ready. */
    fun pqcMailCandidates(afterAssetId: Long, since: Instant, limit: Int): List<Array<Any?>> =
        em.createQuery(PqcAssetSql.MAIL_CANDIDATES, Array<Any?>::class.java)
            .setParameter("after", afterAssetId).setParameter("since", since).setMaxResults(limit).resultList

    fun pqcAffectedEndpoints(assetIds: Collection<Long>, since: Instant): List<PqcObservation> =
        em.createQuery(PqcAssetSql.AFFECTED_ENDPOINTS, PqcObservation::class.java)
            .setParameter("ids", assetIds).setParameter("since", since).resultList

    /** Latest successful PQC mail per (asset, lower-cased recipient). */
    fun pqcLastMailed(assetIds: Collection<Long>): Map<Pair<Long, String>, Instant> =
        em.createQuery(PqcAssetSql.LAST_MAILED, Array<Any?>::class.java)
            .setParameter("type", NotificationType.PQC_STATUS).setParameter("ids", assetIds).resultList
            .associate { ((it[0] as Long) to (it[1] as String)) to (it[2] as Instant) }

    /** Candidate asset IDs by exact (case-insensitive collation) name, optionally narrowed by AWS account; bounded. */
    fun assetIdsByName(name: String, cloudAccountId: String?): List<Long> = em.createQuery(
        "SELECT a.id FROM Asset a WHERE a.name = :name AND (:account IS NULL OR a.cloudAccountId = :account) ORDER BY a.id",
        Long::class.javaObjectType).setParameter("name", name).setParameter("account", cloudAccountId)
        .setMaxResults(50).resultList

    fun scannerBySystemKey(key: String): IntegrationScanner? = em.createQuery(
        "FROM IntegrationScanner s WHERE s.systemKey = :key", IntegrationScanner::class.java
    ).setParameter("key", key).resultList.singleOrNull()

    fun webComponent(subjectId: Long, componentKey: String): WebComponent? =
        em.createQuery("FROM WebComponent x WHERE x.subjectId = :subject AND x.componentKey = :key", WebComponent::class.java)
            .setParameter("subject", subjectId).setParameter("key", componentKey).resultList.singleOrNull()

    fun openFindingPage(subjectId: Long, afterId: Long): List<IntegrationFinding> =
        em.createQuery("FROM IntegrationFinding f WHERE f.subjectId = :subject AND f.state = 'OPEN' AND f.id > :after ORDER BY f.id", IntegrationFinding::class.java)
            .setParameter("subject", subjectId).setParameter("after", afterId).setMaxResults(500).resultList

    fun openWebComponentPage(subjectId: Long, afterId: Long): List<WebComponent> =
        em.createQuery("FROM WebComponent x WHERE x.subjectId = :subject AND x.state = 'OPEN' AND x.id > :after ORDER BY x.id", WebComponent::class.java)
            .setParameter("subject", subjectId).setParameter("after", afterId).setMaxResults(500).resultList

    fun legacyCandidates(assetId: Long, legacyIds: List<String>): List<Vulnerability> =
        if (legacyIds.isEmpty()) emptyList() else em.createQuery(
            "FROM Vulnerability v WHERE v.asset.id = :asset AND v.vulnerabilityId IN :ids", Vulnerability::class.java
        ).setParameter("asset", assetId).setParameter("ids", legacyIds).setMaxResults(11).resultList

    fun projectionClaimed(id: Long): Boolean = em.createQuery(
        "SELECT COUNT(f) FROM IntegrationFinding f WHERE f.vulnerabilityId = :id", Long::class.javaObjectType
    ).setParameter("id", id).singleResult > 0

    fun legacyIdentityClaimed(assetId: Long, ids: List<String>): Boolean =
        if (ids.isEmpty()) false else em.createQuery(
            "SELECT COUNT(f) FROM IntegrationFinding f, IntegrationSubject s WHERE f.subjectId = s.id AND s.assetId = :asset AND f.projectionKey IN :ids",
            Long::class.javaObjectType
        ).setParameter("asset", assetId).setParameter("ids", ids).singleResult > 0

    fun attachments(findingId: Long, runId: Long): List<IntegrationAttachment> = em.createQuery(
        "FROM IntegrationAttachment a WHERE a.findingId = :finding AND a.runId = :run ORDER BY a.id", IntegrationAttachment::class.java
    ).setParameter("finding", findingId).setParameter("run", runId).setMaxResults(10).resultList

    fun <T : Any> page(type: Class<T>, template: IntegrationPageQuery, params: Map<String, Any?>, page: Int, size: Int): IntegrationPage<T> {
        require(page in 0..100000 && size in 1..100) { "Invalid pagination" }
        val query = em.createQuery(template.select, type)
        val count = em.createQuery(template.count, Long::class.javaObjectType)
        params.forEach { (name, value) -> query.setParameter(name, value); count.setParameter(name, value) }
        val total = count.singleResult
        return IntegrationPage(query.setFirstResult(page * size).setMaxResults(size).resultList,
            total, ((total + size - 1) / size).toInt(), page, size)
    }

    fun count(template: IntegrationCountQuery, assetIds: Set<Long>?): Long {
        val query = em.createQuery(template.sql, Long::class.javaObjectType)
            .setParameter("unscoped", assetIds == null).setParameter("assets", assetIds?.ifEmpty { setOf(-1L) } ?: setOf(-1L))
        if (template in setOf(IntegrationCountQuery.HEALTHY, IntegrationCountQuery.STALE)) query.setParameter("now", java.time.Instant.now())
        return query.singleResult
    }

    fun latestWebExposure(assetIds: Set<Long>): Instant? {
        if (assetIds.isEmpty()) return null
        return em.createQuery(
            "SELECT MAX(x.observedAt) FROM WebExposure x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN :assets",
            Instant::class.java
        ).setParameter("assets", assetIds).singleResult
    }

    fun boundSubject(scannerId: Long, assetId: Long, targetKey: String = ""): IntegrationSubject? = em.createQuery(
        "FROM IntegrationSubject s WHERE s.scannerId = :scanner AND s.assetId = :asset AND s.targetKey = :key",
        IntegrationSubject::class.java
    ).setParameter("scanner", scannerId).setParameter("asset", assetId).setParameter("key", targetKey).resultList.singleOrNull()

    fun repositoryBinding(scannerId: Long, repositoryId: Long): IntegrationSubject? = em.createQuery(
        "FROM IntegrationSubject s WHERE s.scannerId = :scanner AND s.githubRepositoryId = :repo", IntegrationSubject::class.java
    ).setParameter("scanner", scannerId).setParameter("repo", repositoryId).resultList.singleOrNull()

    fun repositoriesByUrl(urls: List<String>): List<GithubRepository> = em.createQuery(
        "FROM GithubRepository r WHERE r.htmlUrl IN :urls ORDER BY r.id", GithubRepository::class.java
    ).setParameter("urls", urls).setMaxResults(10).resultList

    fun assetsByUri(uris: List<String>): List<Asset> = em.createQuery(
        "FROM Asset a WHERE a.uri IN :uris ORDER BY a.id", Asset::class.java
    ).setParameter("uris", uris).setMaxResults(50).resultList

    fun privacySummary(subjectId: Long): IntegrationPrivacySummary? = em.createQuery(
        "FROM IntegrationPrivacySummary x WHERE x.subjectId = :subject", IntegrationPrivacySummary::class.java
    ).setParameter("subject", subjectId).resultList.singleOrNull()

    fun openPqcPeriod(assetId: Long, host: String, port: Int): PqcStatusPeriod? = em.createQuery(
        "FROM PqcStatusPeriod p WHERE p.assetId = :asset AND p.host = :host AND p.port = :port AND p.endedAt IS NULL",
        PqcStatusPeriod::class.java
    ).setParameter("asset", assetId).setParameter("host", host).setParameter("port", port)
        .setMaxResults(1).resultList.firstOrNull()

    fun deletePqcPeriodsEndedBefore(cutoff: Instant): Int =
        em.createQuery("DELETE FROM PqcStatusPeriod p WHERE p.endedAt < :cutoff").setParameter("cutoff", cutoff).executeUpdate()

    /** Drops the screenshots of every run of the subject except its latest [keep] runs. */
    fun deleteScreenshotsBeyond(subjectId: Long, keep: Int) {
        val latest = em.createQuery(
            "SELECT r.id FROM IntegrationRun r WHERE r.subjectId = :subject ORDER BY r.completedAt DESC, r.id DESC",
            Long::class.javaObjectType
        ).setParameter("subject", subjectId).setMaxResults(keep).resultList
        if (latest.isEmpty()) return
        em.createQuery(
            "DELETE FROM IntegrationAttachment a WHERE a.findingId IS NULL AND a.runId NOT IN :keep " +
                "AND a.runId IN (SELECT r.id FROM IntegrationRun r WHERE r.subjectId = :subject)"
        ).setParameter("keep", latest).setParameter("subject", subjectId).executeUpdate()
    }

    /** Id, file name and type of a run's screenshots, without their content. */
    fun screenshotMetadata(runId: Long): List<Array<Any>> {
        @Suppress("UNCHECKED_CAST")
        return em.createQuery("SELECT a.id, a.fileName, a.contentType FROM IntegrationAttachment a WHERE a.runId = :run AND a.findingId IS NULL ORDER BY a.id")
            .setParameter("run", runId).setMaxResults(10).resultList as List<Array<Any>>
    }

    /** The newest run of each subject; runs are applied in order, so the highest ID is the latest. */
    fun latestRuns(subjectIds: Collection<Long>): List<IntegrationRun> {
        if (subjectIds.isEmpty()) return emptyList()
        return em.createQuery(
            "FROM IntegrationRun r WHERE r.id IN (SELECT MAX(x.id) FROM IntegrationRun x WHERE x.subjectId IN :ids GROUP BY x.subjectId)",
            IntegrationRun::class.java
        ).setParameter("ids", subjectIds).resultList
    }

    /** Targets per state over the whole scope. */
    fun scanTargetCounts(query: ScanTargetQuery): Map<String, Long> = scanTargetQuery(query, counting = true, state = "")
        .resultList.associate { row -> val values = row as Array<*>; (values[2] as String) to (values[3] as Number).toLong() }

    /** One page of targets, filtered by [state] unless it is empty. */
    fun scanTargetRows(query: ScanTargetQuery, state: String, offset: Int, limit: Int): List<ScanTargetRow> =
        scanTargetQuery(query, counting = false, state = state)
            .setFirstResult(offset).setMaxResults(limit).resultList.map { row ->
                val values = row as Array<*>
                ScanTargetRow((values[0] as Number).toLong(), (values[1] as Number?)?.toLong(), values[2] as String)
            }

    private fun scanTargetQuery(query: ScanTargetQuery, counting: Boolean, state: String) = em.createNativeQuery(ScanTargetSql.QUERY)
        .setParameter("unscoped", query.unscoped).setParameter("assets", query.assetIds.ifEmpty { setOf(-1L) })
        .setParameter("scanner", query.scannerId).setParameter("endpoint", query.endpointOnly)
        .setParameter("staleHours", query.staleHours).setParameter("now", query.now)
        .setParameter("counting", counting).setParameter("state", state)
        .setParameter("awsIps", query.awsIps).setParameter("includeUnscannable", query.includeUnscannable)

    /** Rows of (weeks back, verdict rank, assets); [assetId] -1 means every asset in scope. */
    fun pqcTrend(unscoped: Boolean, assetIds: Set<Long>, assetId: Long, weeks: Int, now: Instant): List<Triple<Int, Int, Long>> =
        em.createNativeQuery(PqcTrendSql.VERDICTS)
            .setParameter("unscoped", unscoped).setParameter("assets", assetIds.ifEmpty { setOf(-1L) })
            .setParameter("asset", assetId).setParameter("last", weeks - 1).setParameter("now", now).resultList.map { row ->
                val values = row as Array<*>
                Triple((values[0] as Number).toInt(), (values[1] as Number).toInt(), (values[2] as Number).toLong())
            }

    fun repositorySubject(repositoryId: Long): IntegrationSubject? = em.createQuery(
        "FROM IntegrationSubject s WHERE s.githubRepositoryId = :repo ORDER BY s.id", IntegrationSubject::class.java
    ).setParameter("repo", repositoryId).setMaxResults(1).resultList.firstOrNull()

    fun legacyAssets(name: String): List<Asset> = em.createQuery(
        "FROM Asset a WHERE a.name = :name", Asset::class.java
    ).setParameter("name", name).setMaxResults(2).resultList
}

package com.secman.repository

/** Closed query templates: callers supply values only, never query fragments. */
enum class IntegrationPageQuery(val select: String, val count: String) {
    SCANNERS("SELECT x FROM IntegrationScanner x WHERE (:unscoped = true OR EXISTS (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = x.id AND s.assetId IN :assets)) ORDER BY x.id DESC",
        "SELECT COUNT(x) FROM IntegrationScanner x WHERE (:unscoped = true OR EXISTS (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = x.id AND s.assetId IN :assets))"),
    SUBJECTS("SELECT x FROM IntegrationSubject x WHERE x.scannerId = :scanner AND (:unscoped = true OR x.assetId IN :assets) ORDER BY x.id DESC",
        "SELECT COUNT(x) FROM IntegrationSubject x WHERE x.scannerId = :scanner AND (:unscoped = true OR x.assetId IN :assets)"),
    RUNS("SELECT x FROM IntegrationRun x, IntegrationSubject s WHERE x.subjectId = s.id AND (:unscoped = true OR s.assetId IN :assets) AND (:scanner IS NULL OR x.scannerId = :scanner) AND (:subject IS NULL OR x.subjectId = :subject) ORDER BY x.id DESC",
        "SELECT COUNT(x) FROM IntegrationRun x, IntegrationSubject s WHERE x.subjectId = s.id AND (:unscoped = true OR s.assetId IN :assets) AND (:scanner IS NULL OR x.scannerId = :scanner) AND (:subject IS NULL OR x.subjectId = :subject)"),
    FINDINGS("SELECT x FROM IntegrationFinding x, IntegrationSubject s, IntegrationScanner c, Asset a WHERE x.subjectId = s.id AND s.scannerId = c.id AND s.assetId = a.id AND s.assetId IN :assets AND (:scanner IS NULL OR s.scannerId = :scanner) AND (:subject IS NULL OR s.id = :subject) AND (:repo IS NULL OR s.githubRepositoryId = :repo) AND (:source IS NULL OR c.source = :source) AND (:owner IS NULL OR a.owner = :owner) AND (:severity IS NULL OR x.severity = :severity) AND (:state IS NULL OR x.state = :state) AND (:search IS NULL OR LOCATE(:search, LOWER(x.title)) > 0 OR LOCATE(:search, LOWER(x.externalId)) > 0) ORDER BY x.id DESC",
        "SELECT COUNT(x) FROM IntegrationFinding x, IntegrationSubject s, IntegrationScanner c, Asset a WHERE x.subjectId = s.id AND s.scannerId = c.id AND s.assetId = a.id AND s.assetId IN :assets AND (:scanner IS NULL OR s.scannerId = :scanner) AND (:subject IS NULL OR s.id = :subject) AND (:repo IS NULL OR s.githubRepositoryId = :repo) AND (:source IS NULL OR c.source = :source) AND (:owner IS NULL OR a.owner = :owner) AND (:severity IS NULL OR x.severity = :severity) AND (:state IS NULL OR x.state = :state) AND (:search IS NULL OR LOCATE(:search, LOWER(x.title)) > 0 OR LOCATE(:search, LOWER(x.externalId)) > 0)"),
    WEB_EXPOSURES("SELECT x FROM WebExposure x, IntegrationSubject s, IntegrationScanner c WHERE x.subjectId = s.id AND s.scannerId = c.id AND c.source = 'WEB_SECURITY' AND s.assetId IN :assets AND (:reachability IS NULL OR x.reachability = :reachability) ORDER BY x.observedAt DESC, x.id DESC",
        "SELECT COUNT(x) FROM WebExposure x, IntegrationSubject s, IntegrationScanner c WHERE x.subjectId = s.id AND s.scannerId = c.id AND c.source = 'WEB_SECURITY' AND s.assetId IN :assets AND (:reachability IS NULL OR x.reachability = :reachability)"),
    PQC_OBSERVATIONS("SELECT x FROM PqcObservation x, Asset a WHERE x.assetId = a.id AND (:unscoped = true OR x.assetId IN :assets) AND (:status IS NULL OR x.status = :status) AND (:search IS NULL OR LOWER(x.host) LIKE :search ESCAPE '!' OR LOWER(a.name) LIKE :search ESCAPE '!') ORDER BY CASE x.status WHEN 'NO_TLS13' THEN 0 WHEN 'CLASSICAL_ONLY' THEN 1 WHEN 'INCONCLUSIVE' THEN 2 WHEN 'PQ_SUPPORTED' THEN 3 ELSE 4 END, x.host, x.port, x.id",
        "SELECT COUNT(x) FROM PqcObservation x, Asset a WHERE x.assetId = a.id AND (:unscoped = true OR x.assetId IN :assets) AND (:status IS NULL OR x.status = :status) AND (:search IS NULL OR LOWER(x.host) LIKE :search ESCAPE '!' OR LOWER(a.name) LIKE :search ESCAPE '!')"),
    WEB_COMPONENTS("SELECT x FROM WebComponent x, IntegrationSubject s, IntegrationScanner c WHERE x.subjectId = s.id AND s.scannerId = c.id AND c.source = 'WEB_SECURITY' AND s.assetId IN :assets AND (:category IS NULL OR x.category = :category) AND (:state IS NULL OR x.state = :state) AND (:search IS NULL OR LOCATE(:search, LOWER(x.name)) > 0 OR LOCATE(:search, LOWER(COALESCE(x.version, ''))) > 0) ORDER BY x.lastSeenAt DESC, x.id DESC",
        "SELECT COUNT(x) FROM WebComponent x, IntegrationSubject s, IntegrationScanner c WHERE x.subjectId = s.id AND s.scannerId = c.id AND c.source = 'WEB_SECURITY' AND s.assetId IN :assets AND (:category IS NULL OR x.category = :category) AND (:state IS NULL OR x.state = :state) AND (:search IS NULL OR LOCATE(:search, LOWER(x.name)) > 0 OR LOCATE(:search, LOWER(COALESCE(x.version, ''))) > 0)");
}
enum class IntegrationCountQuery(val sql: String) {
    SCANNERS("SELECT COUNT(x) FROM IntegrationScanner x WHERE (:unscoped = true OR EXISTS (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = x.id AND s.assetId IN :assets))"),
    SUBJECTS("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets)"),
    HEALTHY("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets) AND x.lastStatus = 'SUCCESS' AND NOT (timestampadd(hour, c.staleAfterHours, coalesce(x.lastSuccessfulScanAt, x.createdAt)) < :now)"),
    FAILED("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets) AND x.lastStatus IN ('FAILED', 'PARTIAL')"),
    UNSCANNED("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets) AND x.lastScanAt IS NULL"),
    STALE("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets) AND c.enabled = true AND timestampadd(hour, c.staleAfterHours, coalesce(x.lastSuccessfulScanAt, x.createdAt)) < :now"),
    FINDINGS("SELECT COUNT(x) FROM IntegrationFinding x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND x.state = 'OPEN' AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_CONFIGURED("SELECT COUNT(DISTINCT s.assetId) FROM IntegrationSubject s, IntegrationScanner c WHERE s.scannerId = c.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND c.source = 'WEB_SECURITY' AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_SCANNED("SELECT COUNT(DISTINCT s.assetId) FROM WebExposure x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_REACHABLE("SELECT COUNT(DISTINCT s.assetId) FROM WebExposure x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND x.reachability = 'REACHABLE' AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_UNREACHABLE("SELECT COUNT(DISTINCT s.assetId) FROM WebExposure x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND x.reachability = 'UNREACHABLE' AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_UNKNOWN("SELECT COUNT(DISTINCT s.assetId) FROM WebExposure x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND x.reachability = 'UNKNOWN' AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_COMPONENTS("SELECT COUNT(x) FROM WebComponent x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND x.state = 'OPEN' AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_JAVASCRIPT("SELECT COUNT(x) FROM WebComponent x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND x.state = 'OPEN' AND x.category = 'JAVASCRIPT_LIBRARY' AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_CSS("SELECT COUNT(x) FROM WebComponent x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND x.state = 'OPEN' AND x.category = 'CSS_LIBRARY' AND (:unscoped = true OR s.assetId IN :assets)"),
    WEB_SERVERS("SELECT COUNT(x) FROM WebComponent x, IntegrationSubject s WHERE x.subjectId = s.id AND s.assetId IN (SELECT a.id FROM Asset a WHERE ${AssetCurrentnessSql.JPQL}) AND x.state = 'OPEN' AND x.category = 'WEB_SERVER' AND (:unscoped = true OR s.assetId IN :assets)");
}

/**
 * Closed per-asset PQC queries, written out so that nothing is assembled from fragments; values are always bound.
 * The rank is the verdict in [com.secman.dto.PqcVerdict] order, so the worst endpoint of an asset wins.
 */
object PqcAssetSql {
    /** A rank below zero means every verdict. */
    const val ROWS = "SELECT a.id, a.name, a.owner, a.cloudAccountId, " +
        "MIN(CASE x.status WHEN 'NO_TLS13' THEN 0 WHEN 'CLASSICAL_ONLY' THEN 0 " +
        "WHEN 'PQ_SUPPORTED' THEN 1 WHEN 'INCONCLUSIVE' THEN 2 ELSE 3 END), COUNT(x.id), " +
        "SUM(CASE WHEN x.status IN ('NO_TLS13', 'CLASSICAL_ONLY', 'PQ_SUPPORTED') THEN 1 ELSE 0 END), MAX(x.observedAt) " +
        "FROM PqcObservation x, Asset a WHERE x.assetId = a.id AND " +
        "(:unscoped = true OR a.id IN :assets) AND (:search IS NULL " +
        "OR LOWER(a.name) LIKE :search ESCAPE '!' OR LOWER(a.owner) LIKE :search ESCAPE '!') " +
        "GROUP BY a.id, a.name, a.owner, a.cloudAccountId HAVING :rank < 0 OR " +
        "MIN(CASE x.status WHEN 'NO_TLS13' THEN 0 WHEN 'CLASSICAL_ONLY' THEN 0 " +
        "WHEN 'PQ_SUPPORTED' THEN 1 WHEN 'INCONCLUSIVE' THEN 2 ELSE 3 END) = :rank " +
        "ORDER BY MIN(CASE x.status WHEN 'NO_TLS13' THEN 0 WHEN 'CLASSICAL_ONLY' THEN 0 " +
        "WHEN 'PQ_SUPPORTED' THEN 1 WHEN 'INCONCLUSIVE' THEN 2 ELSE 3 END), a.name, a.id"
    const val COUNT = "SELECT COUNT(a.id) FROM Asset a WHERE a.id IN " +
        "(SELECT x.assetId FROM PqcObservation x GROUP BY x.assetId HAVING :rank < 0 OR " +
        "MIN(CASE x.status WHEN 'NO_TLS13' THEN 0 WHEN 'CLASSICAL_ONLY' THEN 0 " +
        "WHEN 'PQ_SUPPORTED' THEN 1 WHEN 'INCONCLUSIVE' THEN 2 ELSE 3 END) = :rank) AND " +
        "(:unscoped = true OR a.id IN :assets) AND (:search IS NULL " +
        "OR LOWER(a.name) LIKE :search ESCAPE '!' OR LOWER(a.owner) LIKE :search ESCAPE '!')"
    const val CURRENT_AMONG = "SELECT a.id FROM Asset a WHERE a.id IN :ids AND ${AssetCurrentnessSql.JPQL}"
    const val MAIL_CANDIDATES = "SELECT a.id, a.name, a.owner, a.cloudAccountId FROM PqcObservation x, Asset a " +
        "WHERE x.assetId = a.id AND x.observedAt >= :since AND a.id > :after GROUP BY a.id, a.name, a.owner, a.cloudAccountId HAVING " +
        "MIN(CASE x.status WHEN 'NO_TLS13' THEN 0 WHEN 'CLASSICAL_ONLY' THEN 0 " +
        "WHEN 'PQ_SUPPORTED' THEN 1 WHEN 'INCONCLUSIVE' THEN 2 ELSE 3 END) <= 1 ORDER BY a.id"
    const val AFFECTED_ENDPOINTS = "FROM PqcObservation x WHERE x.assetId IN :ids " +
        "AND x.observedAt >= :since AND x.status IN ('NO_TLS13', 'CLASSICAL_ONLY', 'PQ_SUPPORTED') ORDER BY x.assetId, x.host, x.port"
    const val LAST_MAILED = "SELECT n.assetId, LOWER(n.ownerEmail), MAX(n.sentAt) FROM NotificationLog n " +
        "WHERE n.notificationType = :type AND n.status = 'SENT' AND n.assetId IN :ids " +
        "GROUP BY n.assetId, LOWER(n.ownerEmail)"
}

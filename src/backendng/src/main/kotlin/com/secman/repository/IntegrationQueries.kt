package com.secman.repository

/** Closed query templates: callers supply values only, never query fragments. */
enum class IntegrationPageQuery(val select: String, val count: String) {
    SCANNERS("SELECT x FROM IntegrationScanner x WHERE (:unscoped = true OR EXISTS (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = x.id AND s.assetId IN :assets)) ORDER BY x.id DESC",
        "SELECT COUNT(x) FROM IntegrationScanner x WHERE (:unscoped = true OR EXISTS (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = x.id AND s.assetId IN :assets))"),
    SUBJECTS("SELECT x FROM IntegrationSubject x WHERE x.scannerId = :scanner AND (:unscoped = true OR x.assetId IN :assets) ORDER BY x.id DESC",
        "SELECT COUNT(x) FROM IntegrationSubject x WHERE x.scannerId = :scanner AND (:unscoped = true OR x.assetId IN :assets)"),
    RUNS("SELECT x FROM IntegrationRun x, IntegrationSubject s WHERE x.subjectId = s.id AND (:unscoped = true OR " +
        "s.assetId IN :assets) AND (:scanner IS NULL OR x.scannerId = :scanner) AND (:subject IS NULL OR x.subjectId = " +
        ":subject) AND (:asset IS NULL OR s.assetId = :asset) AND (:status IS NULL OR x.status = :status) AND " +
        "x.completedAt >= :since ORDER BY x.id DESC",
        "SELECT COUNT(x) FROM IntegrationRun x, IntegrationSubject s WHERE x.subjectId = s.id AND (:unscoped = true OR " +
        "s.assetId IN :assets) AND (:scanner IS NULL OR x.scannerId = :scanner) AND (:subject IS NULL OR x.subjectId = " +
        ":subject) AND (:asset IS NULL OR s.assetId = :asset) AND (:status IS NULL OR x.status = :status) AND " +
        "x.completedAt >= :since"),
    FINDINGS("SELECT x FROM IntegrationFinding x, IntegrationSubject s, IntegrationScanner c, Asset a WHERE x.subjectId = " +
        "s.id AND s.scannerId = c.id AND s.assetId = a.id AND s.assetId IN :assets AND (:scanner IS NULL OR s.scannerId" +
        " = :scanner) AND (:subject IS NULL OR s.id = :subject) AND (:repo IS NULL OR s.githubRepositoryId = :repo) AND" +
        " (:source IS NULL OR c.source = :source) AND (:owner IS NULL OR a.owner = :owner) AND (:severity IS NULL OR " +
        "x.severity = :severity) AND (:state IS NULL OR x.state = :state) AND (:asset IS NULL OR s.assetId = :asset) " +
        "AND (:ruleId IS NULL OR x.ruleId = :ruleId) AND (:cwe IS NULL OR x.cwe = :cwe) AND (:owasp IS NULL OR x.owasp " +
        "= :owasp) AND (:validation IS NULL OR x.validation = :validation) AND (:suppressed IS NULL OR " +
        "COALESCE(x.suppressed, false) = :suppressed) AND (:search IS NULL OR LOCATE(:search, LOWER(x.title)) > 0 OR " +
        "LOCATE(:search, LOWER(x.externalId)) > 0) ORDER BY x.id DESC",
        "SELECT COUNT(x) FROM IntegrationFinding x, IntegrationSubject s, IntegrationScanner c, Asset a WHERE " +
        "x.subjectId = s.id AND s.scannerId = c.id AND s.assetId = a.id AND s.assetId IN :assets AND (:scanner IS NULL " +
        "OR s.scannerId = :scanner) AND (:subject IS NULL OR s.id = :subject) AND (:repo IS NULL OR " +
        "s.githubRepositoryId = :repo) AND (:source IS NULL OR c.source = :source) AND (:owner IS NULL OR a.owner = " +
        ":owner) AND (:severity IS NULL OR x.severity = :severity) AND (:state IS NULL OR x.state = :state) AND (:asset" +
        " IS NULL OR s.assetId = :asset) AND (:ruleId IS NULL OR x.ruleId = :ruleId) AND (:cwe IS NULL OR x.cwe = :cwe)" +
        " AND (:owasp IS NULL OR x.owasp = :owasp) AND (:validation IS NULL OR x.validation = :validation) AND " +
        "(:suppressed IS NULL OR COALESCE(x.suppressed, false) = :suppressed) AND (:search IS NULL OR LOCATE(:search, " +
        "LOWER(x.title)) > 0 OR LOCATE(:search, LOWER(x.externalId)) > 0)"),
    WEB_EXPOSURES("SELECT x FROM WebExposure x, IntegrationSubject s, IntegrationScanner c WHERE x.subjectId = s.id AND s.scannerId = c.id AND c.source = 'WEB_SECURITY' AND s.assetId IN :assets AND (:asset IS NULL OR s.assetId = :asset) AND (:reachability IS NULL OR x.reachability = :reachability) ORDER BY x.observedAt DESC, x.id DESC",
        "SELECT COUNT(x) FROM WebExposure x, IntegrationSubject s, IntegrationScanner c WHERE x.subjectId = s.id AND s.scannerId = c.id AND c.source = 'WEB_SECURITY' AND s.assetId IN :assets AND (:asset IS NULL OR s.assetId = :asset) AND (:reachability IS NULL OR x.reachability = :reachability)"),
    PQC_OBSERVATIONS("SELECT x FROM PqcObservation x, Asset a WHERE x.assetId = a.id AND (:unscoped = true OR x.assetId IN :assets) AND (:asset IS NULL OR x.assetId = :asset) AND (:status IS NULL OR x.status = :status) AND (:search IS NULL OR LOWER(x.host) LIKE :search ESCAPE '!' OR LOWER(a.name) LIKE :search ESCAPE '!') ORDER BY CASE x.status WHEN 'NO_TLS13' THEN 0 WHEN 'CLASSICAL_ONLY' THEN 1 WHEN 'INCONCLUSIVE' THEN 2 WHEN 'PQ_SUPPORTED' THEN 3 ELSE 4 END, x.host, x.port, x.id",
        "SELECT COUNT(x) FROM PqcObservation x, Asset a WHERE x.assetId = a.id AND (:unscoped = true OR x.assetId IN :assets) AND (:asset IS NULL OR x.assetId = :asset) AND (:status IS NULL OR x.status = :status) AND (:search IS NULL OR LOWER(x.host) LIKE :search ESCAPE '!' OR LOWER(a.name) LIKE :search ESCAPE '!')"),
    WEB_COMPONENTS("SELECT x FROM WebComponent x, IntegrationSubject s, IntegrationScanner c WHERE x.subjectId = s.id AND s.scannerId = c.id AND c.source = 'WEB_SECURITY' AND s.assetId IN :assets AND (:asset IS NULL OR s.assetId = :asset) AND (:category IS NULL OR x.category = :category) AND (:state IS NULL OR x.state = :state) AND (:search IS NULL OR LOCATE(:search, LOWER(x.name)) > 0 OR LOCATE(:search, LOWER(COALESCE(x.version, ''))) > 0) ORDER BY x.lastSeenAt DESC, x.id DESC",
        "SELECT COUNT(x) FROM WebComponent x, IntegrationSubject s, IntegrationScanner c WHERE x.subjectId = s.id AND s.scannerId = c.id AND c.source = 'WEB_SECURITY' AND s.assetId IN :assets AND (:asset IS NULL OR s.assetId = :asset) AND (:category IS NULL OR x.category = :category) AND (:state IS NULL OR x.state = :state) AND (:search IS NULL OR LOCATE(:search, LOWER(x.name)) > 0 OR LOCATE(:search, LOWER(COALESCE(x.version, ''))) > 0)"),
    PRIVACY_SUMMARIES("SELECT x FROM IntegrationPrivacySummary x, IntegrationSubject s WHERE x.subjectId = s.id AND (:unscoped = true" +
        " OR s.assetId IN :assets) AND (:asset IS NULL OR s.assetId = :asset) AND (:potential IS NULL OR " +
        "x.potentialProcessing = :potential) AND (:category IS NULL OR EXISTS (SELECT y.id FROM " +
        "IntegrationPrivacySummary y JOIN y.categories k WHERE y.id = x.id AND KEY(k) = :category)) ORDER BY " +
        "x.observedAt DESC, x.id DESC",
        "SELECT COUNT(x) FROM IntegrationPrivacySummary x, IntegrationSubject s WHERE x.subjectId = s.id AND (:unscoped" +
        " = true OR s.assetId IN :assets) AND (:asset IS NULL OR s.assetId = :asset) AND (:potential IS NULL OR " +
        "x.potentialProcessing = :potential) AND (:category IS NULL OR EXISTS (SELECT y.id FROM " +
        "IntegrationPrivacySummary y JOIN y.categories k WHERE y.id = x.id AND KEY(k) = :category))");
}
enum class IntegrationCountQuery(val sql: String) {
    SCANNERS("SELECT COUNT(x) FROM IntegrationScanner x WHERE (:unscoped = true OR EXISTS (SELECT s.id FROM IntegrationSubject s WHERE s.scannerId = x.id AND s.assetId IN :assets))"),
    SUBJECTS("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets)"),
    HEALTHY("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets) AND x.lastStatus = 'SUCCESS' AND NOT (timestampadd(hour, c.staleAfterHours, coalesce(x.lastSuccessfulScanAt, x.createdAt)) < :now)"),
    // A retired or unscannable address is no longer checked, so its subjects neither fail nor age.
    FAILED("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets) AND x.lastStatus IN ('FAILED', 'PARTIAL') AND NOT EXISTS (SELECT r.id FROM AwsPublicIp r WHERE r.assetId = x.assetId AND (r.retiredAt IS NOT NULL OR r.scannable = false))"),
    UNSCANNED("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets) AND x.lastScanAt IS NULL"),
    STALE("SELECT COUNT(x) FROM IntegrationSubject x, IntegrationScanner c WHERE x.scannerId = c.id AND (:unscoped = true OR x.assetId IN :assets) AND c.enabled = true AND timestampadd(hour, c.staleAfterHours, coalesce(x.lastSuccessfulScanAt, x.createdAt)) < :now AND NOT (coalesce(x.lastStatus, '') = 'SKIPPED' AND NOT (timestampadd(hour, c.staleAfterHours, x.lastScanAt) < :now)) AND NOT EXISTS (SELECT r.id FROM AwsPublicIp r WHERE r.assetId = x.assetId AND (r.retiredAt IS NOT NULL OR r.scannable = false))"),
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

/**
 * Native query behind the scan-target list. The URL key is computed in SQL so that state, counts and paging
 * stay in the database; it must match [com.secman.util.targetKey], which `ScanTargetKeyParityTest` checks. The key
 * is written out twice, for the asset URI and the recorded exposure URL.
 *
 * One statement serves both reads: with `:counting` the ids collapse to NULL and the rows group by state,
 * otherwise every asset is its own group. An empty `:state` means all. Ordered by asset so that pages stay
 * stable while a scanner uploads results. A subject from before URL keys (empty key) counts when a run would
 * adopt it: same recorded URL, or none.
 */
object ScanTargetSql {
    const val QUERY = """
        SELECT CASE WHEN :counting = TRUE THEN NULL ELSE t.asset_id END AS asset_id,
               CASE WHEN :counting = TRUE THEN NULL ELSE t.subject_id END AS subject_id,
               t.state, COUNT(*) AS assets
        FROM (
            SELECT m.asset_id, m.subject_id,
                   CASE WHEN s.last_scan_at IS NULL THEN 'NEVER'
                        WHEN s.last_status = 'SKIPPED'
                             AND TIMESTAMPADD(HOUR, :staleHours, s.last_scan_at) >= :now THEN 'SKIPPED'
                        WHEN s.last_status = 'SKIPPED'
                             OR TIMESTAMPADD(HOUR, :staleHours, COALESCE(s.last_successful_scan_at, s.created_at)) < :now
                             THEN 'OVERDUE'
                        WHEN s.last_status <> 'SUCCESS' THEN 'FAILING'
                        ELSE 'OK' END AS state
            FROM (
                SELECT k.asset_id, (
                    SELECT s2.id FROM integration_subject s2 LEFT JOIN web_exposure e ON e.subject_id = s2.id
                    WHERE s2.scanner_id = :scanner AND s2.asset_id = k.asset_id
                      AND (s2.target_key = k.url_key OR (s2.target_key = '' AND (e.id IS NULL OR k.url_key =
                          SHA2(CONCAT(
                          CASE WHEN (:endpoint = TRUE AND LOWER(SUBSTRING_INDEX(e.configured_url, '://', 1)) = 'http'
                           AND (LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1)) NOT REGEXP ':[0-9]+$'
                                OR LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1)) REGEXP ':80$'))
                               THEN 'https' ELSE LOWER(SUBSTRING_INDEX(e.configured_url, '://', 1)) END, '://',
                          CASE WHEN (:endpoint = TRUE AND LOWER(SUBSTRING_INDEX(e.configured_url, '://', 1)) = 'http'
                           AND (LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1)) NOT REGEXP ':[0-9]+$'
                                OR LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1)) REGEXP ':80$'))
                               THEN CONCAT(SUBSTRING_INDEX(LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1)), ':80', 1), ':443')
                               WHEN LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1)) REGEXP ':[0-9]+$' THEN LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1))
                               WHEN LOWER(SUBSTRING_INDEX(e.configured_url, '://', 1)) = 'https' THEN CONCAT(LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1)), ':443')
                               ELSE CONCAT(LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), '/', 1)), ':80') END,
                          CASE WHEN :endpoint = TRUE OR LOCATE('/', SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1)) = 0 THEN '/'
                               ELSE SUBSTRING(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1), LOCATE('/', SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(e.configured_url, LOCATE('://', e.configured_url) + 3), '#', 1), '?', 1))) END), 256)
                      )))
                    ORDER BY s2.target_key = '', s2.id LIMIT 1) AS subject_id
                FROM (
                    SELECT u.asset_id,
                          SHA2(CONCAT(
                          CASE WHEN (:endpoint = TRUE AND u.scheme = 'http'
                           AND (LOWER(SUBSTRING_INDEX(u.rest, '/', 1)) NOT REGEXP ':[0-9]+$'
                                OR LOWER(SUBSTRING_INDEX(u.rest, '/', 1)) REGEXP ':80$'))
                               THEN 'https' ELSE u.scheme END, '://',
                          CASE WHEN (:endpoint = TRUE AND u.scheme = 'http'
                           AND (LOWER(SUBSTRING_INDEX(u.rest, '/', 1)) NOT REGEXP ':[0-9]+$'
                                OR LOWER(SUBSTRING_INDEX(u.rest, '/', 1)) REGEXP ':80$'))
                               THEN CONCAT(SUBSTRING_INDEX(LOWER(SUBSTRING_INDEX(u.rest, '/', 1)), ':80', 1), ':443')
                               WHEN LOWER(SUBSTRING_INDEX(u.rest, '/', 1)) REGEXP ':[0-9]+$' THEN LOWER(SUBSTRING_INDEX(u.rest, '/', 1))
                               WHEN u.scheme = 'https' THEN CONCAT(LOWER(SUBSTRING_INDEX(u.rest, '/', 1)), ':443')
                               ELSE CONCAT(LOWER(SUBSTRING_INDEX(u.rest, '/', 1)), ':80') END,
                          CASE WHEN :endpoint = TRUE OR LOCATE('/', u.rest) = 0 THEN '/'
                               ELSE SUBSTRING(u.rest, LOCATE('/', u.rest)) END), 256) AS url_key
                    FROM (
                        SELECT a.id AS asset_id, LOWER(SUBSTRING_INDEX(a.uri, '://', 1)) AS scheme,
                               SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING(a.uri, LOCATE('://', a.uri) + 3), '#', 1), '?', 1) AS rest
                        FROM asset a
                        WHERE a.type <> 'REPOSITORY' AND a.uri REGEXP '^[Hh][Tt][Tt][Pp][Ss]?://[^/?#@]+([/?#]|$)'
                          AND (:unscoped = TRUE OR a.id IN (:assets))
                          AND NOT EXISTS (SELECT 1 FROM aws_public_ip r WHERE r.asset_id = a.id
                              AND (r.retired_at IS NOT NULL OR (r.scannable = FALSE AND :includeUnscannable = FALSE)))
                          AND (:awsIps = 'include' OR (:awsIps = 'only') =
                              EXISTS (SELECT 1 FROM aws_public_ip r2 WHERE r2.asset_id = a.id))
                    ) u
                ) k
            ) m LEFT JOIN integration_subject s ON s.id = m.subject_id
        ) t
        WHERE (:state = '' OR t.state = :state)
        GROUP BY 1, 2, 3
        ORDER BY 1
    """
}

/** Assets by worst endpoint verdict at the end of each of the last weeks, from the status periods. */
object PqcTrendSql {
    /** An observation says nothing about a week that ends more than this long after it. */
    const val MAX_OBSERVATION_AGE_DAYS = 30L

    // A period closed after an observation gap ends at its last observation and keeps that reach,
    // so a later scan does not remove it from weeks it already counted for.
    const val VERDICTS = "WITH RECURSIVE w(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM w WHERE n < :last) " +
        "SELECT v.n, v.verdict_rank, COUNT(*) FROM (SELECT w.n AS n, p.asset_id, " +
        "MIN(CASE p.status WHEN 'NO_TLS13' THEN 0 WHEN 'CLASSICAL_ONLY' THEN 0 " +
        "WHEN 'PQ_SUPPORTED' THEN 1 WHEN 'INCONCLUSIVE' THEN 2 ELSE 3 END) AS verdict_rank " +
        "FROM w JOIN pqc_status_period p ON p.started_at <= TIMESTAMPADD(DAY, -7 * w.n, :now) " +
        "AND (p.ended_at IS NULL OR p.ended_at = p.last_observed_at " +
        "OR p.ended_at > TIMESTAMPADD(DAY, -7 * w.n, :now)) " +
        "AND p.last_observed_at >= TIMESTAMPADD(DAY, -7 * w.n - $MAX_OBSERVATION_AGE_DAYS, :now) " +
        "WHERE (:unscoped = TRUE OR p.asset_id IN (:assets)) AND (:asset = -1 OR p.asset_id = :asset) " +
        "GROUP BY w.n, p.asset_id) v GROUP BY v.n, v.verdict_rank"
}

package com.secman.repository

import com.secman.domain.Asset
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import java.time.LocalDateTime
import java.util.Optional

@Repository
interface AssetRepository : JpaRepository<Asset, Long> {

    @io.micronaut.data.annotation.Query("SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL)
    fun findCurrent(): List<Asset>

    @io.micronaut.data.annotation.Query("SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND LOWER(a.adDomain) IN (:domains)")
    fun findCurrentByDomains(domains: List<String>): List<Asset>

    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " ORDER BY a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL)
    fun findCurrent(pageable: Pageable): Page<Asset>

    @io.micronaut.data.annotation.Query(value = AssetCurrentnessSql.IDS, nativeQuery = true)
    fun findCurrentIds(): List<Long>

    @io.micronaut.data.annotation.Query(value = "SELECT COUNT(*) FROM " + AssetCurrentnessSql.ASSETS + " a", nativeQuery = true)
    fun countCurrent(): Long

    @io.micronaut.data.annotation.Query(value = "SELECT id FROM asset WHERE id IN (:ids) AND " + AssetCurrentnessSql.CURRENT, nativeQuery = true)
    fun findCurrentIdsIn(ids: Collection<Long>): List<Long>

    @io.micronaut.data.annotation.Query(value = "SELECT COUNT(*) FROM asset WHERE id = :id AND " + AssetCurrentnessSql.CURRENT, nativeQuery = true)
    fun countCurrentById(id: Long): Long

    @io.micronaut.data.annotation.Query(value = "UPDATE vulnerability_statistics_cache SET valid_until = NULL", nativeQuery = true)
    fun invalidateCurrentInventoryCaches(): Int

    @io.micronaut.data.annotation.Query(value = "SELECT a.* FROM asset a WHERE a.id IN (" + AssetAccessSql.IDS + ") AND a.id IN (" + AssetCurrentnessSql.IDS + ") ORDER BY a.id",
        countQuery = "SELECT COUNT(*) FROM asset a WHERE a.id IN (" + AssetAccessSql.IDS + ") AND a.id IN (" + AssetCurrentnessSql.IDS + ")", nativeQuery = true)
    fun findCurrentAccessiblePage(userId: Long, userEmail: String, pageable: Pageable): Page<Asset>

    /** Current, granted asset ids in one round trip; replaces ids-then-chunked-currentness checks. */
    @io.micronaut.data.annotation.Query(value = "SELECT a.id FROM asset a WHERE a.id IN (" + AssetAccessSql.IDS + ") AND a.id IN (" + AssetCurrentnessSql.IDS + ")", nativeQuery = true)
    fun findCurrentAccessibleIds(userId: Long, userEmail: String): List<Long>

    @io.micronaut.data.annotation.Query(
        value = "SELECT EXISTS (SELECT 1 FROM asset a WHERE a.cloud_account_id IS NOT NULL " +
            "AND a.cloud_account_id <> '' AND a.id IN (" + AssetAccessSql.IDS + ") " +
            "AND a.id IN (" + AssetCurrentnessSql.IDS + "))",
        nativeQuery = true
    )
    fun hasCurrentAccessibleCloudAsset(userId: Long, userEmail: String): Long

    /** Stored-record grant check for one asset, without materializing the whole grant set. */
    @io.micronaut.data.annotation.Query(value = AssetAccessSql.CONTAINS, nativeQuery = true)
    fun countAccessibleById(assetId: Long, userId: Long, userEmail: String): Long


    /**
     * All asset ids as a projection — for the ADMIN/SECCHAMPION short-circuit paths in
     * AssetFilterService that only need id sets. Avoids materializing the full table
     * as managed entities the way findAll() does.
     */
    @io.micronaut.data.annotation.Query("SELECT a.id FROM Asset a")
    fun findAllIds(): List<Long>

    @io.micronaut.data.annotation.Query("""
        SELECT a.id FROM Asset a
        WHERE ${AssetCurrentnessSql.JPQL}
          AND (:domain IS NULL OR a.adDomain = :domain)
          AND (:awsHosted = false OR (a.cloudAccountId IS NOT NULL AND TRIM(a.cloudAccountId) <> ''))
    """)
    fun findCurrentIdsWithStatisticsFilters(domain: String?, awsHosted: Boolean): List<Long>

    @io.micronaut.data.annotation.Query("""
        SELECT a.id FROM Asset a
        WHERE a.id IN (:assetIds)
          AND (:domain IS NULL OR LOWER(a.adDomain) = LOWER(:domain))
          AND (:awsHosted = false OR (a.cloudAccountId IS NOT NULL AND TRIM(a.cloudAccountId) <> ''))
    """)
    fun findIdsWithStatisticsFiltersForAssets(assetIds: Collection<Long>, domain: String?, awsHosted: Boolean): List<Long>

    // Memory Optimization - Feature 073

    /**
     * Find asset by ID with workgroups eagerly loaded
     * Used for detail/update operations when LAZY loading is enabled
     *
     * @param id The asset ID
     * @return Optional containing the asset with workgroups loaded
     */
    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a
        LEFT JOIN FETCH a.workgroups
        WHERE a.id = :id
    """)
    fun findByIdWithWorkgroups(id: Long): Optional<Asset>

    /**
     * Bulk (asset_id, workgroup_id) pairs for a set of asset ids — the cartesian-safe
     * alternative to `LEFT JOIN FETCH a.workgroups` when the driving query already
     * returns many rows per asset (e.g. one row per vulnerability). Callers aggregate
     * the two-column rows into a Map<assetId, List<workgroupId>> themselves; chunk
     * the input by ~1000 ids to stay within a practical IN-clause size.
     *
     * Declared as JPQL, not a native query: a `nativeQuery = true` method returning
     * `List<Array<Any>>` yields one-element rows, so reading `row[1]` threw
     * ArrayIndexOutOfBoundsException. A JPQL multi-select projection returns a
     * correctly-sized Object[] per row — the shape every other `List<Array<Any>>`
     * method in this codebase relies on. `JOIN a.workgroups w` projects ids only;
     * it is not a fetch join, so no collection is initialized.
     *
     * @param assetIds The asset ids to look up (caller-chunked)
     * @return Rows of [assetId, workgroupId] (both Long)
     */
    @io.micronaut.data.annotation.Query(
        "SELECT a.id, w.id FROM Asset a JOIN a.workgroups w WHERE a.id IN (:assetIds) AND w.enabled = true"
    )
    fun findWorkgroupIdsByAssetIds(assetIds: List<Long>): List<Array<Any>>

    /**
     * Asset counts by type for a caller-chunked id set (JPQL, so each row is a two-element Object[]
     * of [type, count]). The ids come from AssetFilterService, so this only aggregates what the
     * caller may already see.
     */
    @io.micronaut.data.annotation.Query("SELECT a.type, COUNT(a) FROM Asset a WHERE a.id IN (:assetIds) GROUP BY a.type")
    fun countByTypeForIds(assetIds: List<Long>): List<Array<Any>>

    /** Distinct cloud account ids of a caller-chunked id set; only their number leaves the service. */
    @io.micronaut.data.annotation.Query("SELECT DISTINCT a.cloudAccountId FROM Asset a WHERE a.id IN (:assetIds) AND a.cloudAccountId IS NOT NULL AND TRIM(a.cloudAccountId) <> ''")
    fun findDistinctCloudAccountsForIds(assetIds: List<Long>): List<String>

    /** Distinct AD domains of a caller-chunked id set; only their number leaves the service. */
    @io.micronaut.data.annotation.Query("SELECT DISTINCT a.adDomain FROM Asset a WHERE a.id IN (:assetIds) AND a.adDomain IS NOT NULL AND TRIM(a.adDomain) <> ''")
    fun findDistinctAdDomainsForIds(assetIds: List<Long>): List<String>

    /** Whole-account notification recipients; a single asset grant is insufficient. */
    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT u.email
        FROM WorkgroupAwsAccount waa JOIN waa.workgroup w JOIN w.users u
        WHERE waa.awsAccountId = :cloudAccountId AND w.enabled = true
    """)
    fun findDistinctAccountGrantedMemberEmails(cloudAccountId: String): List<String>

    fun findAccessibleAssets(userId: Long, userEmail: String): List<Asset> =
        findAccessibleAssetIds(userId, userEmail).chunked(1000).flatMap { findByIdIn(it) }.sortedBy { it.name }

    @io.micronaut.data.annotation.Query(
        value = AssetAccessSql.IDS,
        nativeQuery = true
    )
    fun findAccessibleAssetIds(userId: Long, userEmail: String): List<Long>

    @io.micronaut.data.annotation.Query(
        value = AssetAccessSql.PAGE,
        countQuery = AssetAccessSql.COUNT,
        nativeQuery = true
    )
    fun findAccessibleAssetPage(userId: Long, userEmail: String, pageable: Pageable): Page<Asset>

    /** Read-only migration preview, keyset paginated; these metadata fields no longer grant access. */
    @io.micronaut.data.annotation.Query(value = """
        SELECT a.id FROM asset a WHERE a.id > :afterId
          AND (a.manual_creator_id = :userId OR a.scan_uploader_id = :userId OR a.owner = :username)
        ORDER BY a.id LIMIT :limit
    """, nativeQuery = true)
    fun findLegacyMetadataGrantIds(userId: Long, username: String, afterId: Long, limit: Int): List<Long>

    fun findByNameContainingIgnoreCase(name: String): List<Asset>

    fun findByIdIn(ids: Collection<Long>): List<Asset>

    fun findByType(type: String): List<Asset>

    fun findByOwner(owner: String): List<Asset>

    fun findByIp(ip: String): List<Asset>

    // --- Scope -> asset resolution for materialized-exception recompute ---------------------------
    // Mirror the scope semantics of ExceptionMatchSql.EXCEPTION_MATCH so a bounded recompute touches
    // precisely the assets an exception's scope covers. Plain derived finders (returning entities);
    // ExceptionMaterializationService maps to ids. Scope sets are small, so entity load is cheap.
    // (findByIp already exists above and serves the IP scope.)

    fun findByCloudAccountId(cloudAccountId: String): List<Asset>

    // Case-insensitive substring on os_version — matches EXCEPTION_MATCH's OS clause
    // LOCATE(LOWER(scope_value), LOWER(a.os_version)) > 0.
    fun findByOsVersionContainingIgnoreCase(osVersion: String): List<Asset>

    /**
     * Find asset by exact name match
     * Used for hostname lookup during vulnerability import
     *
     * @param name The asset name (hostname)
     * @return Optional containing the asset if found
     */
    fun findByName(name: String): Optional<Asset>

    /**
     * Find all assets with the given exact name.
     * Used by the exception import to resolve assetRef by name, potentially returning
     * multiple matches (e.g., same hostname across environments) disambiguated by IP.
     *
     * @param name The asset name (hostname)
     * @return List of all matching assets (empty if none)
     */
    fun findListByName(name: String): List<Asset>

    /**
     * Find asset by case-insensitive name match
     * Prevents duplicate asset creation with different casing (e.g., "SERVER1" vs "server1")
     *
     * @param name The asset name (hostname, case-insensitive)
     * @return The asset if found, null otherwise
     */
    // Plain = on purpose: asset is utf8mb4_general_ci (V205), so this is already case-insensitive,
    // and the derived IgnoreCase form wraps both sides in LOWER(), which defeats idx_asset_name.
    @io.micronaut.data.annotation.Query("SELECT a FROM Asset a WHERE a.name = :name")
    fun findByNameIgnoreCase(name: String): Asset?

    /** Find an asset by the latest hostname owned by the CrowdStrike import (case-insensitive via collation). */
    @io.micronaut.data.annotation.Query("SELECT a FROM Asset a WHERE a.crowdStrikeHostname = :crowdStrikeHostname")
    fun findByCrowdStrikeHostnameIgnoreCase(crowdStrikeHostname: String): Asset?

    /**
     * Find asset by cloud instance ID (case-insensitive)
     * Used for database-first vulnerability lookup by AWS EC2 Instance ID
     *
     * @param cloudInstanceId The AWS EC2 Instance ID (e.g., "i-0068f94221fe120df")
     * @return The asset if found, null otherwise
     */
    @io.micronaut.data.annotation.Query("SELECT a FROM Asset a WHERE a.cloudInstanceId = :cloudInstanceId")
    fun findByCloudInstanceIdIgnoreCase(cloudInstanceId: String): Asset?

    // Callers pass lower-cased ids; the general_ci collation matches them against any stored casing
    // while still letting idx_asset_cloud_instance_account serve the IN list.
    @io.micronaut.data.annotation.Query("SELECT a FROM Asset a WHERE a.cloudInstanceId IN (:instanceIds)")
    fun findByNormalizedCloudInstanceIdIn(instanceIds: Collection<String>): List<Asset>

    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a WHERE a.crowdStrikeLastImportedAt IS NOT NULL
            OR a.owner = :ownerLiteral
            ORDER BY a.id
    """, countQuery = "SELECT COUNT(a) FROM Asset a WHERE a.crowdStrikeLastImportedAt IS NOT NULL OR a.owner = :ownerLiteral")
    fun findCleanupPopulation(ownerLiteral: String, pageable: io.micronaut.data.model.Pageable): io.micronaut.data.model.Page<Asset>

    fun findByCrowdStrikeLastImportedAtBefore(cutoff: LocalDateTime): List<Asset>

    /** Retention candidates require both an old import and old or unknown provider contact. */
    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a
        WHERE a.crowdStrikeLastImportedAt < :cutoff
          AND (a.crowdStrikeAgentSeenAt IS NULL OR a.crowdStrikeAgentSeenAt < :agentCutoff)
    """)
    fun findCrowdStrikeStaleExcludingAgentSeen(cutoff: LocalDateTime, agentCutoff: LocalDateTime): List<Asset>

    /**
     * Record that CrowdStrike reported these assets as managed devices.
     *
     * Written from the reconcile-stale call's Stage-1 queried-host population, which — unlike
     * `crowdStrikeLastImportedAt` — includes hosts that returned zero findings. That makes this
     * the only sound "has an EDR agent" signal; see EdrCoverageKpiService.
     *
     * A bulk UPDATE rather than a load-mutate-save loop: a daily run's population is thousands
     * of assets, and this bypasses the persistence context entirely (callers already clear it).
     */
    @io.micronaut.data.annotation.Query(
        "UPDATE Asset a SET a.crowdStrikeAgentSeenAt = :seenAt WHERE a.id IN (:ids) " +
            "AND (a.crowdStrikeAgentSeenAt IS NULL OR a.crowdStrikeAgentSeenAt < :seenAt)"
    )
    fun stampCrowdStrikeAgentSeenAt(ids: Collection<Long>, seenAt: LocalDateTime): Long

    /**
     * Count assets that have ever been imported by CrowdStrike (timestamp not null).
     * Used as the denominator for the stale-asset cleanup safety brake.
     */
    @io.micronaut.data.annotation.Query(
        "SELECT COUNT(a) FROM Asset a WHERE a.crowdStrikeLastImportedAt IS NOT NULL"
    )
    fun countCrowdStrikeTracked(): Long

    /**
     * Feature 087 — rule B: legacy CrowdStrike-imported assets that pre-date
     * the `crowdstrike_last_imported_at` column. Four-part fence:
     *   - `owner = :ownerLiteral` (canonical "CrowdStrike Import" string)
     *   - `crowdStrikeLastImportedAt IS NULL`
     *   - no `manualCreator` (manually-created rows are protected)
     *   - no `scanUploader` (scan-uploaded rows are protected)
     *   - `COALESCE(lastSeen, updatedAt, createdAt) < cutoff` (any of the
     *     three timestamps; falls through in that order)
     */
    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a
        WHERE a.owner = :ownerLiteral
          AND a.crowdStrikeLastImportedAt IS NULL
          AND a.manualCreator IS NULL
          AND a.scanUploader IS NULL
          AND COALESCE(a.lastSeen, a.updatedAt, a.createdAt) < :cutoff
    """)
    fun findLegacyCrowdStrikeStale(ownerLiteral: String, cutoff: LocalDateTime): List<Asset>

    /**
     * Feature 087 — count of legacy CrowdStrike-origin assets (rule-B fence
     * minus the cutoff filter). Widens the safety-brake denominator in
     * CrowdStrikeCleanupAuditService when `include-legacy=true`.
     */
    @io.micronaut.data.annotation.Query("""
        SELECT COUNT(a) FROM Asset a
        WHERE a.owner = :ownerLiteral
          AND a.crowdStrikeLastImportedAt IS NULL
          AND a.manualCreator IS NULL
          AND a.scanUploader IS NULL
    """)
    fun countLegacyCrowdStrikeTotal(ownerLiteral: String): Long

    /**
     * Find AWS assets within a set of account IDs.
     * Used by `asset-match-clear` to scope deletion candidates to the accounts
     * actually covered by the snapshot — assets in other accounts are off-limits.
     *
     * "AWS asset" means `cloudInstanceId IS NOT NULL` (we match on the EC2
     * instance ID; assets without one cannot participate in the match).
     */
    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a
        WHERE a.cloudInstanceId IS NOT NULL
          AND a.cloudInstanceId <> ''
          AND a.cloudAccountId IN :accountIds
    """)
    fun findAwsAssetsInAccounts(accountIds: Collection<String>): List<Asset>

    /**
     * Find all AWS assets that can participate in EC2 instance matching.
     * Used by strict/global asset-match-clear and uncovered-account diagnostics.
     */
    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a
        WHERE a.cloudInstanceId IS NOT NULL
          AND a.cloudInstanceId <> ''
    """)
    fun findAllAwsAssetsWithInstanceId(): List<Asset>

    /**
     * Denominator for the asset-match-clear safety brake.
     */
    @io.micronaut.data.annotation.Query("""
        SELECT COUNT(a) FROM Asset a
        WHERE a.cloudInstanceId IS NOT NULL
          AND a.cloudInstanceId <> ''
          AND a.cloudAccountId IN :accountIds
    """)
    fun countAwsAssetsInAccounts(accountIds: Collection<String>): Long

    /**
     * Denominator for strict/global asset-match-clear safety brake.
     */
    @io.micronaut.data.annotation.Query("""
        SELECT COUNT(a) FROM Asset a
        WHERE a.cloudInstanceId IS NOT NULL
          AND a.cloudInstanceId <> ''
    """)
    fun countAllAwsAssetsWithInstanceId(): Long

    @io.micronaut.data.annotation.Query(
        value = """
            SELECT COUNT(*)
            FROM ${AssetCurrentnessSql.EC2_ASSETS} a
        """,
        nativeQuery = true
    )
    fun countCurrentAwsAssetsWithInstanceId(): Long



    /**
     * EDR-coverage KPI: EC2 instances excluded from the denominator by an approved,
     * still-active "No EDR possible" exception.
     *
     * `e.kind = 'NO_EDR'` is plain equality with no IS-NULL fallback — deliberately the
     * opposite of ExceptionMatchSql.EXCEPTION_MATCH. There, tolerating NULL fails safe
     * (a legacy row keeps suppressing); here it would fail dangerously, silently reading
     * every legacy exception as an EDR exemption and deflating the fleet's denominator.
     */
    @io.micronaut.data.annotation.Query(
        value = """
            SELECT COUNT(*) FROM ${AssetCurrentnessSql.EC2_ASSETS} a
            WHERE EXISTS (
                  SELECT 1 FROM vulnerability_exception e
                  WHERE e.kind = 'NO_EDR'
                    AND e.scope = 'ASSET'
                    AND e.asset_id = a.id
                    AND (e.expiration_date IS NULL OR e.expiration_date > NOW())
              )
        """,
        nativeQuery = true
    )
    fun countEc2AssetsExcludedByNoEdrException(): Long

    /**
     * EDR-coverage KPI numerator: EC2 instances CrowdStrike reported as managed devices
     * recently, excluding those exempted by an active NO_EDR exception.
     *
     * Recency (rather than "ever seen") is what makes this measure CURRENT coverage: a box
     * whose sensor stops reporting drops out of the numerator once its stamp ages past the
     * window, instead of counting as protected forever.
     */
    @io.micronaut.data.annotation.Query(
        value = """
            SELECT COUNT(*) FROM ${AssetCurrentnessSql.EC2_ASSETS} a
            WHERE a.crowdstrike_agent_seen_at IS NOT NULL
              AND a.crowdstrike_agent_seen_at >= :freshCutoff
              AND NOT EXISTS (
                  SELECT 1 FROM vulnerability_exception e
                  WHERE e.kind = 'NO_EDR'
                    AND e.scope = 'ASSET'
                    AND e.asset_id = a.id
                    AND (e.expiration_date IS NULL OR e.expiration_date > NOW())
              )
        """,
        nativeQuery = true
    )
    fun countEc2AssetsWithFreshCrowdStrikeAgent(freshCutoff: LocalDateTime): Long

    /**
     * Whether the agent-seen signal has ever been written.
     *
     * Distinguishes "0% coverage" from "no import has run since this feature was deployed" —
     * without it, a fresh deployment would confidently report 0% until the next CrowdStrike
     * import, which is a false alarm rather than a measurement.
     */
    @io.micronaut.data.annotation.Query(
        "SELECT COUNT(a) FROM Asset a WHERE a.crowdStrikeAgentSeenAt IS NOT NULL"
    )
    fun countAssetsWithAnyCrowdStrikeAgentSighting(): Long

    // MCP Tool Support - Feature 006: Asset inventory queries with pagination

    /**
     * Find assets by group membership (partial match in comma-separated groups field)
     */
    fun findByGroupsContaining(group: String): List<Asset>

    /**
     * Find assets by IP address (partial match, case-insensitive)
     */
    fun findByIpContainingIgnoreCase(ip: String): List<Asset>

    /**
     * Find all assets with pagination support
     */
    override fun findAll(pageable: Pageable): Page<Asset>

    /**
     * Find assets by name with pagination support (partial match, case-insensitive)
     */
    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND LOWER(a.name) LIKE LOWER(CONCAT('%', :name, '%'))" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND LOWER(a.name) LIKE LOWER(CONCAT('%', :name, '%'))")
    fun findByNameContainingIgnoreCase(name: String, pageable: Pageable): Page<Asset>

    /**
     * Find assets the caller may see, with pagination.
     *
     * Used by the MCP get_assets / get_all_assets_detail tools. Both previously read the whole
     * asset table with findAll() and filtered in Kotlin, so cost grew with the table instead of
     * the requested page — the same defect described on VulnerabilityRepository.findByAssetIdIn.
     *
     * @param ids The asset IDs the caller may see (must be non-empty; callers short-circuit
     *            on an empty set before querying)
     * @param pageable Pagination parameters; the query orders by name and ID
     */
    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids)" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids)")
    fun findByIdIn(ids: Collection<Long>, pageable: Pageable): Page<Asset>

    /**
     * Find assets the caller may see whose name contains the given fragment, with pagination.
     *
     * Replaces a Pageable.UNPAGED read of every name match followed by a Kotlin subList.
     *
     * @param ids The asset IDs the caller may see (must be non-empty)
     * @param name Case-insensitive fragment matched against the asset name
     * @param pageable Pagination parameters
     */
    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND LOWER(a.name) LIKE LOWER(CONCAT('%', :name, '%'))" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND LOWER(a.name) LIKE LOWER(CONCAT('%', :name, '%'))")
    fun findByIdInAndNameContainingIgnoreCase(
        ids: Collection<Long>,
        name: String,
        pageable: Pageable
    ): Page<Asset>

    /**
     * Find assets by id with their workgroups eagerly fetched.
     *
     * Reading `asset.workgroups` after the session closes throws
     * "Cannot lazily initialize collection of role 'com.secman.domain.Asset.workgroups'", which
     * made the MCP get_all_assets_detail tool fail for every caller. The fetch join populates
     * the collection before detachment.
     *
     * Deliberately NOT paginated: callers pass an id set that is already one page. Combining a
     * collection fetch join with a Pageable makes Hibernate apply the limit in memory after
     * loading every matching row — reintroducing the unbounded read documented on
     * VulnerabilityRepository.findByAssetIdIn.
     *
     * @param ids Asset IDs from an already-paginated result (at most one page)
     */
    @io.micronaut.data.annotation.Query("SELECT DISTINCT a FROM Asset a LEFT JOIN FETCH a.workgroups WHERE a.id IN (:ids)")
    fun findAllWithWorkgroups(ids: Collection<Long>): List<Asset>

    // Paged variants of the type / owner / ip / group filters used by the MCP get_assets and
    // get_all_assets_detail tools. The List-returning versions above are unbounded by
    // construction — findByType("SERVER") is effectively findAll() — and the tools sliced their
    // results in Kotlin. Each filter needs two forms: one restricted to the caller's accessible
    // ids, one unrestricted for ADMIN.

    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.type = :type" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.type = :type")
    fun findByType(type: String, pageable: Pageable): Page<Asset>

    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND a.type = :type" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND a.type = :type")
    fun findByIdInAndType(ids: Collection<Long>, type: String, pageable: Pageable): Page<Asset>

    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.owner = :owner" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.owner = :owner")
    fun findByOwner(owner: String, pageable: Pageable): Page<Asset>

    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND a.owner = :owner" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND a.owner = :owner")
    fun findByIdInAndOwner(ids: Collection<Long>, owner: String, pageable: Pageable): Page<Asset>

    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND LOWER(a.ip) LIKE LOWER(CONCAT('%', :ip, '%'))" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND LOWER(a.ip) LIKE LOWER(CONCAT('%', :ip, '%'))")
    fun findByIpContainingIgnoreCase(ip: String, pageable: Pageable): Page<Asset>

    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND LOWER(a.ip) LIKE LOWER(CONCAT('%', :ip, '%'))" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND LOWER(a.ip) LIKE LOWER(CONCAT('%', :ip, '%'))")
    fun findByIdInAndIpContainingIgnoreCase(
        ids: Collection<Long>,
        ip: String,
        pageable: Pageable
    ): Page<Asset>

    /**
     * `groups` is a comma-separated String column, so "contains" is a LIKE match rather than a
     * collection membership test — same semantics as the unpaged findByGroupsContaining above.
     */
    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.groups LIKE CONCAT('%', :group, '%')" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.groups LIKE CONCAT('%', :group, '%')")
    fun findByGroupsContaining(group: String, pageable: Pageable): Page<Asset>

    @io.micronaut.data.annotation.Query(value = "SELECT a FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND a.groups LIKE CONCAT('%', :group, '%')" + " ORDER BY a.name, a.id", countQuery = "SELECT COUNT(a) FROM Asset a WHERE " + AssetCurrentnessSql.JPQL + " AND a.id IN (:ids) AND a.groups LIKE CONCAT('%', :group, '%')")
    fun findByIdInAndGroupsContaining(
        ids: Collection<Long>,
        group: String,
        pageable: Pageable
    ): Page<Asset>

    // Workgroup-Based Access Control - Feature 008

    /** Explicit assets in enabled groups with direct membership. */
    @io.micronaut.data.annotation.Query(
        """
        SELECT DISTINCT a FROM Asset a JOIN a.workgroups w JOIN w.users u
        WHERE u.id = :userId AND w.enabled = true
        ORDER BY a.name ASC
        """
    )
    fun findAccessibleByWorkgroupMembership(userId: Long): List<Asset>

    /**
     * Find assets in specific workgroups
     * Used for admin workgroup management views
     *
     * @param workgroupId The workgroup ID to filter by
     * @return List of assets in the specified workgroup
     */
    fun findByWorkgroupsIdOrderByNameAsc(workgroupId: Long): List<Asset>

    /**
     * Find assets by cloud account IDs
     * Used for Account Vulns view to filter assets by user's AWS account mappings
     *
     * @param cloudAccountIds List of AWS account IDs to filter by
     * @return List of assets in the specified AWS accounts
     */
    fun findByCloudAccountIdIn(cloudAccountIds: List<String>): List<Asset>

    /**
     * Find assets that belong to any of the specified workgroups
     * Used for WG Vulns feature (022-wg-vulns-handling)
     * Feature 073: Uses LEFT JOIN FETCH to eagerly load workgroups with LAZY loading.
     *
     * This query joins the asset table with the asset_workgroups join table
     * and filters by workgroup IDs. Returns distinct assets to avoid duplicates
     * when an asset belongs to multiple specified workgroups.
     *
     * @param workgroupIds List of workgroup IDs to filter by
     * @return List of distinct assets in the specified workgroups (empty list if none)
     */
    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT a FROM Asset a
        LEFT JOIN FETCH a.workgroups
        WHERE a.id IN (
            SELECT DISTINCT a2.id FROM Asset a2
            JOIN a2.workgroups w
            WHERE w.id IN :workgroupIds
        )
        ORDER BY a.name ASC
    """)
    fun findByWorkgroupIdIn(workgroupIds: List<Long>): List<Asset>

    /**
     * Find distinct AD domains from all assets
     * Used for filter dropdown population in Current Vulnerabilities view
     *
     * @return List of distinct AD domain names (non-null, non-empty), ordered alphabetically
     */
    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT a.adDomain
        FROM Asset a
        WHERE ${AssetCurrentnessSql.JPQL} AND a.adDomain IS NOT NULL
        AND a.adDomain != ''
        ORDER BY a.adDomain
    """)
    fun findDistinctAdDomains(): List<String>

    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT a.adDomain FROM Asset a
        WHERE ${AssetCurrentnessSql.JPQL} AND a.id IN (:assetIds) AND a.adDomain <> ''
        ORDER BY a.adDomain
    """)
    fun findDistinctAdDomainsForAssets(assetIds: Collection<Long>): List<String>

    /**
     * Find distinct AWS cloud account IDs from all assets
     * Used for filter dropdown population in Current Vulnerabilities view
     *
     * @return List of distinct cloud account IDs (non-null, non-empty), ordered alphabetically
     */
    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT a.cloudAccountId
        FROM Asset a
        WHERE ${AssetCurrentnessSql.JPQL} AND a.cloudAccountId IS NOT NULL
        AND a.cloudAccountId != ''
        ORDER BY a.cloudAccountId
    """)
    fun findDistinctCloudAccountIds(): List<String>

    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT a.cloudAccountId FROM Asset a
        WHERE ${AssetCurrentnessSql.JPQL} AND a.id IN (:assetIds) AND a.cloudAccountId <> ''
        ORDER BY a.cloudAccountId
    """)
    fun findDistinctCloudAccountIdsForAssets(assetIds: Collection<Long>): List<String>

    /**
     * Find distinct OS versions from all assets
     * Used to populate the operating-system exception scope input
     *
     * @return List of distinct OS version strings (non-null, non-empty), ordered alphabetically
     */
    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT a.osVersion
        FROM Asset a
        WHERE ${AssetCurrentnessSql.JPQL} AND a.osVersion IS NOT NULL
        AND a.osVersion != ''
        ORDER BY a.osVersion
    """)
    fun findDistinctOsVersions(): List<String>

    // Database Optimization - Feature: Database Structure Optimization

    /**
     * Find assets by AD domain (case-insensitive match)
     * Optimized query for domain-based access control filtering
     * Uses index: idx_asset_ad_domain
     *
     * @param domains List of AD domain names (lowercase)
     * @return List of assets matching any of the specified domains
     */
    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a
        WHERE LOWER(a.adDomain) IN :domains
        ORDER BY a.name ASC
    """)
    fun findByAdDomainInIgnoreCase(domains: List<String>): List<Asset>

    /**
     * Find assets by name or name starting with "name." (FQDN check)
     * Used to detect duplicate assets (e.g. "server1" vs "server1.domain.com")
     *
     * @param name The short hostname
     * @return List of potential duplicate assets
     */
    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a
        WHERE a.name = :name
        OR a.name LIKE CONCAT(:name, '.%')
    """)
    fun findPotentialDuplicates(name: String): List<Asset>

    /**
     * Find CrowdStrike assets by their source-owned hostname, falling back to [Asset.name]
     * only for rows that predate source-hostname tracking.
     */
    @io.micronaut.data.annotation.Query("""
        SELECT a FROM Asset a
        WHERE a.crowdStrikeMatchName = :name
        OR a.crowdStrikeMatchName LIKE CONCAT(:name, '.%')
    """)
    fun findPotentialCrowdStrikeMatches(name: String): List<Asset>

    @io.micronaut.data.annotation.Query(value = """
        SELECT a FROM Asset a
        WHERE a.crowdStrikeMatchName = :hostname
    """, countQuery = """
        SELECT COUNT(a) FROM Asset a
        WHERE a.crowdStrikeMatchName = :hostname
    """)
    fun findCrowdStrikeReplacementCandidates(hostname: String, pageable: Pageable): Page<Asset>

    /** Assets holding one EC2 instance in one account, whatever their name; bounded like the hostname lookup. */
    @io.micronaut.data.annotation.Query(value = """
        SELECT a FROM Asset a
        WHERE a.cloudInstanceId = :instanceId AND a.cloudAccountId = :accountId
        ORDER BY a.id
    """, countQuery = """
        SELECT COUNT(a) FROM Asset a
        WHERE a.cloudInstanceId = :instanceId AND a.cloudAccountId = :accountId
    """)
    fun findCrowdStrikeInstanceOwners(instanceId: String, accountId: String, pageable: Pageable): Page<Asset>

    @io.micronaut.data.annotation.Query(value = """
        SELECT a FROM Asset a
        WHERE a.crowdStrikeMatchName IN (:hostnames)
        ORDER BY a.id
    """, countQuery = """
        SELECT COUNT(a) FROM Asset a
        WHERE a.crowdStrikeMatchName IN (:hostnames)
    """)
    fun findStoredByExactHostnames(hostnames: List<String>, pageable: Pageable): Page<Asset>

    // Feature 054: Products Overview - Asset queries by product

    /**
     * Find assets running a specific product with access control and pagination
     * Returns distinct assets that have vulnerabilities with the specified product
     *
     * @param product The product name to search for (exact match on vulnerableProductVersions)
     * @param accessibleAssetIds Set of asset IDs the user has access to
     * @param pageable Pagination parameters
     * @return Page of assets running the specified product
     */
    @io.micronaut.data.annotation.Query(
        value = """
            SELECT DISTINCT a FROM Asset a
            JOIN Vulnerability v ON v.asset.id = a.id
            WHERE ${AssetCurrentnessSql.JPQL} AND v.vulnerableProductVersions = :product
            AND a.id IN :accessibleAssetIds
            ORDER BY a.name ASC
        """,
        countQuery = """
            SELECT COUNT(DISTINCT a.id) FROM Asset a
            JOIN Vulnerability v ON v.asset.id = a.id
            WHERE ${AssetCurrentnessSql.JPQL} AND v.vulnerableProductVersions = :product
            AND a.id IN :accessibleAssetIds
        """
    )
    fun findAssetsByProductWithAccessControl(
        product: String,
        accessibleAssetIds: Set<Long>,
        pageable: Pageable
    ): Page<Asset>

    /**
     * Find assets running a specific product for admin users (no access control) with pagination
     * Returns distinct assets that have vulnerabilities with the specified product
     *
     * @param product The product name to search for (exact match on vulnerableProductVersions)
     * @param pageable Pagination parameters
     * @return Page of assets running the specified product
     */
    @io.micronaut.data.annotation.Query(
        value = """
            SELECT DISTINCT a FROM Asset a
            JOIN Vulnerability v ON v.asset.id = a.id
            WHERE ${AssetCurrentnessSql.JPQL} AND v.vulnerableProductVersions = :product
            ORDER BY a.name ASC
        """,
        countQuery = """
            SELECT COUNT(DISTINCT a.id) FROM Asset a
            JOIN Vulnerability v ON v.asset.id = a.id
            WHERE ${AssetCurrentnessSql.JPQL} AND v.vulnerableProductVersions = :product
        """
    )
    fun findAssetsByProductForAll(
        product: String,
        pageable: Pageable
    ): Page<Asset>

    /**
     * Find all assets running a specific product with access control (no pagination)
     * Used for export functionality
     *
     * @param product The product name to search for
     * @param accessibleAssetIds Set of asset IDs the user has access to
     * @return List of all assets running the specified product
     */
    // "NoLimit" is deliberate and bounded: SELECT DISTINCT on the ASSET side yields at most one row
    // per asset (thousands), never one per vulnerability, however many vulnerability rows match.
    // Both callers need the complete set — an Excel export and the broadcast recipient resolver —
    // so pagination would change behaviour rather than just cost.
    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT a FROM Asset a
        JOIN Vulnerability v ON v.asset.id = a.id
        WHERE ${AssetCurrentnessSql.JPQL} AND v.vulnerableProductVersions = :product
        AND a.id IN :accessibleAssetIds
        ORDER BY a.name ASC
    """)
    fun findAssetsByProductWithAccessControlNoLimit(
        product: String,
        accessibleAssetIds: Set<Long>
    ): List<Asset>

    /**
     * Find all assets running a specific product (admin view, no pagination)
     * Used for export functionality
     *
     * @param product The product name to search for
     * @return List of all assets running the specified product
     */
    @io.micronaut.data.annotation.Query("""
        SELECT DISTINCT a FROM Asset a
        JOIN Vulnerability v ON v.asset.id = a.id
        WHERE ${AssetCurrentnessSql.JPQL} AND v.vulnerableProductVersions = :product
        ORDER BY a.name ASC
    """)
    fun findAssetsByProductForAllNoLimit(product: String): List<Asset>

    // Network Zone filtering - Port Scan Addon

    /**
     * Find internet-facing assets (EXTERNAL or DMZ) that have an IP address.
     * Used by the CLI port-scan command to determine scan targets.
     *
     * Intentionally has no LIMIT, and must not gain one: the consumer scans the returned hosts, so
     * a truncated list would silently scan a partial attack surface — a correctness bug, not a
     * performance win. Bounded in practice by the EXTERNAL/DMZ-with-IP subset of `asset`
     * (hundreds), ADMIN-only, and not reached from any page render.
     */
    @io.micronaut.data.annotation.Query(
        value = """
            SELECT a.* FROM asset a
            WHERE a.network_zone IN ('EXTERNAL', 'DMZ')
            AND a.ip IS NOT NULL
            AND a.ip != ''
            ORDER BY a.name ASC
        """,
        nativeQuery = true
    )
    fun findInternetFacingWithIp(): List<Asset>

    /**
     * Nullify the manualCreator reference when a user is deleted.
     * Preserves the asset record (and its access via other dimensions like
     * workgroup/owner) without blocking user deletion via the
     * assets.manual_creator_id → users.id FK.
     */
    @io.micronaut.data.annotation.Query(
        "UPDATE Asset a SET a.manualCreator = NULL WHERE a.manualCreator.id = :userId"
    )
    fun nullifyManualCreatorForUser(userId: Long): Int

    /**
     * Nullify the scanUploader reference when a user is deleted.
     * Preserves the asset record without blocking user deletion via the
     * assets.scan_uploader_id → users.id FK.
     */
    @io.micronaut.data.annotation.Query(
        "UPDATE Asset a SET a.scanUploader = NULL WHERE a.scanUploader.id = :userId"
    )
    fun nullifyScanUploaderForUser(userId: Long): Int
}

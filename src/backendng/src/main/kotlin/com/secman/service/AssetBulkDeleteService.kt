package com.secman.service

import com.secman.dto.BulkDeleteResult
import com.secman.repository.AssetRepository
import com.secman.repository.VulnerabilityRepository
import com.secman.repository.ScanResultRepository
import com.secman.repository.ScanPortRepository
import io.micronaut.transaction.annotation.Transactional
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Service for bulk asset deletion operations
 *
 * Related Requirements:
 *
 * Performance Target:
 * - Delete 10K+ assets in <30 seconds (SC-001)
 *
 * Concurrency Control:
 * - Uses AtomicBoolean semaphore for first-request-wins pattern
 * - Second concurrent request returns 409 Conflict
 */
@Singleton
open class AssetBulkDeleteService(
    private val assetRepository: AssetRepository,
    private val vulnerabilityRepository: VulnerabilityRepository,
    private val scanResultRepository: ScanResultRepository,
    private val scanPortRepository: ScanPortRepository,
    private val entityManager: EntityManager
) {

    private val log = LoggerFactory.getLogger(AssetBulkDeleteService::class.java)

    // Semaphore for concurrent delete protection
    private val deletionInProgress = AtomicBoolean(false)

    /**
     * Custom exception for concurrent bulk delete attempts
     */
    class ConcurrentOperationException(message: String) : RuntimeException(message)

    /**
     * Delete all assets with manual cascade delete
     * FR-003, FR-007, FR-008: Transactional delete with cascade and rollback
     *
     * @return BulkDeleteResult with counts of deleted entities
     * @throws ConcurrentOperationException if another bulk delete is in progress
     */
    @Transactional
    open fun deleteAllAssets(): BulkDeleteResult {
        // Check semaphore - throw exception if another delete is in progress
        if (!deletionInProgress.compareAndSet(false, true)) {
            log.warn("Bulk delete rejected - another operation already in progress")
            throw ConcurrentOperationException("Bulk asset deletion already in progress")
        }

        try {
            log.info("Starting bulk delete of all assets...")

            // Count entities before deletion
            val assetCount = assetRepository.count().toInt()
            val vulnCount = vulnerabilityRepository.count().toInt()
            val scanResultCount = scanResultRepository.count().toInt()
            val scanPortCount = scanPortRepository.count().toInt()

            log.info("Entities to delete: $assetCount assets, $vulnCount vulnerabilities, $scanResultCount scan results, $scanPortCount scan ports")

            // Manual cascade delete in correct order (children first)
            // Step 1: Nullify demand.existing_asset_id references (preserves demand records)
            val nullifiedDemands = entityManager
                .createNativeQuery("UPDATE demand SET existing_asset_id = NULL WHERE existing_asset_id IS NOT NULL")
                .executeUpdate()
            log.info("Nullified $nullifiedDemands demand asset references")

            // Step 2: Clear asset-workgroup join table (native SQL)
            val deletedWorkgroupLinks = entityManager
                .createNativeQuery("DELETE FROM asset_workgroups")
                .executeUpdate()
            log.info("Deleted $deletedWorkgroupLinks asset-workgroup links")

            // Bulk JPQL bypasses entity cascades. Remove integration children before
            // their runs/subjects and vulnerability projections; keep scanner configuration.
            listOf(
                "DELETE FROM integration_attachment",
                "DELETE FROM web_exposure",
                "DELETE FROM pqc_observation",
                "DELETE FROM pqc_status_period",
                "DELETE FROM aws_public_ip",
                "DELETE FROM integration_privacy_category",
                "DELETE FROM integration_privacy_summary",
                "DELETE FROM web_component",
                "DELETE FROM integration_finding",
                "DELETE FROM integration_run",
                "DELETE FROM integration_subject",
                "DELETE FROM asset_tag"
            ).forEach { sql -> entityManager.createNativeQuery(sql).executeUpdate() }
            log.info("Deleted integration results, subject bindings, and asset tags")

            // Step 3: Delete all vulnerabilities
            vulnerabilityRepository.deleteAll()
            log.info("Deleted $vulnCount vulnerabilities")

            // Step 4: Delete all scan ports (children of scan results)
            scanPortRepository.deleteAll()
            log.info("Deleted $scanPortCount scan ports")

            // Step 5: Delete all scan results
            scanResultRepository.deleteAll()
            log.info("Deleted $scanResultCount scan results")

            // Step 6: Delete all assets
            assetRepository.deleteAll()
            log.info("Deleted $assetCount assets")

            // Clear EntityManager cache to prevent stale data
            entityManager.clear()
            log.info("EntityManager cache cleared")

            val result = BulkDeleteResult.success(assetCount, vulnCount, scanResultCount)
            log.info("Bulk delete completed successfully: ${result.message}")

            return result

        } finally {
            // Always release semaphore
            deletionInProgress.set(false)
            log.debug("Bulk delete semaphore released")
        }
    }
}

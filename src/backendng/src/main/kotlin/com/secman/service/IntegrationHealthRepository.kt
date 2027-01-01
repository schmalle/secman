package com.secman.service

import com.secman.domain.IntegrationScanner
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import jakarta.transaction.Transactional
import java.time.Instant

@Singleton
@Transactional
open class IntegrationHealthRepository(private val em: EntityManager) {
    open fun scannerIdsAfter(after: Long): List<Long> = em.createQuery(
        "SELECT c.id FROM IntegrationScanner c WHERE c.id > :after ORDER BY c.id", Long::class.javaObjectType
    ).setParameter("after", after).setMaxResults(100).resultList

    /**
     * Marks the newly stale subjects of an enabled scanner and returns how many this call claimed.
     * One conditional update, so each incident is claimed once across backend nodes.
     */
    open fun claimStaleSubjects(id: Long, now: Instant): Int {
        val scanner = em.find(IntegrationScanner::class.java, id) ?: return 0
        if (!scanner.enabled) return 0
        return em.createQuery(
            "UPDATE IntegrationSubject s SET s.staleNotifiedAt = :now WHERE s.scannerId = :scanner " +
                "AND s.staleNotifiedAt IS NULL AND coalesce(s.lastSuccessfulScanAt, s.createdAt) < :cutoff " +
                // A recent deliberate skip shows the scans still run.
                "AND (coalesce(s.lastStatus, '') <> 'SKIPPED' OR s.lastScanAt < :cutoff) " +
                "AND NOT EXISTS (SELECT r.id FROM AwsPublicIp r WHERE r.assetId = s.assetId " +
                "AND (r.retiredAt IS NOT NULL OR r.scannable = false))"
        ).setParameter("now", now).setParameter("scanner", id)
            .setParameter("cutoff", now.minusSeconds(scanner.staleAfterHours * 3600L)).executeUpdate()
    }
}

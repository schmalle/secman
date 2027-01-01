package com.secman.domain

import jakarta.persistence.*
import org.hibernate.annotations.BatchSize
import java.time.Instant

@Entity
@Table(name = "integration_privacy_summary", uniqueConstraints = [
    UniqueConstraint(name = "uk_integration_privacy_subject", columnNames = ["subject_id"])
])
/** Latest personal-data summary of a source subject: counts only, no table names or file locations. */
class IntegrationPrivacySummary(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(name = "subject_id", nullable = false) var subjectId: Long = 0,
    @Column(name = "run_id", nullable = false) var runId: Long = 0,
    @Column(name = "potential_processing", nullable = false) var potentialProcessing: Boolean = false,
    @Column(nullable = false) var traces: Int = 0,
    @Column(name = "table_count", nullable = false) var tableCount: Int = 0,
    @Column(name = "special_categories", nullable = false) var specialCategories: Boolean = false,
    @Column(name = "lifecycle_evidence", nullable = false) var lifecycleEvidence: Boolean = false,
    @Column(name = "data_in_repository", nullable = false) var dataInRepository: Boolean = false,
    @Column(length = 64) var revision: String? = null,
    @Column(name = "observed_at", nullable = false) var observedAt: Instant = Instant.EPOCH,
    @ElementCollection
    @CollectionTable(name = "integration_privacy_category", joinColumns = [JoinColumn(name = "summary_id")])
    @MapKeyColumn(name = "category", length = 50)
    @Column(name = "file_count", nullable = false)
    @BatchSize(size = 100)
    var categories: MutableMap<String, Int> = mutableMapOf()
)

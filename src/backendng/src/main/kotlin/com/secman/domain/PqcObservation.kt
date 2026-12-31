package com.secman.domain

import jakarta.persistence.*
import java.time.Instant

@Entity
@Table(name = "pqc_observation", uniqueConstraints = [
    UniqueConstraint(name = "uk_pqc_observation_endpoint", columnNames = ["asset_id", "host", "port"])
], indexes = [Index(name = "idx_pqc_observation_status", columnList = "status")])
/** Latest post-quantum TLS observation for one asset endpoint; overwritten only by a newer run. */
class PqcObservation(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(name = "asset_id", nullable = false) var assetId: Long = 0,
    @Column(name = "scanner_id", nullable = false) var scannerId: Long = 0,
    @Column(name = "last_run_id", nullable = false) var lastRunId: Long = 0,
    @Column(nullable = false, length = 255) var host: String = "",
    @Column(nullable = false) var port: Int = 443,
    @Column(nullable = false, length = 20) var status: String = "",
    @Column(name = "ip", length = 45) var ipAddress: String? = null,
    @Column var tls13: Boolean? = null,
    @Column(name = "pq_group", length = 64) var pqGroup: String? = null,
    @Column(name = "preferred_group", length = 64) var preferredGroup: String? = null,
    @Column(name = "draft_kyber") var draftKyber: Boolean? = null,
    @Column(length = 500) var reason: String? = null,
    @Column(name = "certificate_key", length = 100) var certificateKey: String? = null,
    @Column(name = "certificate_signature", length = 100) var certificateSignature: String? = null,
    @Column(name = "certificate_quantum_vulnerable") var certificateQuantumVulnerable: Boolean? = null,
    @Column(name = "first_seen_at", nullable = false) var firstSeenAt: Instant = Instant.EPOCH,
    @Column(name = "observed_at", nullable = false) var observedAt: Instant = Instant.EPOCH,
    @Column(name = "status_changed_at", nullable = false) var statusChangedAt: Instant = Instant.EPOCH
)

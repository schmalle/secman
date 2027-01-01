package com.secman.domain

import jakarta.persistence.*
import java.time.Instant

@Entity
@Table(name = "pqc_status_period", indexes = [
    Index(name = "idx_pqc_period_endpoint", columnList = "asset_id,host,port,ended_at"),
    Index(name = "idx_pqc_period_ended", columnList = "ended_at")
])
/** One stretch of time during which an endpoint kept the same post-quantum status; [endedAt] is null for the current one. */
class PqcStatusPeriod(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(name = "asset_id", nullable = false) var assetId: Long = 0,
    @Column(nullable = false, length = 255) var host: String = "",
    @Column(nullable = false) var port: Int = 443,
    @Column(nullable = false, length = 20) var status: String = "",
    @Column(name = "started_at", nullable = false) var startedAt: Instant = Instant.EPOCH,
    @Column(name = "last_observed_at", nullable = false) var lastObservedAt: Instant = Instant.EPOCH,
    @Column(name = "ended_at") var endedAt: Instant? = null
)

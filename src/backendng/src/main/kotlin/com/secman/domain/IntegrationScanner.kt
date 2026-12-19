package com.secman.domain

import jakarta.persistence.*
import java.time.Instant

@Entity
@Table(name = "integration_scanner", uniqueConstraints = [
    UniqueConstraint(name = "uk_integration_scanner_system_key", columnNames = ["system_key"])
])
class IntegrationScanner(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false, length = 200) var name: String = "",
    @Column(nullable = false, length = 20) var source: String = "",
    @Column(name = "service_user_id", nullable = false) var serviceUserId: Long = 0,
    @Column(name = "stale_after_hours", nullable = false) var staleAfterHours: Int = 24,
    @Column(nullable = false) var enabled: Boolean = true,
    @Column(name = "last_stale_notified_at") var lastStaleNotifiedAt: Instant? = null,
    /** Set only for internal scanners provisioned by the direct-run endpoint; null for registered scanners. */
    @Column(name = "system_key", length = 64) var systemKey: String? = null,
    /** Web host of the one GitHub instance a DEPENDABOT_COLLECTOR scanner may report for; null for every other kind. */
    @Column(name = "github_instance", length = 255) var githubInstance: String? = null
)

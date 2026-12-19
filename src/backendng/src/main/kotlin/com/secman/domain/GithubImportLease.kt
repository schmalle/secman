package com.secman.domain

import jakarta.persistence.*
import java.time.Instant

/**
 * The one row (`name = 'github-import'`) that serialises imports across backend instances. It is
 * acquired and renewed with conditional UPDATEs in `GithubImportLeaseRepository`; a crashed holder
 * loses it when [lockedUntil] passes.
 */
@Entity
@Table(name = "github_import_lease", uniqueConstraints = [UniqueConstraint(name = "uk_ghlease_name", columnNames = ["name"])])
data class GithubImportLease(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "name", nullable = false, length = 64)
    var name: String = LEASE_NAME,

    @Column(name = "holder", length = 128)
    var holder: String? = null,

    @Column(name = "run_id")
    var runId: Long? = null,

    @Column(name = "locked_until")
    var lockedUntil: Instant? = null
) {
    companion object {
        const val LEASE_NAME = "github-import"
    }
}

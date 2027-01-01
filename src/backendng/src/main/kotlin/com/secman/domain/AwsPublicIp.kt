package com.secman.domain

import jakarta.persistence.*
import java.time.Instant

@Entity
@Table(name = "aws_public_ip", uniqueConstraints = [
    UniqueConstraint(name = "uk_aws_public_ip_asset", columnNames = ["asset_id"]),
    UniqueConstraint(name = "uk_aws_public_ip_account", columnNames = ["ip", "account_id"]),
    UniqueConstraint(name = "uk_aws_public_ip_active", columnNames = ["active_ip"])
], indexes = [Index(name = "idx_aws_public_ip_account", columnList = "account_id")])
/** Register entry of one AWS public address in one account; the address itself is a normal asset. */
class AwsPublicIp(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(name = "asset_id", nullable = false) var assetId: Long = 0,
    @Column(nullable = false, length = 45) var ip: String = "",
    @Column(name = "account_id", nullable = false, length = 12) var accountId: String = "",
    @Column(length = 100) var label: String? = null,
    @Column(nullable = false) var scannable: Boolean = true,
    @Column(name = "imported_owner", length = 255) var importedOwner: String? = null,
    @Column(name = "source_observed_at", nullable = false) var sourceObservedAt: Instant = Instant.EPOCH,
    @Column(name = "first_imported_at", nullable = false) var firstImportedAt: Instant = Instant.EPOCH,
    @Column(name = "last_imported_at", nullable = false) var lastImportedAt: Instant = Instant.EPOCH,
    @Column(name = "retired_at") var retiredAt: Instant? = null
) {
    /** Set only while active, so its unique index allows one active row per address. */
    @Column(name = "active_ip", insertable = false, updatable = false,
        columnDefinition = "VARCHAR(45) GENERATED ALWAYS AS (IF(retired_at IS NULL, ip, NULL)) VIRTUAL")
    var activeIp: String? = null
}

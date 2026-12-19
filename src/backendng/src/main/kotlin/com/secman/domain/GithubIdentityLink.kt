package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.*
import java.time.Instant

/** How a GitHub login was tied to a verified e-mail; the order is the resolver's precedence. */
enum class GithubIdentitySource { OAUTH, MANUAL, SCIM, SIGNED_COMMIT }

/**
 * A GitHub account (instance + login) mapped to a verified corporate address. Only verified sources
 * exist: sign-in through the GitHub identity provider, an admin entry, SCIM, or a signature-verified
 * commit. Unverified commit or profile e-mails are never stored. One row per (instance, login, source)
 * so several sources for one login coexist and the resolver can apply its precedence.
 */
@Entity
@Table(name = "github_identity_link", uniqueConstraints = [UniqueConstraint(name = "uk_ghidentity", columnNames = ["github_instance", "github_login", "source"])], indexes = [Index(name = "idx_ghidentity_userid", columnList = "github_instance, github_user_id")])
@Serdeable
data class GithubIdentityLink(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "github_instance", nullable = false, length = 255)
    var githubInstance: String = "github.com",

    /** Lower-case login. */
    @Column(name = "github_login", nullable = false, length = 255)
    var githubLogin: String = "",

    /** GitHub's numeric account id (survives renames); null for manual and SCIM entries. */
    @Column(name = "github_user_id")
    var githubUserId: Long? = null,

    @Column(name = "email", nullable = false, length = 255)
    var email: String = "",

    /** SecMan user, when known; cleared when that user is deleted. */
    @Column(name = "user_id")
    var userId: Long? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 16)
    var source: GithubIdentitySource = GithubIdentitySource.MANUAL,

    @Column(name = "created_by", length = 255)
    var createdBy: String? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now()
)

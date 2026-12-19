package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.*
import java.time.Instant

/** Where a candidate owner came from; the declaration order is the tie-break order of the contract. */
enum class GithubContactSource { MANUAL, CUSTOM_PROPERTY, APP_REGISTER, CODEOWNERS, REPO_ADMIN, COMMIT_ACTIVITY, ORG_MAPPING }

/** Strength of the evidence. There is deliberately no LOW level. */
enum class GithubContactConfidence { AUTHORITATIVE, HIGH, MEDIUM }

/** Review state: an admin confirms or rejects a suggestion; a rejection survives rediscovery. */
enum class GithubContactStatus { SUGGESTED, CONFIRMED, REJECTED }

/**
 * A candidate owner of a repository with the evidence that produced it. [email] is empty while only
 * the GitHub login is known; both columns are `NOT NULL DEFAULT ''` so the plain unique key works on
 * MariaDB. The manual owner (`github_repository.owner_email`) is not stored here.
 */
@Entity
@Table(name = "github_repo_contact", uniqueConstraints = [UniqueConstraint(name = "uk_ghcontact", columnNames = ["github_repository_id", "source", "email", "github_login"])], indexes = [Index(name = "idx_ghcontact_seen", columnList = "last_seen_at")])
@Serdeable
data class GithubRepoContact(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "github_repository_id", nullable = false)
    var githubRepositoryId: Long = 0,

    @Column(name = "email", nullable = false, length = 255)
    var email: String = "",

    @Column(name = "github_login", nullable = false, length = 255)
    var githubLogin: String = "",

    @Column(name = "github_user_id")
    var githubUserId: Long? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 24)
    var source: GithubContactSource = GithubContactSource.CODEOWNERS,

    @Enumerated(EnumType.STRING)
    @Column(name = "confidence", nullable = false, length = 16)
    var confidence: GithubContactConfidence = GithubContactConfidence.MEDIUM,

    /** Stable machine key of the rule (see the contract's evidenceKeys), e.g. `codeowners.catch_all`. */
    @Column(name = "evidence_key", nullable = false, length = 96)
    var evidenceKey: String = "",

    /** Human readable evidence, e.g. `CODEOWNERS catch-all rule`. */
    @Column(name = "evidence", length = 512)
    var evidence: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    var status: GithubContactStatus = GithubContactStatus.SUGGESTED,

    @Column(name = "decided_by", length = 255)
    var decidedBy: String? = null,

    @Column(name = "decided_at")
    var decidedAt: Instant? = null,

    @Column(name = "first_seen_at", nullable = false)
    var firstSeenAt: Instant = Instant.now(),

    @Column(name = "last_seen_at", nullable = false)
    var lastSeenAt: Instant = Instant.now()
)

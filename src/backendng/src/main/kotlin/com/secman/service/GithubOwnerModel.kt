package com.secman.service

import java.time.Instant

/** Source and confidence names exactly as the shared contract spells them (`github-owner-resolution-v1.json`). */
object OwnerContract {
    val SOURCE_ORDER = listOf("MANUAL", "CUSTOM_PROPERTY", "APP_REGISTER", "CODEOWNERS", "REPO_ADMIN", "COMMIT_ACTIVITY", "ORG_MAPPING")
    val CONFIDENCE_ORDER = listOf("AUTHORITATIVE", "HIGH", "MEDIUM")
    val IDENTITY_ORDER = listOf("OAUTH", "MANUAL", "SCIM", "SIGNED_COMMIT")
    val CODEOWNERS_PATHS = listOf(".github/CODEOWNERS", "CODEOWNERS", "docs/CODEOWNERS")
    const val EVIDENCE_MANUAL = "manual"
    const val EVIDENCE_CONFIRMED = "confirmed"
    const val EVIDENCE_PROPERTY_PREFIX = "custom_property:"
}

/** Tunables of the resolution; the defaults are the contract's. */
data class OwnerResolverConfig(
    val customPropertyNames: List<String> = listOf("owner-email", "security-contact"),
    val trustedEmailDomains: List<String> = emptyList(),
    val commitLookbackDays: Int = 180,
    val maxRecipients: Int = 3,
    val minCommits: Int = 3,
    val topCommitters: Int = 2,
    val halfLifeDays: Int = 90,
    val botLogins: List<String> = listOf("dependabot", "renovate", "github-actions")
)

/** The repository an owner is resolved for. */
data class OwnerRepoRef(val instance: String, val owner: String, val name: String, val defaultBranch: String?, val htmlUrl: String)

/** A contact reference as stored: source name, e-mail and login (both may be empty). */
data class ContactRef(val source: String, val email: String, val login: String)

/** A CODEOWNERS file as read from the repository: its location and its text. */
data class CodeownersFile(val path: String, val text: String)

/** A GitHub account by login and, when known, numeric id. */
data class GhUser(val login: String, val githubId: Long? = null)

/** A team (`org/team`) with access to the repository and its permission level. */
data class TeamPermission(val slug: String, val permission: String)

/** An application register entry that names a GitHub repository. */
data class AppRegisterRow(val githubRepositoryUrl: String, val businessOwner: String, val applicationManager: String)

/** A SecMan user as the resolver needs it: username and address. */
data class SecmanUserRef(val username: String, val email: String)

/** A stored link from a GitHub login to a verified address and the source that verified it. */
data class IdentityLinkRef(val login: String, val email: String, val source: String)

/** One commit of the default branch as the collectors read it. */
data class CommitEvidence(
    val sha: String,
    val date: Instant,
    val authorLogin: String,
    val authorType: String,
    val committerLogin: String,
    val committerId: Long?,
    val committerEmail: String,
    val verified: Boolean,
    val verificationReason: String
)

/** What the custom property endpoint said: values, "not defined" (null) or "forbidden". */
data class PropertyEvidence(val values: Map<String, String?>? = null, val forbidden: Boolean = false)

/** Everything the resolver may look at; mirrors `inputs` of the contract vectors. */
data class OwnerInputs(
    val customProperties: PropertyEvidence = PropertyEvidence(),
    val manualOwnerEmail: String? = null,
    val confirmedContacts: List<ContactRef> = emptyList(),
    val rejectedContacts: List<ContactRef> = emptyList(),
    val appRegister: List<AppRegisterRow> = emptyList(),
    val secmanUsers: List<SecmanUserRef> = emptyList(),
    val codeowners: CodeownersFile? = null,
    val codeownersFiles: List<CodeownersFile> = emptyList(),
    val teams: Map<String, List<GhUser>> = emptyMap(),
    val collaboratorsAdmin: List<GhUser> = emptyList(),
    val teamsWithPermission: List<TeamPermission> = emptyList(),
    val commits: List<CommitEvidence> = emptyList(),
    val identityLinks: List<IdentityLinkRef> = emptyList(),
    val orgMappings: Map<String, String> = emptyMap()
)

/** Per-call narrowing of the recipients; null means no restriction, empty allows nothing. */
data class RecipientCall(val allowedDomains: List<String>? = null, val serverCeilingDomains: List<String>? = null)

/** A candidate owner with the source, confidence and rule that produced it. */
data class ResolvedContact(val source: String, val confidence: String, val email: String, val login: String, val evidenceKey: String)

/** The resolution of one repository: ordered contacts, the recipients chosen from them and why a repository is unowned. */
data class OwnerResolution(
    val contacts: List<ResolvedContact>,
    val recipients: List<String>,
    val unowned: Boolean,
    val propertyInvalid: Boolean,
    val rejectedByDomain: List<String>
)

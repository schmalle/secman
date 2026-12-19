package com.secman.service

import java.time.Duration
import java.time.Instant
import kotlin.math.pow

/**
 * Pure owner resolution of design section 5 and the contract `github-owner-resolution-v1.json`: no
 * I/O, no clock, no database. The vector test feeds it the contract's inputs; the discovery service
 * feeds it what the collectors and the database produced. secman_source runs the same rules.
 */
object GithubOwnerResolver {

    /** A contact before ordering; the e-mail is already normalised. */
    private class Candidate(val source: String, val confidence: String, val email: String, val login: String, val key: String) {
        fun toContact() = ResolvedContact(source, confidence, email, login, key)
    }

    /** Resolves the candidates, then the recipients, for one repository at the instant [now]. */
    fun resolve(
        repo: OwnerRepoRef,
        inputs: OwnerInputs,
        config: OwnerResolverConfig,
        call: RecipientCall,
        now: Instant
    ): OwnerResolution {
        val identities = IdentityIndex(inputs, config.trustedEmailDomains)
        val candidates = ArrayList<Candidate>()
        addManual(inputs, candidates)
        val property = propertyCandidates(inputs.customProperties, config)
        candidates += property.candidates
        addAppRegister(repo, inputs, candidates)
        addCodeowners(inputs, identities, candidates)
        addRepoAdmins(inputs, identities, candidates)
        addCommitActivity(inputs, config, identities, now, candidates)
        addOrgMapping(repo, inputs, candidates)
        val contacts = orderedContacts(candidates, inputs.rejectedContacts)
        val selection = selectRecipients(contacts, config.maxRecipients, call)
        return OwnerResolution(contacts, selection.recipients, selection.recipients.isEmpty(), property.invalid, selection.rejectedByDomain)
    }

    /** Links of verified commits (rule R9): committer login to the e-mail of its most recent such commit. */
    fun signedCommitLinks(commits: List<CommitEvidence>): Map<String, String> {
        val best = HashMap<String, Pair<Instant, String>>()
        for (c in commits) {
            val login = c.committerLogin.lowercase()
            val email = OwnerEmails.normalize(c.committerEmail)
            if (!c.verified || c.verificationReason != "valid" || login.isEmpty() || email == null || OwnerEmails.isNoReply(email)) continue
            val current = best[login]
            if (current == null || c.date.isAfter(current.first)) best[login] = c.date to email
        }
        return best.mapValues { it.value.second }
    }

    // ---- recipients (rules R6 and R7) ------------------------------------------------------------

    /** Recipients chosen from [contacts] (already ordered, rejections removed) and the domains the filters removed. */
    data class Selection(val recipients: List<String>, val rejectedByDomain: List<String>)

    /** Chooses the recipients (rule R6): manual or confirmed, else the custom property, else the highest level; capped, then filtered by domain. */
    fun selectRecipients(contacts: List<ResolvedContact>, maxRecipients: Int, call: RecipientCall): Selection {
        val decisive = contacts.filter { it.evidenceKey == OwnerContract.EVIDENCE_MANUAL || it.evidenceKey == OwnerContract.EVIDENCE_CONFIRMED }
            .ifEmpty { contacts.filter { it.source == "CUSTOM_PROPERTY" } }
            .ifEmpty { highestLevel(contacts) }
        val capped = decisive.map { it.email }.distinct().take(maxRecipients)
        val removed = sortedSetOf<String>()
        val kept = capped.filter { email ->
            val ok = OwnerEmails.inDomains(email, call.allowedDomains) && OwnerEmails.inDomains(email, call.serverCeilingDomains)
            if (!ok) removed.add(OwnerEmails.domainOf(email))
            ok
        }
        return Selection(kept, removed.toList())
    }

    private fun highestLevel(contacts: List<ResolvedContact>): List<ResolvedContact> {
        for (level in listOf("HIGH", "MEDIUM")) {
            val at = contacts.filter { it.confidence == level }
            if (at.isNotEmpty()) return at
        }
        return emptyList()
    }

    // ---- sources ---------------------------------------------------------------------------------

    private fun addManual(inputs: OwnerInputs, out: MutableList<Candidate>) {
        OwnerEmails.normalize(inputs.manualOwnerEmail)?.let {
            out.add(Candidate("MANUAL", "AUTHORITATIVE", it, "", OwnerContract.EVIDENCE_MANUAL))
        }
        for (c in inputs.confirmedContacts) {
            out.add(Candidate(c.source, "AUTHORITATIVE", OwnerEmails.normalize(c.email) ?: c.email.lowercase(), c.login.lowercase(), OwnerContract.EVIDENCE_CONFIRMED))
        }
    }

    /** Candidates from the custom property and whether a defined property held no valid address. */
    private class PropertyResult(val candidates: List<Candidate>, val invalid: Boolean)

    /** Rule R4: the first configured name with a valid address wins; defined-but-invalid sets the flag. */
    private fun propertyCandidates(evidence: PropertyEvidence, config: OwnerResolverConfig): PropertyResult {
        val values = evidence.values ?: return PropertyResult(emptyList(), false)
        var defined = false
        for (name in config.customPropertyNames) {
            val raw = values[name] ?: continue
            defined = true
            val valid = raw.split(',', ';').mapNotNull { OwnerEmails.normalize(it) }.distinct().take(config.maxRecipients)
            if (valid.isNotEmpty()) {
                val key = OwnerContract.EVIDENCE_PROPERTY_PREFIX + name
                return PropertyResult(valid.map { Candidate("CUSTOM_PROPERTY", "AUTHORITATIVE", it, "", key) }, false)
            }
        }
        return PropertyResult(emptyList(), defined)
    }

    private fun addAppRegister(repo: OwnerRepoRef, inputs: OwnerInputs, out: MutableList<Candidate>) {
        val target = normalizeUrl(repo.htmlUrl)
        for (row in inputs.appRegister.filter { normalizeUrl(it.githubRepositoryUrl) == target }) {
            listOf(row.businessOwner to "app_register.business_owner", row.applicationManager to "app_register.application_manager")
                .forEach { (value, key) ->
                    val email = OwnerEmails.normalize(value) ?: userEmail(inputs.secmanUsers, value)
                    if (email != null) out.add(Candidate("APP_REGISTER", "HIGH", email, "", key))
                }
        }
    }

    private fun userEmail(users: List<SecmanUserRef>, username: String): String? =
        users.firstOrNull { it.username.equals(username.trim(), ignoreCase = true) }?.let { OwnerEmails.normalize(it.email) }

    /** Rule R15: scheme, trailing slash and `.git` are ignored; case too. */
    fun normalizeUrl(url: String): String {
        var u = url.lowercase().trimEnd('/')
        if (u.endsWith(".git")) u = u.removeSuffix(".git")
        return u.trimEnd('/').replace(Regex("^https?://"), "")
    }

    private fun addCodeowners(inputs: OwnerInputs, ids: IdentityIndex, out: MutableList<Candidate>) {
        val file = inputs.codeowners
            ?: OwnerContract.CODEOWNERS_PATHS.firstNotNullOfOrNull { path -> inputs.codeownersFiles.firstOrNull { it.path == path } }
            ?: return
        val (owners, key) = CodeownersParser.selectOwners(CodeownersParser.parse(file.text))
        for (token in owners) {
            val email = OwnerEmails.normalize(token)
            when {
                email != null -> out.add(Candidate("CODEOWNERS", "HIGH", email, "", key))
                "/" in token -> inputs.teams[token.removePrefix("@")].orEmpty().forEach { user ->
                    ids.emailOf(user.login)?.let { out.add(Candidate("CODEOWNERS", "MEDIUM", it, user.login.lowercase(), "codeowners.team_maintainer")) }
                }
                else -> ids.emailOf(token.removePrefix("@"))?.let { out.add(Candidate("CODEOWNERS", "HIGH", it, token.removePrefix("@"), key)) }
            }
        }
    }

    private fun addRepoAdmins(inputs: OwnerInputs, ids: IdentityIndex, out: MutableList<Candidate>) {
        for (user in inputs.collaboratorsAdmin) {
            ids.emailOf(user.login)?.let { out.add(Candidate("REPO_ADMIN", "MEDIUM", it, user.login.lowercase(), "repo_admin.direct")) }
        }
        for (team in inputs.teamsWithPermission.filter { it.permission == "admin" || it.permission == "maintain" }) {
            for (user in inputs.teams[team.slug.lowercase()].orEmpty()) {
                ids.emailOf(user.login)?.let { out.add(Candidate("REPO_ADMIN", "MEDIUM", it, user.login.lowercase(), "repo_admin.team")) }
            }
        }
    }

    private fun addCommitActivity(inputs: OwnerInputs, cfg: OwnerResolverConfig, ids: IdentityIndex, now: Instant, out: MutableList<Candidate>) {
        val bots = cfg.botLogins.map { it.lowercase() }.toSet()
        val score = HashMap<String, Double>()
        val count = HashMap<String, Int>()
        for (c in inputs.commits) {
            val login = c.committerLogin.lowercase()
            val ageDays = Duration.between(c.date, now).toMillis() / MILLIS_PER_DAY
            if (ageDays > cfg.commitLookbackDays || isBot(login, c, bots) || ids.emailOf(login) == null) continue
            score.merge(login, 0.5.pow(ageDays / cfg.halfLifeDays), Double::plus)
            count.merge(login, 1, Int::plus)
        }
        val ranked = score.keys.filter { count.getValue(it) >= cfg.minCommits }
            .sortedWith(compareBy({ -Math.round(score.getValue(it) * 1e9) }, { -count.getValue(it) }, { it }))
        ranked.take(cfg.topCommitters).forEach { out.add(Candidate("COMMIT_ACTIVITY", "MEDIUM", ids.emailOf(it)!!, it, "commit_activity.signed")) }
    }

    /** Rule R10 exclusions. */
    private fun isBot(login: String, c: CommitEvidence, bots: Set<String>): Boolean =
        login.endsWith("[bot]") || login.removeSuffix("[bot]") in bots || c.authorType == "Bot" ||
            login == "web-flow" || OwnerEmails.isNoReply(c.committerEmail.lowercase())

    private fun addOrgMapping(repo: OwnerRepoRef, inputs: OwnerInputs, out: MutableList<Candidate>) {
        OwnerEmails.normalize(inputs.orgMappings[repo.owner.lowercase()])?.let { out.add(Candidate("ORG_MAPPING", "MEDIUM", it, "", "org_mapping")) }
    }

    /** Rule R2: confidence, then source, then e-mail, then login. */
    val CONTACT_ORDER: Comparator<ResolvedContact> = compareBy<ResolvedContact>(
        { OwnerContract.CONFIDENCE_ORDER.indexOf(it.confidence) },
        { OwnerContract.SOURCE_ORDER.indexOf(it.source) },
        { it.email },
        { it.login }
    )

    /** Rules R3 and R5: drop rejected and duplicate candidates (first evidence key wins), then order. */
    private fun orderedContacts(candidates: List<Candidate>, rejected: List<ContactRef>): List<ResolvedContact> {
        val rejectedKeys = rejected.map { Triple(it.source, it.email.lowercase(), it.login.lowercase()) }.toSet()
        val seen = HashSet<Triple<String, String, String>>()
        return candidates.filter {
            val key = Triple(it.source, it.email, it.login)
            key !in rejectedKeys && seen.add(key)
        }.map { it.toContact() }.sortedWith(CONTACT_ORDER)
    }

    private const val MILLIS_PER_DAY = 86_400_000.0

    /** Login to verified address (rule R8): first source in OAUTH, MANUAL, SCIM, SIGNED_COMMIT order wins. */
    private class IdentityIndex(inputs: OwnerInputs, private val trusted: List<String>) {
        private val bySource = HashMap<String, MutableMap<String, String?>>()

        init {
            for (link in inputs.identityLinks) {
                firstWins(link.login.lowercase(), link.source, OwnerEmails.normalize(link.email))
            }
            signedCommitLinks(inputs.commits).forEach { (login, email) -> firstWins(login, "SIGNED_COMMIT", email) }
        }

        /** A key that is present, even with an invalid (null) address, is never replaced by a later row. */
        private fun firstWins(login: String, source: String, email: String?) {
            val sources = bySource.getOrPut(login) { HashMap() }
            if (!sources.containsKey(source)) sources[source] = email
        }

        /** The verified address of a login, or null when none is known or it is outside the trusted domains. */
        fun emailOf(login: String): String? {
            val sources = bySource[login.lowercase()] ?: return null
            val source = OwnerContract.IDENTITY_ORDER.firstOrNull { it in sources } ?: return null
            val email = sources[source] ?: return null
            return email.takeIf { trusted.isEmpty() || OwnerEmails.domainOf(it) in trusted.map { d -> d.lowercase() } }
        }
    }
}

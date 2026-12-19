package com.secman.service

import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubRepoContact

/** Builds the resolver's inputs from collected evidence plus what the database holds; shared by server-side discovery and the collector endpoint. */
object GithubOwnerInputs {

    fun of(
        ev: RepoEvidence, rows: List<GithubRepoContact>, register: List<AppRegisterRow>,
        users: List<SecmanUserRef>, links: List<IdentityLinkRef>, mappings: Map<String, String>
    ): OwnerInputs {
        fun ref(c: GithubRepoContact) = ContactRef(c.source.name, c.email, c.githubLogin)
        return OwnerInputs(
            customProperties = ev.properties, manualOwnerEmail = ev.repo.ownerEmail,
            confirmedContacts = rows.filter { it.status == GithubContactStatus.CONFIRMED }.map(::ref),
            rejectedContacts = rows.filter { it.status == GithubContactStatus.REJECTED }.map(::ref),
            appRegister = register, secmanUsers = users, codeowners = ev.codeowners,
            teams = ev.teams.mapKeys { it.key.lowercase() }, collaboratorsAdmin = ev.admins,
            teamsWithPermission = ev.teamsWithPermission, commits = ev.commits, identityLinks = links, orgMappings = mappings
        )
    }

    /** GitHub numeric ids of every login the evidence names, by lower-case login. */
    fun githubIds(ev: RepoEvidence): Map<String, Long> =
        (ev.admins + ev.teams.values.flatten()).filter { it.githubId != null }.associate { it.login.lowercase() to it.githubId!! } +
            ev.commits.filter { it.committerId != null }.associate { it.committerLogin.lowercase() to it.committerId!! }
}

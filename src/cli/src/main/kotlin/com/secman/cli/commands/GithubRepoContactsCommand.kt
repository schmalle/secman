package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import jakarta.inject.Inject
import jakarta.inject.Singleton
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import picocli.CommandLine.ParentCommand
import picocli.CommandLine.ScopeType

/**
 * Lists the candidate owners of one repository with source, confidence and evidence
 * (`GET /api/github/repositories/{id}/contacts`, ADMIN/VULN/SECCHAMPION); the `confirm` and `reject`
 * subcommands record a decision for `--contact ID`. A rejection survives rediscovery.
 */
@Singleton
@Command(
    name = "github-repo-contacts",
    description = ["Review the candidate owners of a GitHub repository (list, confirm, reject)"],
    mixinStandardHelpOptions = true,
    subcommands = [ConfirmGithubRepoContactCommand::class, RejectGithubRepoContactCommand::class]
)
// Lists the contacts; the subcommands share --repo through the parent.
class GithubRepoContactsCommand : GithubOwnerCli(), Runnable {

    @Option(names = ["--repo"], description = ["Repository, owner/name"], required = true, scope = ScopeType.INHERIT)
    lateinit var repo: String

    @Option(names = ["--instance"], description = ["GitHub instance when the name exists on several"], scope = ScopeType.INHERIT)
    var instance: String? = null

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    override fun run() = exitWith { list() }

    /** Returns the process exit code. */
    internal fun list(): Int {
        val (url, token) = login(cliHttpClient)
        val id = GithubRepoLookup.idOf(cliHttpClient, url, token, repo, instance)
        val rows = cliHttpClient.getList("$url/api/github/repositories/$id/contacts", token) ?: throw RuntimeException("Could not read the contacts of $repo")
        if (rows.isEmpty()) println("No candidate owners for $repo (run github-owner-discovery first)")
        rows.forEach { c ->
            val who = listOf(c["email"], c["login"]?.toString()?.takeIf { it.isNotEmpty() }?.let { "@$it" }).filterNotNull().filter { it.toString().isNotEmpty() }.joinToString(" ")
            println("  #${c["contactId"]}  ${c["status"]}  ${c["confidence"]}  ${c["source"]}  $who${if (c["current"] == false) "  (not seen in the latest discovery)" else ""}")
            if (verbose) println("        ${c["evidence"] ?: c["evidenceKey"]}")
        }
        return 0
    }

    /** Records a decision for [contactId] and returns the exit code. */
    internal fun decide(contactId: Long, confirm: Boolean): Int {
        val (url, token) = login(cliHttpClient)
        val id = GithubRepoLookup.idOf(cliHttpClient, url, token, repo, instance)
        val verb = if (confirm) "confirm" else "reject"
        val (status, body) = cliHttpClient.postMapWithStatus("$url/api/github/repositories/$id/contacts/$contactId/$verb", emptyMap<String, Any>(), token)
        if (status == 404) {
            System.err.println("Error: contact $contactId not found on $repo")
            return 1
        }
        if (status !in 200..299) throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
        println("Contact $contactId ${body?.get("email")} is now ${body?.get("status")}")
        return 0
    }
}

/** `github-repo-contacts --repo owner/name confirm --contact ID`. */
@Singleton
@Command(name = "confirm", description = ["Confirm a candidate owner; it then counts as authoritative"], mixinStandardHelpOptions = true)
class ConfirmGithubRepoContactCommand : Runnable {
    @ParentCommand
    lateinit var parent: GithubRepoContactsCommand

    @Option(names = ["--contact"], description = ["Contact id from the list"], required = true)
    var contact: Long = 0

    override fun run() = parent.exitWith { parent.decide(contact, confirm = true) }
}

/** `github-repo-contacts --repo owner/name reject --contact ID`. */
@Singleton
@Command(name = "reject", description = ["Reject a candidate owner; it is not suggested again"], mixinStandardHelpOptions = true)
class RejectGithubRepoContactCommand : Runnable {
    @ParentCommand
    lateinit var parent: GithubRepoContactsCommand

    @Option(names = ["--contact"], description = ["Contact id from the list"], required = true)
    var contact: Long = 0

    override fun run() = parent.exitWith { parent.decide(contact, confirm = false) }
}

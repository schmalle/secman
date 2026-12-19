package com.secman.cli.commands

import jakarta.inject.Inject
import jakarta.inject.Singleton
import com.secman.cli.service.CliHttpClient
import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Option
import picocli.CommandLine.ParentCommand
import picocli.CommandLine.Spec
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Alert exceptions of GitHub repositories (`/api/github/repo-alert-exceptions`): `add`, `list`, `remove`.
 * A repository with an active exception receives no digest, non-decrease or new-critical mail.
 * Reads need ADMIN, VULN or SECCHAMPION; add and remove need ADMIN or VULN.
 */
@Singleton
@Command(
    name = "github-exceptions",
    description = ["Manage GitHub repository alert exceptions (add, list, remove)"],
    mixinStandardHelpOptions = true,
    subcommands = [AddGithubExceptionCommand::class, ListGithubExceptionsCommand::class, RemoveGithubExceptionCommand::class]
)
/** Prints the usage; every action is a subcommand. */
class GithubExceptionsCommand : GithubOwnerCli(), Runnable {

    @Spec
    lateinit var spec: CommandSpec

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    override fun run() {
        spec.commandLine().usage(System.out)
    }
}

/** `add --repo owner/name --reason text [--until 2027-01-31T00:00:00Z]`. */
@Singleton
@Command(name = "add", description = ["Exempt a repository from owner notifications"], mixinStandardHelpOptions = true)
class AddGithubExceptionCommand : Runnable {
    @ParentCommand
    lateinit var parent: GithubExceptionsCommand

    @Option(names = ["--repo"], description = ["Repository, owner/name"], required = true)
    lateinit var repo: String

    @Option(names = ["--instance"], description = ["GitHub instance when the name exists on several"])
    var instance: String? = null

    @Option(names = ["--reason"], description = ["Why the repository is exempt"], required = true)
    lateinit var reason: String

    @Option(names = ["--until"], description = ["ISO-8601 instant in the future; omit for no expiry"])
    var until: String? = null

    override fun run() = parent.exitWith { add() }

    /** Creates the exception and prints its id. */
    internal fun add(): Int {
        val expiry = try {
            until?.let { Instant.parse(it).toString() }
        } catch (e: DateTimeParseException) {
            System.err.println("Error: --until must be an ISO-8601 instant, e.g. 2027-01-31T00:00:00Z")
            return 2
        }
        val (url, token) = parent.login(parent.cliHttpClient)
        val id = GithubRepoLookup.idOf(parent.cliHttpClient, url, token, repo, instance)
        val body = mutableMapOf<String, Any>("githubRepositoryId" to id, "reason" to reason)
        expiry?.let { body["expirationDate"] = it }
        val (status, result) = parent.cliHttpClient.postMapWithStatus("$url/api/github/repo-alert-exceptions", body, token)
        if (status !in 200..299) throw RuntimeException(result?.get("error")?.toString() ?: "Backend returned HTTP $status")
        println("Exception ${result?.get("id")} created for $repo${expiry?.let { " until $it" }.orEmpty()}")
        return 0
    }
}

/** `list`. */
@Singleton
@Command(name = "list", description = ["List alert exceptions"], mixinStandardHelpOptions = true)
class ListGithubExceptionsCommand : Runnable {
    @ParentCommand
    lateinit var parent: GithubExceptionsCommand

    override fun run() = parent.exitWith { list() }

    /** Prints every exception. */
    internal fun list(): Int {
        val (url, token) = parent.login(parent.cliHttpClient)
        val rows = parent.cliHttpClient.getList("$url/api/github/repo-alert-exceptions", token)
            ?: throw RuntimeException("Could not read the alert exceptions")
        println("ID      REPOSITORY-ID  EXPIRES                 CREATED-BY            REASON")
        rows.forEach {
            println("%-7s %-14s %-23s %-21s %s".format(it["id"], it["githubRepositoryId"], it["expirationDate"] ?: "never", it["createdBy"], it["reason"]))
        }
        println("${rows.size} exception(s)")
        return 0
    }
}

/** `remove --id N`. */
@Singleton
@Command(name = "remove", description = ["Remove an exception so the repository is notified again"], mixinStandardHelpOptions = true)
class RemoveGithubExceptionCommand : Runnable {
    @ParentCommand
    lateinit var parent: GithubExceptionsCommand

    @Option(names = ["--id"], description = ["Exception id from list"], required = true)
    var exceptionId: Long = 0

    override fun run() = parent.exitWith { remove() }

    /** Deletes the exception; 404 is exit 1. */
    internal fun remove(): Int {
        val (url, token) = parent.login(parent.cliHttpClient)
        val (status, body) = parent.cliHttpClient.deleteWithStatus("$url/api/github/repo-alert-exceptions/$exceptionId", token)
        return when {
            status == 404 -> { System.err.println("Error: exception $exceptionId not found"); 1 }
            status !in 200..299 -> throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
            else -> { println("Removed exception $exceptionId"); 0 }
        }
    }
}

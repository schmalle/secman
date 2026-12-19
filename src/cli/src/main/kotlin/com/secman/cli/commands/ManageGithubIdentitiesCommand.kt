package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import jakarta.inject.Inject
import jakarta.inject.Singleton
import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Option
import picocli.CommandLine.ParentCommand
import picocli.CommandLine.Spec
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Manages the links from GitHub logins to verified e-mail addresses (`/api/github/identity-links`,
 * ADMIN): `add`, `list`, `remove` and `import --file links.csv` (columns `instance,login,email`).
 * The owner resolution turns a GitHub login into an owner address through these links.
 */
@Singleton
@Command(
    name = "manage-github-identities",
    description = ["Manage GitHub login to e-mail identity links (add, list, remove, import)"],
    mixinStandardHelpOptions = true,
    subcommands = [AddGithubIdentityCommand::class, ListGithubIdentitiesCommand::class, RemoveGithubIdentityCommand::class, ImportGithubIdentitiesCommand::class]
)
// Prints the usage; every action is a subcommand.
class ManageGithubIdentitiesCommand : GithubOwnerCli(), Runnable {

    @Spec
    lateinit var spec: CommandSpec

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    override fun run() {
        spec.commandLine().usage(System.out)
    }
}

/** `add --instance github.com --login jdoe --email jane.doe@corp.example`. */
@Singleton
@Command(name = "add", description = ["Add or update the manual link of a GitHub login"], mixinStandardHelpOptions = true)
class AddGithubIdentityCommand : Runnable {
    @ParentCommand
    lateinit var parent: ManageGithubIdentitiesCommand

    @Option(names = ["--instance"], description = ["GitHub web host (default github.com)"])
    var instance: String = "github.com"

    @Option(names = ["--login"], description = ["GitHub login"], required = true)
    lateinit var login: String

    @Option(names = ["--email"], description = ["Verified corporate address"], required = true)
    lateinit var email: String

    override fun run() = parent.exitWith {
        val (url, token) = parent.login(parent.cliHttpClient)
        val (status, body) = parent.cliHttpClient.postMapWithStatus(
            "$url/api/github/identity-links", mapOf("instance" to instance, "login" to login, "email" to email), token
        )
        if (status !in 200..299) throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
        println("Linked ${body?.get("login")} on ${body?.get("instance")} to ${body?.get("email")}")
        0
    }
}

/** `list [--search text]`. */
@Singleton
@Command(name = "list", description = ["List identity links"], mixinStandardHelpOptions = true)
class ListGithubIdentitiesCommand : Runnable {
    @ParentCommand
    lateinit var parent: ManageGithubIdentitiesCommand

    @Option(names = ["--search"], description = ["Part of a login or e-mail"])
    var search: String? = null

    override fun run() = parent.exitWith {
        val (url, token) = parent.login(parent.cliHttpClient)
        val query = search?.let { "&search=" + URLEncoder.encode(it, StandardCharsets.UTF_8) }.orEmpty()
        val (status, body) = parent.cliHttpClient.getMapWithStatus("$url/api/github/identity-links?size=200$query", token)
        if (status !in 200..299 || body == null) throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
        @Suppress("UNCHECKED_CAST")
        val rows = (body["content"] as? List<Map<*, *>>) ?: emptyList()
        println("ID      SOURCE         INSTANCE            LOGIN               EMAIL")
        rows.forEach { println("%-7s %-14s %-19s %-19s %s".format(it["linkId"], it["source"], it["instance"], it["login"], it["email"])) }
        println("${rows.size} of ${body["totalElements"]} link(s)")
        0
    }
}

/** `remove --id N`. */
@Singleton
@Command(name = "remove", description = ["Remove an identity link by id"], mixinStandardHelpOptions = true)
class RemoveGithubIdentityCommand : Runnable {
    @ParentCommand
    lateinit var parent: ManageGithubIdentitiesCommand

    @Option(names = ["--id"], description = ["Link id from list"], required = true)
    var linkId: Long = 0

    override fun run() = parent.exitWith {
        val (url, token) = parent.login(parent.cliHttpClient)
        val (status, body) = parent.cliHttpClient.deleteWithStatus("$url/api/github/identity-links/$linkId", token)
        when {
            status == 404 -> { System.err.println("Error: identity link $linkId not found"); 1 }
            status !in 200..299 -> throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
            else -> { println("Removed identity link $linkId"); 0 }
        }
    }
}

/** `import --file links.csv`: columns instance, login, email in any order; sent in chunks of 1000 rows. */
@Singleton
@Command(name = "import", description = ["Import identity links from a CSV (instance,login,email)"], mixinStandardHelpOptions = true)
class ImportGithubIdentitiesCommand : Runnable {
    @ParentCommand
    lateinit var parent: ManageGithubIdentitiesCommand

    @Option(names = ["--file", "-f"], description = ["CSV file"], required = true)
    lateinit var file: String

    override fun run() = parent.exitWith {
        val rows = readRows(File(file))
        val (url, token) = parent.login(parent.cliHttpClient)
        var created = 0
        var updated = 0
        val errors = mutableListOf<String>()
        rows.chunked(CHUNK).forEachIndexed { chunkIndex, chunk ->
            val (status, body) = parent.cliHttpClient.postMapWithStatus("$url/api/github/identity-links/import", mapOf("rows" to chunk), token)
            if (status !in 200..299 || body == null) throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
            created += (body["created"] as? Number)?.toInt() ?: 0
            updated += (body["updated"] as? Number)?.toInt() ?: 0
            @Suppress("UNCHECKED_CAST")
            (body["errors"] as? List<String>)?.forEach { errors.add("rows ${chunkIndex * CHUNK + 1}+: $it") }
        }
        println("Created: $created")
        println("Updated: $updated")
        println("Rejected: ${errors.size}")
        errors.take(MAX_SHOWN).forEach { println("  - $it") }
        if (errors.isNotEmpty() && created + updated == 0) 1 else 0
    }

    /** Reads the CSV; a missing file or column is an [IllegalArgumentException]. */
    internal fun readRows(source: File): List<Map<String, String>> {
        require(source.isFile) { "File not found: ${source.path}" }
        val lines = source.readLines().map { it.removePrefix("\uFEFF").trim() }.filter { it.isNotEmpty() }
        require(lines.isNotEmpty()) { "Empty file: ${source.path}" }
        val delimiter = listOf(',', ';', '\t').maxByOrNull { d -> lines.first().count { it == d } } ?: ','
        val header = lines.first().split(delimiter).map { it.trim().lowercase() }
        val missing = listOf("instance", "login", "email").filter { it !in header }
        require(missing.isEmpty()) { "CSV must have the columns ${missing.joinToString(", ")}" }
        require(lines.size - 1 <= MAX_ROWS) { "At most $MAX_ROWS rows per file" }
        return lines.drop(1).map { line ->
            val cols = line.split(delimiter).map { it.trim() }
            header.indices.associate { header[it] to cols.getOrElse(it) { "" } }.filterKeys { it in setOf("instance", "login", "email") }
        }
    }

    private companion object {
        const val CHUNK = 1000
        const val MAX_ROWS = 5000
        const val MAX_SHOWN = 20
    }
}

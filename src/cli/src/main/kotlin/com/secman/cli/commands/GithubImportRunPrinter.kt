package com.secman.cli.commands

/** Prints GitHub import runs the way both `import-github-repos` and `github-import-runs` show them. */
internal object GithubImportRunPrinter {

    /** Prints one run in full and returns the exit code it stands for: 0 for SUCCESS, 1 otherwise. */
    fun printRun(run: Map<*, *>, verbose: Boolean): Int {
        val status = run["status"].text("UNKNOWN")
        println("Import run ${run["id"]}: $status")
        println("Trigger:                  ${run["trigger"].text()} (${run["actor"].text("-")})")
        println("Started:                  ${run["startedAt"].text("-")}")
        println("Finished:                 ${run["finishedAt"].text("-")}")
        println("Repositories seen:        ${run["reposSeen"].text("0")}")
        println("Read OK:                  ${run["reposOk"].text("0")}")
        println("Failed:                   ${run["reposFailed"].text("0")}")
        println("No longer listed:         ${run["reposRemoved"].text("0")}")
        println("Open alerts:              ${run["alertsOpen"].text("0")}")
        println("Rate limited:             ${if (run["rateLimited"] == true) "yes" else "no"}")
        val errors = errorsOf(run)
        println("Errors:                   ${errors.size}")
        val shown = if (verbose) errors else errors.take(MAX_SHOWN_ERRORS)
        if (shown.isNotEmpty()) {
            println()
            shown.forEach { println("   - ${it.text()}") }
            if (shown.size < errors.size) println("   ... ${errors.size - shown.size} more (use --verbose)")
        }
        println()
        println(
            when (status) {
                "SUCCESS" -> "GitHub repository import completed successfully"
                "PARTIAL" -> "GitHub repository import completed with errors"
                else -> "GitHub repository import failed"
            }
        )
        return if (status == "SUCCESS") 0 else 1
    }

    /** One line per run: id, status, trigger, start, counts. */
    fun printTable(runs: List<Map<*, *>>) {
        val header = listOf("ID", "STATUS", "TRIGGER", "ACTOR", "STARTED", "SEEN", "FAILED", "ALERTS", "RATE-LIMITED")
        val lines = runs.map { r ->
            listOf(
                r["id"].text(), r["status"].text(), r["trigger"].text(), r["actor"].text("-"), r["startedAt"].text("-"),
                r["reposSeen"].text("0"), r["reposFailed"].text("0"), r["alertsOpen"].text("0"),
                if (r["rateLimited"] == true) "yes" else "no"
            )
        }
        val widths = header.indices.map { i -> (lines.map { it[i].length } + header[i].length).max() }
        fun format(cells: List<String>) = cells.indices.joinToString("  ") { cells[it].padEnd(widths[it]) }.trimEnd()
        println(format(header))
        lines.forEach { println(format(it)) }
        println()
        println("${runs.size} runs")
    }

    private fun errorsOf(run: Map<*, *>): List<Any?> = (run["errors"] as? List<*>) ?: emptyList<Any?>()

    /** Server text on one line: a run's error list is not trusted to be free of control characters. */
    private fun Any?.text(default: String = ""): String = (this?.toString() ?: default).replace(Regex("[\\r\\n\\t]+"), " ")

    private const val MAX_SHOWN_ERRORS = 20
}

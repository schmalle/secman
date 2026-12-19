package com.secman.service

/** Address and domain helpers of the owner resolution (contract rules R1 and R7). */
object OwnerEmails {
    private val VALID = Regex("^[a-z0-9._%+-]+@[a-z0-9-]+(\\.[a-z0-9-]+)+$")

    /** Trimmed, lower-cased address when it is valid, else null. */
    fun normalize(raw: String?): String? {
        val candidate = raw?.trim()?.lowercase() ?: return null
        return candidate.takeIf { VALID.matches(it) && it.length <= 255 }
    }

    fun domainOf(email: String): String = email.substringAfterLast('@')

    fun isNoReply(email: String): Boolean = email == "noreply@github.com" || email.endsWith("@users.noreply.github.com")

    /** Null list = no restriction, empty = nothing allowed. */
    fun inDomains(email: String, domains: List<String>?): Boolean =
        domains == null || domainOf(email) in domains.map { it.lowercase() }
}

/** One CODEOWNERS rule: the pattern and its valid owner tokens (lower-case). */
data class CodeownersRule(val pattern: String, val owners: List<String>) {
    val catchAll: Boolean get() = pattern in CATCH_ALL

    private companion object {
        val CATCH_ALL = setOf("*", "/*", "/**", "**")
    }
}

/** CODEOWNERS parsing and owner choice (contract rules R12 and R13). */
object CodeownersParser {
    /** Upper bound of rules read from one file. */
    const val MAX_RULES = 5000

    /** Reads the rules of a CODEOWNERS file; unusable owner tokens are dropped, at most [MAX_RULES] rules are read. */
    fun parse(text: String): List<CodeownersRule> {
        val rules = ArrayList<CodeownersRule>()
        for (line in text.replace("\r", "").split('\n')) {
            val tokens = splitTokens(stripComment(line).trim())
            if (tokens.isEmpty()) continue
            rules.add(CodeownersRule(tokens[0], tokens.drop(1).map { it.lowercase() }.filter(::validOwner)))
            if (rules.size >= MAX_RULES) break
        }
        return rules
    }

    /** Owner tokens that decide, and the evidence key: the last catch-all, else the two most frequent. */
    fun selectOwners(rules: List<CodeownersRule>): Pair<List<String>, String> {
        val catchAll = rules.lastOrNull { it.catchAll }
        if (catchAll != null) return catchAll.owners to "codeowners.catch_all"
        val counts = HashMap<String, Int>()
        rules.forEach { r -> r.owners.toSet().forEach { counts.merge(it, 1, Int::plus) } }
        val ranked = counts.keys.sortedWith(compareBy({ -counts.getValue(it) }, { it }))
        return ranked.take(2) to "codeowners.most_frequent"
    }

    /** `org/team` of every team token (without `@`) that can be selected, so collectors fetch their maintainers. */
    fun teamTokens(rules: List<CodeownersRule>): List<String> =
        rules.flatMap { it.owners }.filter { it.startsWith("@") && "/" in it }.map { it.substring(1) }.distinct()

    /** Logins (without `@`) named directly. */
    fun loginTokens(rules: List<CodeownersRule>): List<String> =
        rules.flatMap { it.owners }.filter { it.startsWith("@") && "/" !in it }.map { it.substring(1) }.distinct()

    private fun validOwner(token: String): Boolean =
        OwnerEmails.normalize(token) != null || (token.startsWith("@") && token.length > 1)

    /** Whitespace tokens; a backslash-escaped space stays inside its token. */
    private fun splitTokens(line: String): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '\\' && i + 1 < line.length && line[i + 1] == ' ' -> { current.append("\\ "); i += 2; continue }
                ch == ' ' || ch == '\t' -> if (current.isNotEmpty()) { tokens.add(current.toString()); current.setLength(0) }
                else -> current.append(ch)
            }
            i++
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }

    private fun stripComment(line: String): String {
        for (i in line.indices) {
            if (line[i] == '#' && (i == 0 || line[i - 1] == ' ' || line[i - 1] == '\t')) return line.substring(0, i)
        }
        return line
    }
}

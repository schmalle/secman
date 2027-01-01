package com.secman.service.awsip

import com.secman.dto.AwsIpIssue
import com.secman.util.EmailAddressValidator
import jakarta.inject.Singleton
import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVParser
import org.apache.commons.csv.CSVRecord
import java.io.UncheckedIOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

/** One accepted address of an account. */
data class ParsedAddress(val ip: String, val label: String?, val scannable: Boolean, val observedAt: Instant)

/** Everything the file says about one account; [owner] is null for a placeholder. */
data class ParsedAccount(
    val accountId: String,
    val observedAt: Instant,
    val owner: String?,
    val addresses: Map<String, ParsedAddress>,
    val hasRejection: Boolean
)

/** The accepted content plus what was wrong with the rest. */
data class ParsedFile(
    val rows: Int,
    val accounts: Map<String, ParsedAccount>,
    val issues: List<AwsIpIssue>,
    val rejected: Int,
    /** Addresses on rows with an unreadable account ID: they are in the file, whoever owns them. */
    val unattributed: Set<String> = emptySet()
) {
    val addressCount: Int get() = accounts.values.flatMapTo(HashSet()) { it.addresses.keys }.size
}

/** The file as a whole cannot be used. */
class AwsIpFileException(message: String) : RuntimeException(message)

/** The one parser of the AWS public IP file, whatever the entry point. */
@Singleton
class AwsPublicIpParser {
    companion object {
        const val MAX_BYTES = 5 * 1024 * 1024
        const val MAX_ROWS = 50_000
        const val MAX_ADDRESSES = 20_000
        private const val TIMESTAMP = "Timestamp"
        private const val ACCOUNT = "Account ID"
        private const val ADDRESSES = "Elastic IP"
        private const val OWNER = "Account Owner"
        private val HEADERS = listOf(TIMESTAMP, ACCOUNT, ADDRESSES, OWNER)
        private val PLACEHOLDERS = setOf("", "not found", "n/a", "unknown", "-")
        private val DIGITS = Regex("[0-9]{1,12}")
        private val ENTRY = Regex("([^\\s(]+)\\s*(?:\\((.*)\\))?")
        private val FORMATS = listOf("uuuu-MM-dd-HH:mm:ss", "uuuu-MM-dd'T'HH:mm:ss['Z']")
            .map { DateTimeFormatter.ofPattern(it).withResolverStyle(ResolverStyle.STRICT) }
    }

    /** Mutable collection state of one parse. */
    private class State(val now: Instant) {
        val accounts = LinkedHashMap<String, Builder>()
        val issues = mutableListOf<AwsIpIssue>()
        val padded = HashSet<String>()
        val distinct = HashSet<String>()
        val unattributed = HashSet<String>()
        var rejected = 0
        var rows = 0

        fun warn(line: Long, field: String, message: String, value: String) {
            issues += AwsIpIssue("WARNING", line, field, message, clean(value))
        }

        /** An error also counts towards the rejected total. */
        fun reject(line: Long, field: String, message: String, value: String) {
            issues += AwsIpIssue("ERROR", line, field, message, clean(value))
            rejected++
        }

        private fun clean(value: String) = value.filterNot { it.isISOControl() }.take(100)
    }

    /** One account while its rows are merged. */
    private class Builder {
        var observedAt: Instant? = null
        var owner: String? = null
        var ownerAt: Instant? = null
        var hasRejection = false
        val addresses = LinkedHashMap<String, ParsedAddress>()
    }

    /** Throws [AwsIpFileException] only when the file as a whole is unusable. */
    fun parse(content: ByteArray, now: Instant = Instant.now()): ParsedFile {
        if (content.size > MAX_BYTES) throw AwsIpFileException("File exceeds 5 MB")
        val text = decode(content).removePrefix("\uFEFF")
        val delimiter = if (';' in text.lineSequence().firstOrNull().orEmpty()) ';' else ','
        val state = State(now)
        try {
            CSVParser.parse(text, CSVFormat.DEFAULT.builder().setDelimiter(delimiter).setIgnoreEmptyLines(true).get())
                .use { parser -> readRecords(parser, state) }
        } catch (_: UncheckedIOException) {
            throw AwsIpFileException("Malformed CSV")
        }
        if (state.rows == 0) throw AwsIpFileException("The file has no data rows")
        return result(state)
    }

    private fun readRecords(parser: CSVParser, state: State) {
        val records = parser.iterator()
        if (!records.hasNext()) throw AwsIpFileException("Empty file")
        val header = records.next().map { it.trim().lowercase() }
        val columns = HEADERS.associateWith { name ->
            header.indexOf(name.lowercase()).takeIf { it >= 0 } ?: throw AwsIpFileException("Missing column: $name")
        }
        for (record in records) {
            if (record.all { it.isBlank() }) continue
            if (++state.rows > MAX_ROWS) throw AwsIpFileException("More than $MAX_ROWS rows")
            readRow(record, columns, parser.currentLineNumber, state)
        }
    }

    private fun readRow(record: CSVRecord, columns: Map<String, Int>, line: Long, state: State) {
        fun cell(name: String) = columns.getValue(name).let { if (it < record.size()) record.get(it).trim() else null }
        val accountId = account(cell(ACCOUNT).orEmpty(), line, state)
        if (accountId == null) {
            state.unattributed += publicAddresses(cell(ADDRESSES).orEmpty())
            return
        }
        val builder = state.accounts.getOrPut(accountId) { Builder() }
        val rawTime = cell(TIMESTAMP).orEmpty()
        val observedAt = timestamp(rawTime)?.takeIf { it <= state.now.plus(Duration.ofHours(24)) }
        val addresses = cell(ADDRESSES)
        val owner = cell(OWNER)
        if (observedAt == null || addresses == null || owner == null) {
            builder.hasRejection = true
            val field = if (observedAt == null) TIMESTAMP else ADDRESSES
            val message = if (observedAt == null) "Invalid or future timestamp" else "Incomplete row"
            state.reject(line, field, message, if (observedAt == null) rawTime else "")
            return
        }
        val newest = builder.observedAt
        if (newest == null || observedAt > newest) builder.observedAt = observedAt
        val ownerAt = builder.ownerAt
        val email = owner(owner, line, state)
        if (ownerAt == null || observedAt >= ownerAt) {
            builder.owner = email
            builder.ownerAt = observedAt
        }
        addresses(addresses, observedAt, line, builder, state)
    }

    private fun account(raw: String, line: Long, state: State): String? {
        if (!DIGITS.matches(raw)) {
            state.reject(line, ACCOUNT, "Account ID must be 1 to 12 digits", raw)
            return null
        }
        val padded = raw.padStart(12, '0')
        if (padded != raw && state.padded.add(padded)) state.warn(line, ACCOUNT, "Padded to 12 digits", raw)
        return padded
    }

    private fun timestamp(raw: String): Instant? = FORMATS.firstNotNullOfOrNull { format ->
        try { LocalDateTime.parse(raw, format).toInstant(ZoneOffset.UTC) } catch (_: DateTimeParseException) { null }
    }

    private fun owner(raw: String, line: Long, state: State): String? {
        val local = raw.substringBefore('@')
        val valid = raw.lowercase() !in PLACEHOLDERS && raw.length <= 255 && EmailAddressValidator.matchesPattern(raw) &&
            !local.startsWith('.') && !local.endsWith('.') && ".." !in local
        if (valid) return raw.lowercase()
        state.warn(line, OWNER, "No usable owner address; placeholder used", raw)
        return null
    }

    private fun addresses(cell: String, observedAt: Instant, line: Long, builder: Builder, state: State) {
        for (entry in entries(cell)) {
            val match = ENTRY.matchEntire(entry)
            val parsed = match?.let { PublicAddress.parse(it.groupValues[1]) } ?: PublicAddress.Invalid
            if (match == null || parsed !is PublicAddress.Public) {
                builder.hasRejection = true
                val message = if (parsed == PublicAddress.NotPublic) "Not a public address" else "Invalid address"
                state.reject(line, ADDRESSES, message, entry)
                continue
            }
            val label = match.groupValues[2].filterNot { it.isISOControl() }.trim().take(100).ifEmpty { null }
            val scannable = match.groupValues[2].contains("nat gateway", ignoreCase = true).not()
            merge(builder, ParsedAddress(parsed.canonical, label, scannable, observedAt))
            if (state.distinct.add(parsed.canonical) && state.distinct.size > MAX_ADDRESSES)
                throw AwsIpFileException("More than $MAX_ADDRESSES addresses")
        }
    }

    private fun entries(cell: String) = cell.split('|').map { it.trim() }.filter { it.isNotEmpty() }

    private fun publicAddresses(cell: String): List<String> = entries(cell).mapNotNull { entry ->
        ENTRY.matchEntire(entry)?.let { PublicAddress.parse(it.groupValues[1]) as? PublicAddress.Public }?.canonical
    }

    /** The newer row wins; between equally new entries a NAT gateway wins. */
    private fun merge(builder: Builder, next: ParsedAddress) {
        val known = builder.addresses[next.ip]
        val replaces = known == null || next.observedAt > known.observedAt ||
            (next.observedAt == known.observedAt && (!next.scannable || (known.scannable && known.label == null)))
        if (replaces) builder.addresses[next.ip] = next
    }

    private fun result(state: State): ParsedFile {
        val accounts = state.accounts.mapNotNull { (id, b) ->
            b.observedAt?.let { id to ParsedAccount(id, it, b.owner, b.addresses, b.hasRejection) }
        }.toMap()
        return ParsedFile(state.rows, accounts, state.issues, state.rejected, state.unattributed)
    }

    private fun decode(content: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString()
    } catch (_: CharacterCodingException) {
        throw AwsIpFileException("The file is not valid UTF-8")
    }
}

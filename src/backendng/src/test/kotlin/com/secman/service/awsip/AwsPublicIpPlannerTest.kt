package com.secman.service.awsip

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Every planning rule, without a database. */
class AwsPublicIpPlannerTest {
    private val a = "111111111111"
    private val b = "222222222222"
    private val old = Instant.parse("2027-01-01T08:00:00Z")
    private var nextId = 1L

    private fun line(ips: String, account: String = a, hour: Int = 10, owner: String = "a@example.test") =
        "2027-01-01-%02d:00:00;%s;%s;%s".format(hour, account, ips, owner)

    private fun plan(rows: List<RegisterRow>, vararg lines: String, massRetire: Boolean = false) =
        AwsPublicIpPlanner.plan(AwsPublicIpParser().parse(
            (listOf("Timestamp;Account ID;Elastic IP;Account Owner") + lines).joinToString("\n").toByteArray(),
            Instant.parse("2027-01-01T20:00:00Z")), rows, massRetire)

    private fun row(ip: String, account: String = a, owner: String = "a@example.test", imported: String? = owner,
                    at: Instant = old, retired: Boolean = false) =
        RegisterRow(nextId++, ip, account, null, true, owner, imported, at, retired)

    private fun AwsIpPlan.actions() = changes.map { it.action to it.ip }

    @Test
    fun `creates, keeps, retires and reactivates`() {
        val rows = listOf(row("5.6.7.8"), row("1.2.3.4"), row("8.8.8.8", retired = true))
        assertThat(plan(rows, line("5.6.7.8|8.8.8.8|9.9.9.9")).actions()).containsExactlyInAnyOrder(
            AwsIpAction.UNCHANGED to "5.6.7.8", AwsIpAction.REACTIVATE to "8.8.8.8",
            AwsIpAction.CREATE to "9.9.9.9", AwsIpAction.RETIRE to "1.2.3.4")
    }

    @Test
    fun `equal timestamps are a conflict that neither moves nor retires`() {
        val result = plan(listOf(row("5.6.7.8")), line("5.6.7.8"), line("5.6.7.8", b))
        assertThat(result.actions()).containsExactly(AwsIpAction.CONFLICT to "5.6.7.8")
        assertThat(result.counts.conflicts).isEqualTo(1)
    }

    @Test
    fun `the newest account wins and the holder's row moves`() {
        val change = plan(listOf(row("5.6.7.8")), line("5.6.7.8", b, hour = 11)).changes.single()
        assertThat(change.action).isEqualTo(AwsIpAction.MOVE)
        assertThat(change.previousAccountId).isEqualTo(a)
        val both = plan(emptyList(), line("5.6.7.8", hour = 9), line("5.6.7.8", b, hour = 11))
        assertThat(both.changes.single().accountId).isEqualTo(b)
    }

    @Test
    fun `newer register data of the holder beats an older claim`() {
        val rows = listOf(row("5.6.7.8", at = Instant.parse("2027-01-01T12:00:00Z")))
        assertThat(plan(rows, line("5.6.7.8", b)).changes).isEmpty()
    }

    @Test
    fun `an older file changes nothing for the account`() {
        val rows = listOf(row("5.6.7.8", at = Instant.parse("2027-01-01T12:00:00Z")))
        val result = plan(rows, line("1.2.3.4"))
        assertThat(result.changes).isEmpty()
        assertThat(result.counts.skippedOlder).isEqualTo(1)
        assertThat(result.counts.warnings).isEqualTo(1)
        assertThat(result.issues.single().line).isNull()
    }

    @Test
    fun `a rejected row or address prevents retirement`() {
        assertThat(plan(listOf(row("5.6.7.8")), line("10.0.0.1")).changes).isEmpty()
        assertThat(plan(listOf(row("5.6.7.8")), line(""), "bad;$a;;x@example.test").changes).isEmpty()
    }

    @Test
    fun `an empty address cell retires the account`() {
        assertThat(plan(listOf(row("5.6.7.8")), line("")).actions()).containsExactly(AwsIpAction.RETIRE to "5.6.7.8")
    }

    @Test
    fun `the brake needs more than 10 and more than 20 percent`() {
        fun rows(count: Int) = (1..count).map { row("8.8.4.$it") }
        fun keep(count: Int) = (1..count).joinToString("|") { "8.8.4.$it" }
        assertThat(plan(rows(10), line("")).blocked).isFalse()
        assertThat(plan(rows(11), line("")).blocked).isTrue()
        assertThat(plan(rows(11), line(""), massRetire = true).blocked).isFalse()
        assertThat(plan(rows(55), line(keep(44))).blocked).isFalse()
        assertThat(plan(rows(54), line(keep(43))).blocked).isTrue()
    }

    @Test
    fun `only a placeholder or untouched owner is replaced`() {
        fun owner(current: String, imported: String?, file: String) =
            plan(listOf(row("5.6.7.8", owner = current, imported = imported)), line("5.6.7.8", owner = file))
                .changes.single().owner
        assertThat(owner("CLI-IMPORT", null, "new@example.test")).isEqualTo("new@example.test")
        assertThat(owner("a@example.test", "a@example.test", "new@example.test")).isEqualTo("new@example.test")
        assertThat(owner("set@example.test", "a@example.test", "new@example.test")).isEqualTo("set@example.test")
        assertThat(owner("a@example.test", "a@example.test", "unknown")).isEqualTo("a@example.test")
    }

    private fun AwsIpPlan.warnings() = issues.filter { it.level == "WARNING" }.map { it.value }

    @Test
    fun `re-importing rows with different timestamps keeps every address`() {
        val rows = listOf(row("5.6.7.8", at = Instant.parse("2027-01-01T09:00:00Z")),
            row("1.2.3.4", at = Instant.parse("2027-01-01T10:00:00Z")))
        val result = plan(rows, line("5.6.7.8", hour = 9), line("1.2.3.4"))
        assertThat(result.actions()).containsExactlyInAnyOrder(
            AwsIpAction.UNCHANGED to "5.6.7.8", AwsIpAction.UNCHANGED to "1.2.3.4")
        assertThat(result.warnings()).isEmpty()
    }

    @Test
    fun `a corrected address on an earlier row is created`() {
        val rows = listOf(row("1.2.3.4", at = Instant.parse("2027-01-01T10:00:00Z")))
        assertThat(plan(rows, line("5.6.7.8", hour = 9), line("1.2.3.4")).actions()).containsExactlyInAnyOrder(
            AwsIpAction.CREATE to "5.6.7.8", AwsIpAction.UNCHANGED to "1.2.3.4")
    }

    @Test
    fun `an address retired after its row's timestamp stays retired and warns`() {
        val rows = listOf(row("5.6.7.8", at = Instant.parse("2027-01-01T11:00:00Z"), retired = true))
        val result = plan(rows, line("5.6.7.8", hour = 9), line("1.2.3.4", hour = 12))
        assertThat(result.actions()).containsExactly(AwsIpAction.CREATE to "1.2.3.4")
        assertThat(result.warnings()).containsExactly("5.6.7.8")
    }

    @Test
    fun `an address on a row with an unreadable account is not retired`() {
        val result = plan(listOf(row("5.6.7.8"), row("8.8.8.8")), line(""), line("5.6.7.8", "1.23E+11"))
        assertThat(result.actions()).containsExactly(AwsIpAction.RETIRE to "8.8.8.8")
        assertThat(result.counts.rejected).isEqualTo(1)
    }

    @Test
    fun `an address on a row with an unreadable account is not released by its holder`() {
        val rows = listOf(row("5.6.7.8", at = Instant.parse("2027-01-01T10:00:00Z")))
        val result = plan(rows, line("", hour = 11), line("5.6.7.8", b, hour = 9), line("5.6.7.8", "1.23E+11"))
        assertThat(result.changes).isEmpty()
    }
}

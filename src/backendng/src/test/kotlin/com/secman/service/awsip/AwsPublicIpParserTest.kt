package com.secman.service.awsip

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant

/** Every parsing rule of the file, including the address classifier. */
class AwsPublicIpParserTest {
    private val parser = AwsPublicIpParser()
    private val now = Instant.parse("2027-01-01T12:00:00Z")
    private val header = "Timestamp;Account ID;Elastic IP;Account Owner"

    private fun parse(vararg rows: String, head: String = header) =
        parser.parse((listOf(head) + rows).joinToString("\n").toByteArray(), now)

    private fun row(ips: String, account: String = "111111111111", time: String = "2027-01-01-10:00:00",
                    owner: String = "a@example.test") = "$time;$account;$ips;$owner"

    @Test
    fun `reads BOM, comma delimiter, header case, order and extra columns`() {
        val file = parser.parse(("\uFEFFaccount owner,ELASTIC IP,extra,account id,timestamp\n" +
            "A@Example.Test,5.6.7.8,x,111111111111,2027-01-01T10:00:00Z").toByteArray(), now)
        val account = file.accounts.getValue("111111111111")
        assertThat(account.owner).isEqualTo("a@example.test")
        assertThat(account.observedAt).isEqualTo(Instant.parse("2027-01-01T10:00:00Z"))
        assertThat(account.addresses.keys).containsExactly("5.6.7.8")
    }

    @Test
    fun `rejects unusable files`() {
        listOf(byteArrayOf(0xC3.toByte(), 0x28), "".toByteArray(), header.toByteArray(),
            "Timestamp;Account ID;Elastic IP\nx;1;y".toByteArray(), ByteArray(AwsPublicIpParser.MAX_BYTES + 1))
            .forEach { assertThatThrownBy { parser.parse(it, now) }.isInstanceOf(AwsIpFileException::class.java) }
    }

    @Test
    fun `limits rows and distinct addresses`() {
        assertThatThrownBy { parse(*Array(AwsPublicIpParser.MAX_ROWS + 1) { row("") }) }.hasMessageContaining("rows")
        val many = (0..AwsPublicIpParser.MAX_ADDRESSES).joinToString("|") { "8.${it / 65536}.${it / 256 % 256}.${it % 256}" }
        assertThatThrownBy { parse(row(many)) }.hasMessageContaining("addresses")
    }

    @Test
    fun `rejects invalid and far future timestamps and marks the account`() {
        val file = parse(row("5.6.7.8"), row("1.2.3.4", time = "2027-13-01-10:00:00"),
            row("8.8.8.8", time = "2027-01-03-10:00:00"))
        assertThat(file.rejected).isEqualTo(2)
        assertThat(file.accounts.getValue("111111111111").hasRejection).isTrue()
        assertThat(file.issues.map { it.line }).containsExactly(3L, 4L)
        assertThat(file.accounts.getValue("111111111111").addresses.keys).containsExactly("5.6.7.8")
    }

    @Test
    fun `pads accounts with one warning and rejects other notations`() {
        val file = parse(row("5.6.7.8", "11111111111"), row("1.2.3.4", "11111111111"), row("8.8.8.8", "1.23E+11"))
        assertThat(file.accounts.keys).containsExactly("011111111111")
        assertThat(file.issues.filter { it.field == "Account ID" }.map { it.level }).containsExactly("WARNING", "ERROR")
    }

    @Test
    fun `parses labels, NAT gateways and duplicates`() {
        val file = parse(row("5.6.7.8 (web)| |1.2.3.4 (NAT Gateway)|1.2.3.4|8.8.8.8 (" + "x".repeat(150) + ")"))
        val addresses = file.accounts.getValue("111111111111").addresses
        assertThat(addresses.getValue("5.6.7.8").label).isEqualTo("web")
        assertThat(addresses.getValue("5.6.7.8").scannable).isTrue()
        assertThat(addresses.getValue("1.2.3.4").scannable).isFalse()
        assertThat(addresses.getValue("8.8.8.8").label).hasSize(100)
    }

    @ParameterizedTest
    @ValueSource(strings = ["10.0.0.1", "172.16.0.1", "192.168.1.1", "127.0.0.1", "169.254.169.254", "100.64.0.1",
        "224.0.0.1", "192.0.2.1", "203.0.113.5", "198.18.0.1", "240.0.0.1", "0.0.0.0", "::1", "fe80::1", "fc00::1",
        "ff02::1", "2001:db8::1", "::ffff:8.8.8.8"])
    fun `non public addresses are rejected`(address: String) {
        assertThat(PublicAddress.parse(address)).isEqualTo(PublicAddress.NotPublic)
    }

    @ParameterizedTest
    @ValueSource(strings = ["example.com", "localhost", "1.2.3", "01.2.3.4", "1.2.3.256", "fe80::1%en0", "cafe"])
    fun `anything but a strict literal is invalid`(address: String) {
        assertThat(PublicAddress.parse(address)).isEqualTo(PublicAddress.Invalid)
    }

    @ParameterizedTest
    @CsvSource("5.6.7.8,5.6.7.8", "2600:0:0:0:0:0:0:1,2600::1", "2A00:1450:0:0:1:0:0:1,2a00:1450::1:0:0:1",
        "2600:1:0:1:1:1:1:1,2600:1:0:1:1:1:1:1")
    fun `public addresses are canonical`(literal: String, canonical: String) {
        assertThat(PublicAddress.parse(literal)).isEqualTo(PublicAddress.Public(canonical))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "Not found", "N/A", "unknown", "-", "nobody", ".a@example.test", "a.@example.test",
        "a..b@example.test"])
    fun `unusable owners become a warned placeholder`(owner: String) {
        val file = parse(row("5.6.7.8", owner = owner))
        assertThat(file.accounts.getValue("111111111111").owner).isNull()
        assertThat(file.issues).anyMatch { it.field == "Account Owner" && it.level == "WARNING" }
    }

    @Test
    fun `newest row wins per address and owner, and an empty cell is a valid account`() {
        val file = parse(row("5.6.7.8 (new)", time = "2027-01-01-11:00:00", owner = "new@example.test"),
            row("5.6.7.8 (NAT Gateway)|1.2.3.4", owner = "old@example.test"), row("", "222222222222"))
        val account = file.accounts.getValue("111111111111")
        assertThat(account.owner).isEqualTo("new@example.test")
        assertThat(account.addresses.getValue("5.6.7.8").label).isEqualTo("new")
        assertThat(account.addresses.keys).containsExactlyInAnyOrder("5.6.7.8", "1.2.3.4")
        assertThat(file.accounts.getValue("222222222222").addresses).isEmpty()
        assertThat(file.rows).isEqualTo(3)
    }
}

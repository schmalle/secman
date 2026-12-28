package com.secman.service.cyberdef

import com.secman.repository.UserMappingRepository
import com.secman.repository.WorkgroupAwsAccountRepository
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** Unit tests for the account picker's lookup; repositories are mocked. */
class CyberdefAccountDirectoryTest {
    private val mappings = mockk<UserMappingRepository>()
    private val workgroups = mockk<WorkgroupAwsAccountRepository>()
    private val directory = CyberdefAccountDirectory(mappings, workgroups)

    private val prefixes = mutableListOf<String>()
    private val contains = mutableListOf<String>()
    private val grantedPrefixes = mutableListOf<String>()
    private val pages = mutableListOf<Pageable>()

    private fun stub(named: List<Pair<String, String?>> = emptyList(), granted: List<String> = emptyList(),
                     mapped: List<Pair<String, String?>> = emptyList(), members: List<Pair<String, String?>> = emptyList()) {
        every { mappings.searchAwsAccounts(capture(prefixes), capture(contains), capture(pages)) } returns
            named.map { arrayOf<Any?>(it.first, it.second) }
        every { workgroups.searchGrantedAwsAccountIds(capture(grantedPrefixes), any()) } returns granted
        every { mappings.findEmailsByAwsAccountIdIn(any()) } returns mapped.map { arrayOf<Any?>(it.first, it.second) }
        every { workgroups.findMemberEmailsByAwsAccountIdIn(any()) } returns members.map { arrayOf<Any?>(it.first, it.second) }
    }

    @ParameterizedTest
    @CsvSource("-3,1", "0,1", "5,5", "20,20", "21,20", "5000,20")
    fun `the limit is clamped to 1 to 20 before searching`(limit: Int, expected: Int) {
        stub()

        directory.search("123", limit)

        assertThat(pages.single().size).isEqualTo(expected)
        assertThat(pages.single().number).isZero()
    }

    @Test
    fun `wildcards are stripped, underscores escaped and the term is lower-cased`() {
        stub()

        directory.search("  Pa%y_M\\ents; x'--  ", 10)

        assertThat(prefixes.single()).isEqualTo("pay\\_ments x--%")
        assertThat(contains.single()).isEqualTo("%pay\\_ments x--%")
        assertThat(grantedPrefixes.single()).isEqualTo(prefixes.single())
    }

    @Test
    fun `a missing query lists from the start and an over-long one is cut at 64 characters`() {
        stub()

        directory.search(null, 10)
        directory.search("a".repeat(200), 10)

        assertThat(prefixes[0]).isEqualTo("%")
        assertThat(contains[0]).isEqualTo("%%")
        assertThat(prefixes[1]).isEqualTo("a".repeat(64) + "%")
    }

    @Test
    fun `mapped and granted accounts are united, sorted and cut to the limit`() {
        stub(named = listOf("333333333333" to "gamma", "111111111111" to "  "), granted = listOf("222222222222", "111111111111"))

        val all = directory.search("", 20)
        val two = directory.search("", 2)

        assertThat(all.map { it.awsAccountId }).containsExactly("111111111111", "222222222222", "333333333333")
        assertThat(all.map { it.accountName }).containsExactly(null, null, "gamma")
        assertThat(two.map { it.awsAccountId }).containsExactly("111111111111", "222222222222")
    }

    @Test
    fun `reach counts distinct addresses case-insensitively across mappings and workgroups`() {
        stub(
            named = listOf("111111111111" to "prod"),
            mapped = listOf("111111111111" to "Owner@Example.test", "111111111111" to " owner@example.test "),
            members = listOf("111111111111" to "OWNER@example.test", "111111111111" to "second@example.test")
        )

        val found = directory.search("111", 10).single()

        assertThat(found.recipientCount).isEqualTo(2)
        assertThat(found.routable).isTrue()
    }

    @Test
    fun `invalid and missing addresses are not counted and zero reach is not routable`() {
        stub(
            named = listOf("111111111111" to "a", "222222222222" to "b"),
            mapped = listOf("111111111111" to "not-an-address", "111111111111" to null, "111111111111" to "a;b@example.test"),
            members = listOf("222222222222" to "ok@example.test")
        )

        val byId = directory.search("", 10).associateBy { it.awsAccountId }

        assertThat(byId.getValue("111111111111").recipientCount).isZero()
        assertThat(byId.getValue("111111111111").routable).isFalse()
        assertThat(byId.getValue("222222222222").recipientCount).isEqualTo(1)
        assertThat(byId.getValue("222222222222").routable).isTrue()
    }

    @Test
    fun `an empty result makes no contact query`() {
        stub()

        assertThat(directory.search("999", 10)).isEmpty()

        verify(exactly = 0) { mappings.findEmailsByAwsAccountIdIn(any()) }
        verify(exactly = 0) { workgroups.findMemberEmailsByAwsAccountIdIn(any()) }
    }

    @Test
    fun `no returned value exposes an email address`() {
        stub(named = listOf("111111111111" to "prod"), mapped = listOf("111111111111" to "secret.person@example.test"))

        val dto = directory.search("", 10).single()

        assertThat(dto.toString()).doesNotContain("@").doesNotContain("secret.person")
        assertThat(dto.javaClass.declaredFields.map { it.name }).noneMatch { it.contains("mail", ignoreCase = true) }
    }
}

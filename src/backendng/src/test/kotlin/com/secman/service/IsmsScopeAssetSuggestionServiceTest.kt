package com.secman.service

import com.secman.dto.IsmsScopeSystemCategoryDto
import com.secman.repository.AssetRepository
import io.micronaut.security.authentication.Authentication
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The asset suggestions for chapter 4.4: scoped through AssetFilterService and aggregate only. */
class IsmsScopeAssetSuggestionServiceTest {
    private val auth = mockk<Authentication>()
    private val filter = mockk<AssetFilterService> { every { getAccessibleAssetIds(auth) } returns setOf(1L, 2L, 3L) }
    private val assets = mockk<AssetRepository> {
        every { countByTypeForIds(any()) } returns listOf(arrayOf<Any>("SERVER", 2L), arrayOf<Any>("WORKSTATION", 1L))
        every { findDistinctCloudAccountsForIds(any()) } returns listOf("111111111111", "222222222222")
        every { findDistinctAdDomainsForIds(any()) } returns listOf("EXAMPLE.LOCAL", "example.local")
    }
    private val registers = mockk<IsmsScopeRegisterService> {
        every { listSystemCategories() } returns listOf(IsmsScopeSystemCategoryDto(1, "workstation", null, 1))
    }
    private val service = IsmsScopeAssetSuggestionService(filter, assets, registers)

    @Test
    fun `counts come from the caller's accessible ids and known categories are skipped`() {
        val result = service.suggest(auth)

        assertThat(result.assetCount).isEqualTo(3)
        assertThat(result.byType.map { it.type to it.count }).containsExactly("SERVER" to 2L, "WORKSTATION" to 1L)
        assertThat(result.cloudAccountCount).isEqualTo(2)
        assertThat(result.adDomainCount).isEqualTo(1)
        assertThat(result.categories.map { it.name }).containsExactly("SERVER")
        verify { filter.getAccessibleAssetIds(auth) }
    }

    @Test
    fun `the answer holds no account number or domain name`() {
        val text = service.suggest(auth).toString()
        assertThat(text).doesNotContain("111111111111", "EXAMPLE.LOCAL", "example.local")
    }
}

package com.secman.service

import com.secman.domain.Asset
import com.secman.domain.PqcObservation
import com.secman.dto.IntegrationPage
import com.secman.dto.PqcObservationFilter
import com.secman.repository.IntegrationPageQuery
import com.secman.repository.IntegrationRepository
import com.secman.testutil.TestDataFactory
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant

/** Scoping, validation and wildcard escaping of the PQC reads, with the repository mocked. */
class PqcReadServiceTest {
    private val repository = mockk<IntegrationRepository>()
    private val access = mockk<IntegrationAccessService>()
    private val service = PqcReadService(repository, access)
    private val admin = Authentication.build("admin", listOf("ADMIN"))
    private val vuln = Authentication.build("vuln", listOf("VULN"))

    private fun stubPage(params: CapturingSlot<Map<String, Any?>>) {
        every { repository.page(PqcObservation::class.java, IntegrationPageQuery.PQC_OBSERVATIONS, capture(params), any(), any()) } returns
            IntegrationPage(listOf(PqcObservation(id = 1, assetId = 5, host = "a.example.test", status = "NO_TLS13",
                firstSeenAt = Instant.EPOCH, observedAt = Instant.EPOCH)), 1, 1, 0, 50)
        every { repository.findMany(Asset::class.java, listOf(5L)) } returns listOf(TestDataFactory.createAsset("a.example.test").also { it.id = 5 })
    }

    @Test
    fun `rejects out-of-range pagination unknown status and oversized search`() {
        listOf(Triple(-1, 50, PqcObservationFilter()), Triple(0, 0, PqcObservationFilter()), Triple(0, 101, PqcObservationFilter()),
            Triple(0, 50, PqcObservationFilter(status = "BOGUS")), Triple(0, 50, PqcObservationFilter(search = "a".repeat(201)))
        ).forEach { (page, size, filter) ->
            assertThatThrownBy { service.observations(page, size, filter, admin) }.isInstanceOf(HttpStatusException::class.java)
        }
    }

    @Test
    fun `admin is unscoped without materializing asset IDs and wildcards are escaped`() {
        val params = slot<Map<String, Any?>>()
        stubPage(params)
        val page = service.observations(0, 50, PqcObservationFilter("NO_TLS13", "50%_Off!"), admin)
        assertThat(page.content.single().assetName).isEqualTo("a.example.test")
        assertThat(params.captured["unscoped"]).isEqualTo(true)
        assertThat(params.captured["search"]).isEqualTo("%50!%!_off!!%")
        assertThat(params.captured["status"]).isEqualTo("NO_TLS13")
        verify(exactly = 0) { access.assetIds(any()) }
    }

    @Test
    fun `scoped caller is restricted to authorized IDs and an empty scope never queries`() {
        val params = slot<Map<String, Any?>>()
        stubPage(params)
        every { access.assetIds(vuln) } returns setOf(5L)
        service.observations(0, 50, PqcObservationFilter(), vuln)
        assertThat(params.captured["unscoped"]).isEqualTo(false)
        assertThat(params.captured["assets"]).isEqualTo(setOf(5L))
        assertThat(params.captured["search"]).isNull()

        every { access.assetIds(vuln) } returns emptySet()
        clearMocks(repository, answers = false, recordedCalls = true)
        assertThat(service.observations(0, 50, PqcObservationFilter(), vuln).content).isEmpty()
        verify(exactly = 0) { repository.page(PqcObservation::class.java, any<IntegrationPageQuery>(), any(), any(), any()) }
    }

    @Test
    fun `summary lists every status with zero defaults`() {
        every { access.assetIds(vuln) } returns setOf(5L)
        every { repository.pqcStatusCounts(false, setOf(5L)) } returns mapOf("NO_TLS13" to 2L, "PQ_PREFERRED" to 1L)
        every { repository.pqcVulnerableCertificates(false, setOf(5L)) } returns 2L
        every { repository.pqcLastObserved(false, setOf(5L)) } returns Instant.EPOCH
        val summary = service.summary(vuln)
        assertThat(summary.total).isEqualTo(3)
        assertThat(summary.byStatus).containsEntry("CLASSICAL_ONLY", 0L).containsEntry("NO_TLS13", 2L).hasSize(5)
        assertThat(summary.quantumVulnerableCertificates).isEqualTo(2)
    }
}

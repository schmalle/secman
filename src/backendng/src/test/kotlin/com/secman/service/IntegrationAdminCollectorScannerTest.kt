package com.secman.service

import com.secman.domain.IntegrationScanner
import com.secman.dto.IntegrationScannerRequest
import com.secman.repository.IntegrationCountQuery
import com.secman.repository.IntegrationRepository
import com.secman.repository.UserRepository
import com.secman.domain.User
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Optional

/** Registering a DEPENDABOT_COLLECTOR scanner: kind, bound instance, no instance for other kinds, no change afterwards. */
class IntegrationAdminCollectorScannerTest {

    private val repository = mockk<IntegrationRepository>(relaxed = true)
    private val users = mockk<UserRepository>()
    private val admin = IntegrationAdminService(repository, IntegrationAccessService(mockk(), users), users)
    private val auth = Authentication.build("root", listOf("ADMIN"))

    @BeforeEach
    fun setUp() {
        every { users.existsById(7L) } returns true
        every { users.findByUsername("root") } returns Optional.of(mockk<User>().also { every { it.id } returns 1 })
        every { repository.count(IntegrationCountQuery.SCANNERS, null) } returns 0
    }

    private fun request(source: String = "DEPENDABOT_COLLECTOR", instance: String? = "GHE.Corp.Example.com") =
        IntegrationScannerRequest("Collector", source, 7, 24, true, instance)

    private fun status(block: () -> Unit) = (assertThatThrownBy { block() }.isInstanceOf(HttpStatusException::class.java).actual() as HttpStatusException).status

    @Test
    fun `a collector is stored with the normalised instance and returned in the DTO`() {
        val saved = slot<IntegrationScanner>()
        every { repository.persist(capture(saved)) } answers { saved.captured.id = 12 }

        val dto = admin.saveScanner(null, request(), auth)

        assertThat(saved.captured.source).isEqualTo("DEPENDABOT_COLLECTOR")
        assertThat(saved.captured.githubInstance).isEqualTo("ghe.corp.example.com")
        assertThat(dto.githubInstance).isEqualTo("ghe.corp.example.com")
    }

    @Test
    fun `a collector needs a valid instance and other kinds must not carry one`() {
        assertThat(status { admin.saveScanner(null, request(instance = null), auth) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { admin.saveScanner(null, request(instance = "https://github.com"), auth) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status { admin.saveScanner(null, request(source = "WEB_SECURITY", instance = "github.com"), auth) }).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `an unknown kind is still refused and the instance of a saved collector cannot change`() {
        assertThat(status { admin.saveScanner(null, request(source = "OTHER"), auth) }).isEqualTo(HttpStatus.BAD_REQUEST)
        every { repository.lock(IntegrationScanner::class.java, 12L) } returns
            IntegrationScanner(id = 12, source = "DEPENDABOT_COLLECTOR", serviceUserId = 7, githubInstance = "github.com")

        assertThat(status { admin.saveScanner(12, request(instance = "ghe.corp.example.com"), auth) }).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(admin.saveScanner(12, request(instance = "github.com"), auth).githubInstance).isEqualTo("github.com")
    }

    @Test
    fun `a collector has no subjects to bind`() {
        every { repository.lock(IntegrationScanner::class.java, 12L) } returns IntegrationScanner(id = 12, source = "DEPENDABOT_COLLECTOR", serviceUserId = 7, githubInstance = "github.com")

        assertThat(status { admin.bind(12, com.secman.dto.IntegrationSubjectRequest(assetId = 1), auth) }).isEqualTo(HttpStatus.BAD_REQUEST)
    }
}

package com.secman.controller

import com.secman.domain.GithubImportTrigger
import com.secman.dto.GithubImportRunDto
import com.secman.service.GithubImportCoordinator
import com.secman.service.GithubImportCoordinator.Start
import com.secman.service.GithubImportCoordinator.SyncOutcome
import com.secman.service.GithubRepoImportService
import io.micronaut.data.model.Page
import io.micronaut.http.HttpStatus
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Status codes, bodies and role annotations of the GitHub import endpoints. */
class GithubImportControllerTest {

    private val coordinator = mockk<GithubImportCoordinator>()
    private val controller = GithubImportController(coordinator)
    private val auth = mockk<Authentication> { every { name } returns "alice@example.com" }

    private val runDto = GithubImportRunDto(
        7, "UI", "alice@example.com", Instant.now(), null, "RUNNING", 0, 0, 0, 0, 0, false, emptyList()
    )

    @Test
    fun `job start answers 202 with the run id`() {
        every { coordinator.startAsync(GithubImportTrigger.UI, "alice@example.com") } returns Start.Started(7)

        val response = controller.startImportJob(auth, null)

        assertThat(response.status).isEqualTo(HttpStatus.ACCEPTED)
        assertThat((response.body() as GithubImportController.StartedResponse).runId).isEqualTo(7)
    }

    @Test
    fun `source cli is recorded as a CLI run`() {
        every { coordinator.startAsync(GithubImportTrigger.CLI, any()) } returns Start.Started(8)
        controller.startImportJob(auth, "cli")
        verify { coordinator.startAsync(GithubImportTrigger.CLI, "alice@example.com") }
    }

    @Test
    fun `job start answers 409 with the running run id while the lease is held`() {
        every { coordinator.startAsync(any(), any()) } returns Start.Busy(5)

        val response = controller.startImportJob(auth, null)

        assertThat(response.status).isEqualTo(HttpStatus.CONFLICT)
        assertThat((response.body() as GithubImportController.BusyResponse).runningRunId).isEqualTo(5)
    }

    @Test
    fun `job start answers 400 without an enabled connection`() {
        every { coordinator.startAsync(any(), any()) } throws IllegalStateException("No enabled GitHub App connection")
        assertThat(controller.startImportJob(auth, null).status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `the synchronous import keeps its body and answers 409 when busy`() {
        val result = GithubRepoImportService.ImportResult(2, 1, 1, 0, 0, emptyList(), emptyList(), Instant.now())
        every { coordinator.runSync(GithubImportTrigger.CLI, any()) } returns SyncOutcome.Completed(runDto, result)
        val okResponse = controller.importRepositories(auth)
        assertThat(okResponse.status).isEqualTo(HttpStatus.OK)
        assertThat(okResponse.body()).isSameAs(result)

        every { coordinator.runSync(any(), any()) } returns SyncOutcome.Busy(3)
        assertThat(controller.importRepositories(auth).status).isEqualTo(HttpStatus.CONFLICT)
    }

    @Test
    fun `an unexpected failure is a generic 500`() {
        every { coordinator.runSync(any(), any()) } throws RuntimeException("jdbc:mariadb://secret-host failed")
        val response = controller.importRepositories(auth)
        assertThat(response.status).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
        assertThat(response.body().toString()).doesNotContain("secret-host")
    }

    @Test
    fun `an unknown run is 404`() {
        every { coordinator.getRun(99) } returns null
        assertThat(controller.getRun(99).status).isEqualTo(HttpStatus.NOT_FOUND)
        every { coordinator.getRun(7) } returns runDto
        assertThat(controller.getRun(7).status).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `run list is paged`() {
        every { coordinator.listRuns(0, 20) } returns Page.of(listOf(runDto), io.micronaut.data.model.Pageable.from(0, 20), 1L)
        val body = controller.listRuns(0, 20).body() as Map<*, *>
        assertThat(body["totalElements"]).isEqualTo(1L)
        assertThat(body["content"] as List<*>).hasSize(1)
    }

    @Test
    fun `roles - starts need ADMIN or VULN, reads add SECCHAMPION`() {
        fun roles(name: String, vararg types: Class<*>) =
            GithubImportController::class.java.getMethod(name, *types).getAnnotation(Secured::class.java).value.toSet()
        assertThat(roles("importRepositories", Authentication::class.java)).containsExactlyInAnyOrder("ADMIN", "VULN")
        assertThat(roles("startImportJob", Authentication::class.java, String::class.java)).containsExactlyInAnyOrder("ADMIN", "VULN")
        assertThat(roles("listRuns", Int::class.java, Int::class.java)).containsExactlyInAnyOrder("ADMIN", "VULN", "SECCHAMPION")
        assertThat(roles("getRun", Long::class.java)).containsExactlyInAnyOrder("ADMIN", "VULN", "SECCHAMPION")
    }
}

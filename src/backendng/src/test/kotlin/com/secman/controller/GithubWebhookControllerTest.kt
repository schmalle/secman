package com.secman.controller

import com.secman.service.GithubWebhookReceipt
import com.secman.service.GithubWebhookService
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The public receiver's annotations and status mapping, and the ADMIN-only admin view (R30). */
class GithubWebhookControllerTest {

    private val service = mockk<GithubWebhookService>()
    private val controller = GithubWebhookController(service)

    private fun receive(receipt: GithubWebhookReceipt, body: ByteArray? = "{}".toByteArray()) =
        run {
            every { service.receive(1, any(), any(), any(), any()) } returns receipt
            controller.receive(1, "sha256=x", "id", "ping", body)
        }

    @Test
    fun `the receiver is explicitly anonymous on the class and on the method, at the documented path`() {
        val type = GithubWebhookController::class.java
        assertThat(type.getAnnotation(Controller::class.java).value).isEqualTo("/api/public/github/webhooks")
        assertThat(type.getAnnotation(Secured::class.java).value).containsExactly(SecurityRule.IS_ANONYMOUS)
        val method = type.declaredMethods.single { it.name == "receive" }
        assertThat(method.getAnnotation(Secured::class.java).value).containsExactly(SecurityRule.IS_ANONYMOUS)
        assertThat(method.getAnnotation(Post::class.java).value).isEqualTo("/{connectionId}")
        assertThat(type.declaredMethods.count { it.isAnnotationPresent(Post::class.java) || it.isAnnotationPresent(Get::class.java) }).isEqualTo(1)
    }

    @Test
    fun `the body is bound as raw bytes, never as a JSON model`() {
        val method = GithubWebhookController::class.java.declaredMethods.single { it.name == "receive" }
        assertThat(method.parameterTypes).contains(ByteArray::class.java)
    }

    @Test
    fun `each receipt maps to its status`() {
        assertThat(receive(GithubWebhookReceipt.Queued(5)).status).isEqualTo(HttpStatus.ACCEPTED)
        assertThat(receive(GithubWebhookReceipt.Ignored).status).isEqualTo(HttpStatus.OK)
        assertThat(receive(GithubWebhookReceipt.Duplicate).body()).isEqualTo(mapOf("status" to "duplicate"))
        assertThat(receive(GithubWebhookReceipt.Disabled).status).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(receive(GithubWebhookReceipt.TooLarge).status).isEqualTo(HttpStatus.REQUEST_ENTITY_TOO_LARGE)
        assertThat(receive(GithubWebhookReceipt.Unauthorized).status).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(receive(GithubWebhookReceipt.Busy).status).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        assertThat(receive(GithubWebhookReceipt.Busy).headers.get("Retry-After")).isEqualTo("60")
        assertThat(receive(GithubWebhookReceipt.Rejected("invalid payload")).status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `the 401 body is generic and the same whatever failed`() {
        assertThat(receive(GithubWebhookReceipt.Unauthorized).body()).isEqualTo(mapOf("error" to "Unauthorized"))
    }

    @Test
    fun `a request without a body reaches the service as an empty body`() {
        every { service.receive(1, null, null, null, match { it.isEmpty() }) } returns GithubWebhookReceipt.Unauthorized
        assertThat(controller.receive(1, null, null, null, null).status).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `the admin view is ADMIN only on every route and the class requires authentication`() {
        val type = GithubWebhookAdminController::class.java
        assertThat(type.getAnnotation(Controller::class.java).value).isEqualTo("/api/github/webhooks")
        assertThat(type.getAnnotation(Secured::class.java).value).containsExactly("isAuthenticated()")
        val routes = type.declaredMethods.filter { it.isAnnotationPresent(Get::class.java) }
        assertThat(routes.map { it.name }).containsExactlyInAnyOrder("deliveries", "status")
        routes.forEach { assertThat(it.getAnnotation(Secured::class.java).value.toSet()).describedAs(it.name).containsExactly("ADMIN") }
        assertThat(routes.single { it.name == "deliveries" }.getAnnotation(Get::class.java).value).isEqualTo("/deliveries")
    }
}

package com.secman.controller

import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.security.annotation.Secured
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The roles of the notification endpoints, read from their annotations (the controller is the boundary). */
class GithubNotificationControllerRbacTest {

    private fun roles(name: String): Set<String> =
        GithubNotificationController::class.java.declaredMethods.single { it.name == name }.getAnnotation(Secured::class.java).value.toSet()

    @Test
    fun `preview and the log are ADMIN, VULN or SECCHAMPION and the send is ADMIN or SECCHAMPION`() {
        assertThat(roles("preview")).containsExactlyInAnyOrder("ADMIN", "VULN", "SECCHAMPION")
        assertThat(roles("listLog")).containsExactlyInAnyOrder("ADMIN", "VULN", "SECCHAMPION")
        assertThat(roles("send")).containsExactlyInAnyOrder("ADMIN", "SECCHAMPION")
    }

    @Test
    fun `every endpoint is secured and the class requires authentication`() {
        val type = GithubNotificationController::class.java
        assertThat(type.getAnnotation(Controller::class.java).value).isEqualTo("/api/github")
        assertThat(type.getAnnotation(Secured::class.java).value).containsExactly("isAuthenticated()")
        type.declaredMethods.filter { it.isAnnotationPresent(Get::class.java) || it.isAnnotationPresent(Post::class.java) }
            .forEach { assertThat(it.getAnnotation(Secured::class.java)).describedAs(it.name).isNotNull() }
    }

    @Test
    fun `the paths are the documented ones`() {
        val methods = GithubNotificationController::class.java.declaredMethods
        assertThat(methods.single { it.name == "preview" }.getAnnotation(Post::class.java).value).isEqualTo("/notifications/preview")
        assertThat(methods.single { it.name == "send" }.getAnnotation(Post::class.java).value).isEqualTo("/notifications/send")
        assertThat(methods.single { it.name == "listLog" }.getAnnotation(Get::class.java).value).isEqualTo("/notifications")
    }
}

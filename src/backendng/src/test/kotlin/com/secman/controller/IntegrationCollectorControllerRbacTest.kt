package com.secman.controller

import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.security.annotation.Secured
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The two collector routes and their roles, read from the annotations (the controller is the boundary). */
class IntegrationCollectorControllerRbacTest {

    private fun method(name: String) = IntegrationController::class.java.declaredMethods.single { it.name == name }

    @Test
    fun `the collector listing is ADMIN only`() {
        assertThat(method("collectors").getAnnotation(Get::class.java).value).isEqualTo("/dependabot-collectors")
        assertThat(method("collectors").getAnnotation(Secured::class.java).value.toSet()).containsExactly("ADMIN")
    }

    @Test
    fun `the snapshot route needs authentication through the class and adds no role, the assigned service user is checked in the service`() {
        assertThat(method("submitSnapshot").getAnnotation(Post::class.java).value).isEqualTo("/dependabot-snapshots")
        assertThat(method("submitSnapshot").getAnnotation(Secured::class.java)).isNull()
        assertThat(IntegrationController::class.java.getAnnotation(Secured::class.java).value).containsExactly("isAuthenticated()")
    }
}

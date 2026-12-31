package com.secman.config

import com.secman.domain.User
import com.secman.repository.UserRepository
import io.micronaut.runtime.event.ApplicationStartupEvent
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class DefaultAdminBootstrapperSuppliedPasswordTest {

    private val userRepository = mockk<UserRepository>(relaxed = true)
    private val startup = mockk<ApplicationStartupEvent>()

    private fun bootstrapper(password: String, print: Boolean = false) = DefaultAdminBootstrapper(
        userRepository, suppliedPassword = password, printPassword = print
    )

    @Test
    fun `uses the supplied password and never prints it`() {
        val saved = slot<User>()
        every { userRepository.count() } returns 0L
        every { userRepository.save(capture(saved)) } answers { saved.captured }
        val output = ByteArrayOutputStream()
        val original = System.out
        System.setOut(PrintStream(output))
        try {
            bootstrapper("supplied-test-password").onApplicationEvent(startup)
        } finally {
            System.setOut(original)
        }

        assertThat(BCryptPasswordEncoder().matches("supplied-test-password", saved.captured.passwordHash)).isTrue()
        assertThat(output.toString()).doesNotContain("supplied-test-password")
    }

    @Test
    fun `refuses to start an empty install without a password when printing is off`() {
        every { userRepository.count() } returns 0L

        assertThatThrownBy { bootstrapper("").onApplicationEvent(startup) }
            .hasMessageContaining("SECMAN_BOOTSTRAP_ADMIN_PASSWORD")
        verify(exactly = 0) { userRepository.save(any()) }
    }

    @Test
    fun `refuses a short supplied password`() {
        every { userRepository.count() } returns 0L

        assertThatThrownBy { bootstrapper("short").onApplicationEvent(startup) }
            .hasMessageContaining("characters")
    }

    @Test
    fun `needs no password once users exist`() {
        every { userRepository.count() } returns 3L

        bootstrapper("").onApplicationEvent(startup)

        verify(exactly = 0) { userRepository.save(any()) }
    }
}

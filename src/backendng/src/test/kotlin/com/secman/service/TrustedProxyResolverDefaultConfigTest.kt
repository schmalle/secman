package com.secman.service

import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.InetAddress

/** Proves the shipped default for the trusted-proxy setting survives Micronaut's placeholder parsing. */
@MicronautTest(environments = ["test"], transactional = false)
class TrustedProxyResolverDefaultConfigTest {

    @Inject
    lateinit var resolver: TrustedProxyResolver

    @Test
    fun `default trusts both IPv4 and IPv6 loopback`() {
        assertThat(resolver.isTrusted(InetAddress.getByName("127.0.0.1"))).isTrue()
        assertThat(resolver.isTrusted(InetAddress.getByName("::1"))).isTrue()
        assertThat(resolver.isTrusted(InetAddress.getByName("203.0.113.5"))).isFalse()
    }
}

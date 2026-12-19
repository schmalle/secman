package com.secman.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.URI

/** Behaviour that existing callers (EOL catalogue, AI Buddy) rely on stays unchanged by the private-host opt-in. */
class OutboundUrlPolicyTest {

    private fun resolveTo(ip: String): (String) -> Array<InetAddress> = { _ -> arrayOf(InetAddress.getByName(ip)) }

    @Test
    fun `public https host in the allowlist is accepted`() {
        val uri = URI("https://vendor.example/path")
        assertThat(OutboundUrlPolicy.validate(uri, setOf("vendor.example"), resolve = resolveTo("93.184.216.34"))).isEqualTo(uri)
    }

    @Test
    fun `without the opt-in private loopback and link-local answers are refused`() {
        listOf("10.0.0.5", "172.16.0.1", "192.168.1.1", "127.0.0.1", "169.254.169.254", "100.64.0.1", "fd00::1").forEach { ip ->
            assertThatThrownBy {
                OutboundUrlPolicy.validate(URI("https://vendor.example"), setOf("vendor.example"), resolve = resolveTo(ip))
            }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("non-public")
        }
    }

    @Test
    fun `scheme host port credentials and fragment rules are unchanged`() {
        val hosts = setOf("vendor.example")
        val resolve = resolveTo("93.184.216.34")
        listOf(
            "http://vendor.example", "https://other.example", "https://vendor.example:8443",
            "https://u:p@vendor.example", "https://vendor.example/#f"
        ).forEach { url ->
            assertThatThrownBy { OutboundUrlPolicy.validate(URI(url), hosts, resolve = resolve) }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `private opt-in applies only to the named host`() {
        val allowed = setOf("a.example", "b.example")
        val resolve = resolveTo("10.9.8.7")
        assertThat(OutboundUrlPolicy.validate(URI("https://a.example"), allowed, setOf("A.example"), resolve).host)
            .isEqualTo("a.example")
        assertThatThrownBy { OutboundUrlPolicy.validate(URI("https://b.example"), allowed, setOf("a.example"), resolve) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `private opt-in still refuses metadata multicast and unspecified addresses`() {
        listOf("169.254.169.254", "224.0.0.1", "0.0.0.0").forEach { ip ->
            assertThat(OutboundUrlPolicy.isReachableOnPrivateNetwork(InetAddress.getByName(ip))).isFalse()
        }
        listOf("10.0.0.1", "192.168.0.1", "127.0.0.1", "93.184.216.34").forEach { ip ->
            assertThat(OutboundUrlPolicy.isReachableOnPrivateNetwork(InetAddress.getByName(ip))).isTrue()
        }
    }
}

package com.secman.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Instance identity derivation from API base URLs (github.com, GHE.com tenants, GHES). */
class GithubInstancesTest {
    @Test
    fun `public GitHub, GHE dot com tenants and GHES hosts map to their web host`() {
        assertThat(GithubInstances.hostFor("https://api.github.com")).isEqualTo("github.com")
        assertThat(GithubInstances.hostFor("https://api.github.com/")).isEqualTo("github.com")
        assertThat(GithubInstances.hostFor("https://API.Corp.ghe.com")).isEqualTo("corp.ghe.com")
        assertThat(GithubInstances.hostFor("https://ghe.corp.example/api/v3")).isEqualTo("ghe.corp.example")
    }

    @Test
    fun `a default port is dropped and a custom port is kept`() {
        assertThat(GithubInstances.hostFor("https://ghe.corp.example:443/api/v3")).isEqualTo("ghe.corp.example")
        assertThat(GithubInstances.hostFor("https://ghe.corp.example:8443/api/v3")).isEqualTo("ghe.corp.example:8443")
    }

    @Test
    fun `a URL without a host is rejected`() {
        assertThatThrownBy { GithubInstances.hostFor("not a url") }.isInstanceOf(Exception::class.java)
    }
}

package com.secman.service

import com.secman.domain.GithubIdentityLink
import com.secman.domain.GithubIdentitySource
import com.secman.domain.User
import com.secman.repository.GithubIdentityLinkRepository
import com.secman.repository.UserRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Optional

/** Identity link rules: verified sources only, trusted domains, OAuth capture that never breaks a login. */
class GithubIdentityLinkServiceTest {

    private val links = mockk<GithubIdentityLinkRepository>()
    private val users = mockk<UserRepository>()

    private fun service(trusted: String = "", allowed: String = "api.github.com", privateHosts: String = "") =
        GithubIdentityLinkService(
            links, users, GithubOwnerDiscoverySettings(true, "owner-email", trusted, 180, 3, "", 7, 180, 131072, 500), allowed, privateHosts
        )

    private fun saveEcho() {
        every { links.save(any()) } answers { firstArg<GithubIdentityLink>().also { it.id = it.id ?: 1 } }
        every { links.update(any<GithubIdentityLink>()) } answers { firstArg() }
        every { links.findByGithubInstanceAndGithubLoginAndSource(any(), any(), any()) } returns null
        every { users.findByEmailIgnoreCase(any()) } returns Optional.empty()
    }

    @Test
    fun `a manual link is stored lower case and tied to the SecMan user with that address`() {
        saveEcho()
        every { users.findByEmailIgnoreCase("jane@corp.example") } returns Optional.of(User(id = 7, username = "jane", email = "jane@corp.example", passwordHash = "x"))
        val saved = slot<GithubIdentityLink>()
        every { links.save(capture(saved)) } answers { saved.captured.also { it.id = 1 } }

        val dto = service().createManual("GitHub.com", " JDoe ", "Jane@Corp.Example", "admin")

        assertThat(saved.captured).extracting("githubInstance", "githubLogin", "email", "userId", "source")
            .containsExactly("github.com", "jdoe", "jane@corp.example", 7L, GithubIdentitySource.MANUAL)
        assertThat(dto.source).isEqualTo("MANUAL")
    }

    @Test
    fun `invalid instance, login, address and untrusted domains are refused`() {
        saveEcho()
        val linkService = service(trusted = "corp.example")
        assertThatThrownBy { linkService.createManual("not a host", "jdoe", "j@corp.example", "a") }.hasMessageContaining("instance")
        assertThatThrownBy { linkService.createManual("github.com", "../x", "j@corp.example", "a") }.hasMessageContaining("login")
        assertThatThrownBy { linkService.createManual("github.com", "jdoe", "a@b.example,c@d.example", "a") }.hasMessageContaining("email")
        assertThatThrownBy { linkService.createManual("github.com", "jdoe", "j@other.example", "a") }.hasMessageContaining("trusted")
        verify(exactly = 0) { links.save(any()) }
    }

    @Test
    fun `an import reports bad rows with their number and stores the good ones`() {
        saveEcho()
        val result = service().importRows(
            listOf(GithubIdentityRow("github.com", "a", "a@corp.example"), GithubIdentityRow("github.com", "b", "bad"), GithubIdentityRow("github.com", "c", "c@corp.example")),
            "admin"
        )
        assertThat(result.created).isEqualTo(2)
        assertThat(result.skipped).isEqualTo(1)
        assertThat(result.errors.single()).startsWith("Row 2:")
    }

    @Test
    fun `more than one thousand rows are refused`() {
        val rows = (1..1001).map { GithubIdentityRow("github.com", "u$it", "u$it@corp.example") }
        assertThatThrownBy { service().importRows(rows, "admin") }.isInstanceOf(GithubIdentityLinkService.InvalidIdentityException::class.java)
    }

    @Test
    fun `only the user endpoint of a configured GitHub API host counts as a GitHub sign-in`() {
        val linkService = service(allowed = "api.github.com,api.corp.ghe.com", privateHosts = "ghe.internal.example")
        assertThat(linkService.instanceOf("https://api.github.com/user")).isEqualTo("github.com")
        assertThat(linkService.instanceOf("https://api.corp.ghe.com/user")).isEqualTo("corp.ghe.com")
        assertThat(linkService.instanceOf("https://ghe.internal.example/api/v3/user")).isEqualTo("ghe.internal.example")
        assertThat(linkService.instanceOf("https://login.example.com/userinfo")).isNull()
        assertThat(linkService.instanceOf("https://api.github.com/orgs")).isNull()
        assertThat(linkService.instanceOf("http://api.github.com/user")).isNull()
        assertThat(linkService.instanceOf(null)).isNull()
    }

    @Test
    fun `an OAuth sign-in stores the id, login and the SecMan address and updates by id on a rename`() {
        val existing = GithubIdentityLink(id = 3, githubInstance = "github.com", githubLogin = "oldname", githubUserId = 42, email = "old@corp.example", source = GithubIdentitySource.OAUTH)
        every { links.findByGithubInstanceAndGithubUserIdAndSource("github.com", 42, GithubIdentitySource.OAUTH) } returns existing
        every { links.update(any<GithubIdentityLink>()) } answers { firstArg() }

        service().recordOAuthLogin("https://api.github.com/user", "42", "NewName", 9, "Jane@Corp.Example")

        assertThat(existing).extracting("githubLogin", "email", "userId").containsExactly("newname", "jane@corp.example", 9L)
        verify { links.update(existing) }
    }

    @Test
    fun `an OAuth sign-in outside the trusted domains or from another provider stores nothing`() {
        service(trusted = "corp.example").recordOAuthLogin("https://api.github.com/user", "42", "x", 9, "x@other.example")
        service().recordOAuthLogin("https://login.example.com/userinfo", "42", "x", 9, "x@corp.example")
        service().recordOAuthLogin("https://api.github.com/user", "oidc-user", "x", 9, "x@corp.example")
        verify(exactly = 0) { links.save(any()) }
        verify(exactly = 0) { links.update(any<GithubIdentityLink>()) }
    }

    @Test
    fun `a failure while recording never reaches the login`() {
        every { links.findByGithubInstanceAndGithubUserIdAndSource(any(), any(), any()) } throws RuntimeException("database down")
        service().recordOAuthLogin("https://api.github.com/user", "42", "x", 9, "x@corp.example")
    }

    @Test
    fun `derived links are batched, filtered by trusted domain and only changed rows are written`() {
        val unchanged = GithubIdentityLink(id = 1, githubInstance = "github.com", githubLogin = "alice", email = "alice@corp.example", source = GithubIdentitySource.SIGNED_COMMIT)
        val changed = GithubIdentityLink(id = 2, githubInstance = "github.com", githubLogin = "bob", email = "old@corp.example", source = GithubIdentitySource.SIGNED_COMMIT)
        val otherSource = GithubIdentityLink(id = 3, githubInstance = "github.com", githubLogin = "carol", email = "carol@corp.example", source = GithubIdentitySource.MANUAL)
        every { links.findByGithubInstanceAndGithubLoginIn("github.com", any()) } returns listOf(unchanged, changed, otherSource)
        every { links.saveAll(any<Iterable<GithubIdentityLink>>()) } answers { firstArg() }
        every { links.updateAll(any<Iterable<GithubIdentityLink>>()) } answers { firstArg() }

        val count = service(trusted = "corp.example").upsertDerived(
            "github.com", GithubIdentitySource.SIGNED_COMMIT,
            listOf(Triple("alice", "alice@corp.example", null), Triple("bob", "bob@corp.example", 2L), Triple("carol", "carol@corp.example", 3L), Triple("dave", "dave@other.example", 4L))
        )

        assertThat(count).isEqualTo(2)
        assertThat(changed.email).isEqualTo("bob@corp.example")
        verify { links.updateAll(listOf(changed)) }
        verify { links.saveAll(match<Iterable<GithubIdentityLink>> { it.single().githubLogin == "carol" && it.single().source == GithubIdentitySource.SIGNED_COMMIT }) }
    }

    @Test
    fun `deleting an unknown link is not found`() {
        every { links.findById(5) } returns Optional.empty()
        assertThatThrownBy { service().delete(5, "admin") }.isInstanceOf(GithubIdentityLinkService.NotFoundException::class.java)
    }
}

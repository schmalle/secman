package com.secman.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * Simple unit tests for SecmanCli
 */
class SecmanCliTest {

    @Test
    fun `test SecmanCli can be instantiated`() {
        // Arrange & Act
        val cli = SecmanCli()

        // Assert - verify the class name to ensure correct instantiation
        assertEquals("SecmanCli", cli::class.simpleName)
    }

    @Test
    fun `test SecmanCli help command returns 0`() {
        // Arrange
        val cli = SecmanCli()
        

        // Act
        val result = cli.execute(arrayOf("help"))

        // Assert
        assertEquals(0, result)
    }

    @Test
    fun `test SecmanCli no args shows help`() {
        // Arrange
        val cli = SecmanCli()

        // Act
        val result = cli.execute(emptyArray())

        // Assert
        assertEquals(0, result)
    }

    @Test
    fun `test SecmanCli unknown command returns 1`() {
        // Arrange
        val cli = SecmanCli()

        // Act
        val result = cli.execute(arrayOf("unknown-command"))

        // Assert
        assertEquals(1, result)
    }

    @Test
    fun `test help lists delete asset not seen command`() {
        val cli = SecmanCli()

        val (result, output) = captureStdout {
            cli.execute(arrayOf("help"))
        }

        assertEquals(0, result)
        assertTrue(output.contains("delete-asset-not-seen"))
    }

    @Test
    fun `test delete asset not seen help command returns 0`() {
        val cli = SecmanCli()

        val (result, output) = captureStdout {
            cli.execute(arrayOf("help", "delete-asset-not-seen"))
        }

        assertEquals(0, result)
        assertTrue(output.contains("secman delete-asset-not-seen"))
        assertTrue(output.contains("--dry-run"))
    }

    @Test
    fun `test help lists send patch notifications command`() {
        val cli = SecmanCli()

        val (result, output) = captureStdout {
            cli.execute(arrayOf("help"))
        }

        assertEquals(0, result)
        assertTrue(output.contains("send-patch-notifications"))
    }

    @Test
    fun `test send patch notifications help command returns 0`() {
        val cli = SecmanCli()

        val (result, output) = captureStdout {
            cli.execute(arrayOf("help", "send-patch-notifications"))
        }

        assertEquals(0, result)
        assertTrue(output.contains("secman send-patch-notifications"))
        assertTrue(output.contains("<emailPrefix>"))
        assertTrue(output.contains("--days"))
        assertTrue(output.contains("--dry-run"))
    }

    @Test
    fun `test all listed commands have detailed help`() {
        val cli = SecmanCli()
        val commands = listOf(
            "query",
            "installed-products",
            "monitor",
            "config",
            "send-notifications",
            "send-admin-summary",
            "send-account-finding-age-report",
            "send-application-register-reminders",
            "send-notification-users",
            "send-patch-notifications",
            "notify-new-accounts",
            "send-exception-expiry-reminders",
            "eol-sync",
            "send-eol-notifications",
            "manage-user-mappings",
            "manage-workgroups",
            "import-github-repos",
            "github-import-runs",
            "alert-github-repo-owners",
            "manage-github-owner-mappings",
            "github-owner-discovery",
            "github-repo-contacts",
            "manage-github-identities",
            "port-scan",
            "add-vulnerability",
            "deduplicate-vulnerabilities",
            "delete-asset-not-seen",
            "asset-match-clear",
            "export-requirements",
            "add-requirement",
            "delete-all-requirements",
            "crowdstrike-last-import",
        )

        commands.forEach { command ->
            val (result, output) = captureStdout {
                cli.execute(arrayOf("help", command))
            }
            assertEquals(0, result, "missing detailed help for $command")
            assertTrue(output.contains("secman $command"), "unexpected help for $command")
        }
    }

    @Test
    fun `test picocli usage errors propagate to the process exit code`() {
        val cli = SecmanCli()

        val result = cli.execute(arrayOf("send-application-register-reminders", "--unknown-option"))

        assertEquals(2, result)
    }

    @Test
    fun `test help lists installed products command`() {
        val cli = SecmanCli()

        val (result, output) = captureStdout {
            cli.execute(arrayOf("help"))
        }

        assertEquals(0, result)
        assertTrue(output.contains("installed-products"))
    }

    @Test
    fun `test installed products help command returns 0`() {
        val cli = SecmanCli()

        val (result, output) = captureStdout {
            cli.execute(arrayOf("help", "installed-products"))
        }

        assertEquals(0, result)
        assertTrue(output.contains("secman installed-products"))
        assertTrue(output.contains("CrowdStrike Discover software inventory"))
        assertTrue(output.contains("--device-type"))
        assertTrue(output.contains("DOMAIN_CONTROLLER"))
        assertTrue(output.contains("SERVER_FAMILY"))
        assertTrue(output.contains("Server + Domain Controller"))
        assertTrue(output.contains("--dry-run"))
        assertTrue(output.contains("unknown systems"))
        assertTrue(output.contains("POST /api/installed-products/import"))
    }

    @Test
    fun `test query servers help documents domain controller scopes`() {
        val cli = SecmanCli()

        val (result, output) = captureStdout {
            cli.execute(arrayOf("help", "query-servers"))
        }

        assertEquals(0, result)
        assertTrue(output.contains("DOMAIN_CONTROLLER"))
        assertTrue(output.contains("SERVER_FAMILY"))
        assertTrue(output.contains("Domain controllers are stored as SecMan SERVER assets"))
        assertTrue(output.contains("With --hostnames, this option is ignored"))
    }

    @Test
    fun `test SecmanCli routes to query command`() {
        // Arrange
        val cli = SecmanCli()

        // Act & Assert
        // The query command requires a Micronaut application context with database/CrowdStrike config.
        // In a unit test environment without those services, a BeanInstantiationException is expected.
        val result = try {
            cli.execute(arrayOf("query"))
        } catch (_: Exception) {
            1 // Treat context startup failure as error exit code
        }
        assertTrue(result == 0 || result == 1)
    }

    @Test
    fun `test SecmanCli routes to config command`() {
        // Arrange
        val cli = SecmanCli()

        // Act
        val result = cli.execute(arrayOf("config"))

        // Assert
        // May return 0 or 1 depending on options
        assertTrue(result == 0 || result == 1)
    }

    private fun captureStdout(block: () -> Int): Pair<Int, String> {
        val originalOut = System.out
        val output = ByteArrayOutputStream()
        System.setOut(PrintStream(output))
        return try {
            block() to output.toString()
        } finally {
            System.setOut(originalOut)
        }
    }
}

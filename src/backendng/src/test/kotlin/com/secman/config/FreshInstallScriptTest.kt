package com.secman.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

class FreshInstallScriptTest {

    @Test
    fun `parses statements and foreign key lines`() {
        val script = FreshInstallScript.parse(
            """
            -- covers: V7
            -- fk: child parent_id parent id SET NULL
            CREATE INDEX IF NOT EXISTS a ON t (x);
            -- a comment; with a semicolon
            INSERT INTO t
            SELECT 1;
            """.trimIndent()
        )

        assertThat(script.coversVersion).isEqualTo(7)
        assertThat(script.foreignKeys).containsExactly(ForeignKey("child", "parent_id", "parent", "id", "SET NULL"))
        assertThat(script.statements).containsExactly("CREATE INDEX IF NOT EXISTS a ON t (x)", "INSERT INTO t\nSELECT 1")
    }

    @Test
    fun `supplement is updated for migrations that fresh databases would miss`() {
        val covered = FreshInstallScript.load().coversVersion
        val schemaOrData = Regex("\\b(INSERT|INDEX|UNIQUE|FOREIGN KEY|CHECK|TRIGGER|VIEW)\\b", RegexOption.IGNORE_CASE)

        val uncovered = File("src/main/resources/db/migration").listFiles()!!
            .filter { it.name.substringAfter("V").substringBefore("__").toInt() > covered }
            .filter { schemaOrData.containsMatchIn(it.readText().replace(Regex("--[^\n]*"), "")) }
            .map { it.name }

        assertThat(uncovered)
            .describedAs("Repeat these in db/fresh-install/supplement.sql and raise its 'covers' version")
            .isEmpty()
    }
}

package com.secman.config

import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import io.micronaut.core.order.Ordered
import io.micronaut.runtime.event.ApplicationStartupEvent
import jakarta.inject.Singleton
import org.flywaydb.core.Flyway
import org.slf4j.LoggerFactory
import java.sql.Connection
import javax.sql.DataSource

/**
 * Completes the schema of a database that was empty on first boot.
 *
 * There, Hibernate creates the tables and the Flyway migrations cannot run, so seed data, some
 * indexes and the delete rules would be missing. Before Hibernate starts, an empty database gets a
 * marker table and a Flyway baseline at the newest migration (later releases then migrate as usual).
 * After startup `db/fresh-install/supplement.sql` adds what is missing. The marker stays pending
 * until that succeeds, so an interrupted first boot is retried. Other databases are left alone.
 *
 * Off unless `secman.schema.fresh-install=true`, which the Docker images set.
 */
@Singleton
@Requires(property = "secman.schema.fresh-install", value = "true")
class FreshInstallSchema :
    BeanCreatedEventListener<DataSource>,
    ApplicationEventListener<ApplicationStartupEvent>,
    Ordered {

    private val log = LoggerFactory.getLogger(FreshInstallSchema::class.java)
    private var pending: DataSource? = null

    /** Must run before the Flyway migration listener on the same bean. */
    override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE

    override fun onCreated(event: BeanCreatedEvent<DataSource>): DataSource {
        val dataSource = event.bean
        dataSource.connection.use { connection ->
            connection.autoCommit = true
            if (connection.count(TABLES) == 0L) {
                connection.run("CREATE TABLE IF NOT EXISTS $MARKER (id INT PRIMARY KEY, applied_at DATETIME(6) NULL)")
                connection.run("INSERT IGNORE INTO $MARKER VALUES (1, NULL)")
            }
            val isPending = connection.count("$TABLES AND table_name = '$MARKER'") > 0 &&
                connection.count("SELECT COUNT(*) FROM $MARKER WHERE applied_at IS NULL") > 0
            if (isPending) {
                pending = dataSource
                if (connection.count("$TABLES AND table_name = 'flyway_schema_history'") == 0L) {
                    baseline(dataSource)
                }
            }
        }
        return dataSource
    }

    override fun onApplicationEvent(event: ApplicationStartupEvent) {
        val dataSource = pending ?: return
        val script = FreshInstallScript.load()
        dataSource.connection.use { connection ->
            connection.autoCommit = true
            script.statements.forEach { connection.run(it) }
            script.foreignKeys.forEach { connection.ensure(it) }
            connection.run("UPDATE $MARKER SET applied_at = NOW(6)")
        }
        pending = null
        log.info(
            "Fresh database completed: statements={} foreignKeys={}",
            script.statements.size, script.foreignKeys.size
        )
    }

    private fun baseline(dataSource: DataSource) {
        val configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
        val newest = configuration.load().info().all().mapNotNull { it.version }.max()
        configuration.baselineVersion(newest).load().baseline()
        log.info("Empty database: Flyway baselined at version {}", newest)
    }

    /** Adds the foreign key, or replaces one that has another delete rule. */
    private fun Connection.ensure(key: ForeignKey) {
        val existing = prepareStatement(
            "SELECT k.constraint_name, r.delete_rule FROM information_schema.key_column_usage k " +
                "JOIN information_schema.referential_constraints r " +
                "ON r.constraint_schema = k.constraint_schema AND r.constraint_name = k.constraint_name " +
                "AND r.table_name = k.table_name " +
                "WHERE k.table_schema = DATABASE() AND k.table_name = ? AND k.column_name = ?"
        ).use { statement ->
            statement.setString(1, key.table)
            statement.setString(2, key.column)
            statement.executeQuery().use { rows ->
                buildList { while (rows.next()) add(rows.getString(1) to rows.getString(2)) }
            }
        }
        if (existing.any { it.second == key.onDelete }) return
        // Names and rules come from the bundled script, never from input.
        existing.forEach { run("ALTER TABLE ${key.table} DROP FOREIGN KEY `${it.first}`") }
        run(
            "ALTER TABLE ${key.table} ADD CONSTRAINT FOREIGN KEY (${key.column}) " +
                "REFERENCES ${key.referencedTable} (${key.referencedColumn}) ON DELETE ${key.onDelete}"
        )
    }

    private fun Connection.run(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.count(sql: String): Long = createStatement().use { statement ->
        statement.executeQuery(sql).use { rows ->
            rows.next()
            rows.getLong(1)
        }
    }

    private companion object {
        const val MARKER = "secman_fresh_install"
        const val TABLES = "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"
    }
}

data class ForeignKey(
    val table: String,
    val column: String,
    val referencedTable: String,
    val referencedColumn: String,
    val onDelete: String
)

/** The parsed supplement: plain statements plus the `-- fk:` lines. */
data class FreshInstallScript(
    val coversVersion: Int,
    val statements: List<String>,
    val foreignKeys: List<ForeignKey>
) {
    companion object {
        fun load(): FreshInstallScript = parse(
            checkNotNull(FreshInstallScript::class.java.getResource("/db/fresh-install/supplement.sql"))
                .readText()
        )

        fun parse(sql: String): FreshInstallScript {
            val lines = sql.lines()
            val covers = lines.first { it.startsWith("-- covers: V") }.substringAfter("V").trim().toInt()
            val foreignKeys = lines.filter { it.startsWith("-- fk: ") }.map { line ->
                val parts = line.removePrefix("-- fk: ").trim().split(" ", limit = 5)
                ForeignKey(parts[0], parts[1], parts[2], parts[3], parts[4])
            }
            val statements = lines.filterNot { it.trimStart().startsWith("--") }
                .joinToString("\n")
                .split(Regex(";[ \t]*(\n|$)"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            return FreshInstallScript(covers, statements, foreignKeys)
        }
    }
}

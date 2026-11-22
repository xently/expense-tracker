package co.ke.xently.expense.tracker.server

import co.ke.xently.expense.tracker.server.repository.PostgresConnectionSettings
import co.ke.xently.expense.tracker.server.repository.PostgresRepositoryProvider
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DatabaseMigrationCommandTest {
    @Test
    fun migrationCommandAppliesValidatesAndGeneratesScripts(@TempDir tempDir: Path) {
        val env = mapOf(
            "DATABASE_URL" to postgres.jdbcUrl,
            "DATABASE_USER" to postgres.username,
            "DATABASE_PASSWORD" to postgres.password,
            "MIGRATIONS_DIRECTORY" to tempDir.toAbsolutePath().toString()
        )
        val messages = mutableListOf<String>()
        assertTrue(runDatabaseCommand(arrayOf("--database", "info"), env, messages::add))
        assertTrue(messages.any { it.contains("Pending", ignoreCase = true) })
        assertTrue(runDatabaseCommand(arrayOf("--database", "validate"), env, messages::add))
        assertTrue(runDatabaseCommand(arrayOf("--database", "migrate"), env, messages::add))
        assertTrue(runDatabaseCommand(arrayOf("--database", "validate"), env, messages::add))
        assertTrue(runDatabaseCommand(arrayOf("--database", "migrate"), env, messages::add))
        assertTrue(
            runDatabaseCommand(
                arrayOf("--database", "generate", "V2__check_diff"),
                env,
                messages::add
            )
        )
        assertTrue(tempDir.resolve("V2__check_diff.sql").exists())
        postgres.createConnection("").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT count(*) FROM flyway_schema_history WHERE success AND version = '1'")
                    .use { results ->
                        assertTrue(results.next())
                        assertEquals(1, results.getInt(1))
                    }
            }
        }
    }

    @Test
    fun migrationCommandRejectsUnsafeOrIncompleteInvocation() {
        assertFalse(runDatabaseCommand(arrayOf("-config=application.yaml"), emptyMap()) {})
        assertFailsWith<IllegalArgumentException> {
            runDatabaseCommand(arrayOf("--database", "clean"), emptyMap()) {}
        }
        assertFailsWith<IllegalArgumentException> {
            runDatabaseCommand(arrayOf("--database", "migrate", "extra", "more"), emptyMap()) {}
        }
        assertFailsWith<IllegalArgumentException> {
            runDatabaseCommand(arrayOf("--database", "migrate"), emptyMap()) {}
        }
    }

    @Test
    fun providerRejectsMissingAndModifiedSchema() {
        val schema = "startup_${System.nanoTime()}"
        postgres.createConnection("").use { connection ->
            connection.createStatement().use { it.execute("CREATE SCHEMA $schema") }
        }
        val targetUrl =
            "${postgres.jdbcUrl}${if ('?' in postgres.jdbcUrl) '&' else '?'}currentSchema=$schema"
        val environment = mapOf(
            "DATABASE_URL" to targetUrl,
            "DATABASE_USER" to postgres.username,
            "DATABASE_PASSWORD" to postgres.password
        )
        val settings = PostgresConnectionSettings(
            jdbcUrl = targetUrl,
            username = postgres.username,
            password = postgres.password
        )
        assertFailsWith<Exception> { PostgresRepositoryProvider.connect(settings).close() }
        runDatabaseCommand(arrayOf("--database", "migrate"), environment) {}
        PostgresRepositoryProvider.connect(settings).use {}
        postgres.createConnection("").use { connection ->
            connection.createStatement().use {
                it.executeUpdate("UPDATE $schema.flyway_schema_history SET checksum = checksum + 1 WHERE version = '1'")
            }
        }
        assertFailsWith<Exception> { PostgresRepositoryProvider.connect(settings).close() }
        assertTrue(runDatabaseCommand(arrayOf("--database", "validate"), environment) {})
    }

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer = PostgreSQLContainer("postgres:18-alpine").apply {
            withDatabaseName("migration_test")
            withUsername("expense_tracker")
            withPassword("expense_tracker")
        }
    }
}

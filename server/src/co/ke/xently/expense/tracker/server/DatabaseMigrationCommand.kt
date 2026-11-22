package co.ke.xently.expense.tracker.server

import co.ke.xently.expense.tracker.server.repository.LegacyExpensesTable
import co.ke.xently.expense.tracker.server.repository.LegacyNotificationsTable
import co.ke.xently.expense.tracker.server.repository.LegacyPartnersTable
import co.ke.xently.expense.tracker.server.repository.LegacyTranchesTable
import co.ke.xently.expense.tracker.server.repository.PostgresRepositoryProvider
import co.ke.xently.expense.tracker.server.repository.ProjectExpenseCategoriesTable
import co.ke.xently.expense.tracker.server.repository.ProjectExpenseSplitsTable
import co.ke.xently.expense.tracker.server.repository.ProjectExpensesTable
import co.ke.xently.expense.tracker.server.repository.ProjectInvitationsTable
import co.ke.xently.expense.tracker.server.repository.ProjectMembershipsTable
import co.ke.xently.expense.tracker.server.repository.ProjectTranchesTable
import co.ke.xently.expense.tracker.server.repository.ProjectUsersTable
import co.ke.xently.expense.tracker.server.repository.ProjectsTable
import co.ke.xently.expense.tracker.server.repository.withTransaction
import kotlinx.coroutines.runBlocking
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.jetbrains.exposed.v1.core.ExperimentalDatabaseMigrationApi
import org.jetbrains.exposed.v1.migration.r2dbc.MigrationUtils
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.postgresql.ds.PGSimpleDataSource
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.sql.DataSource
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.div
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

internal fun migrationFlyway(dataSource: DataSource): Flyway = Flyway.configure()
    .dataSource(dataSource)
    .locations("classpath:db/migration")
    .validateOnMigrate(true)
    .outOfOrder(false)
    .cleanDisabled(true)
    .load()

@Suppress("EnumEntryName")
internal enum class DatabaseMigrationCommand {
    info,
    validate,
    migrate,
    generate
}

@OptIn(ExperimentalDatabaseMigrationApi::class)
internal fun runDatabaseCommand(
    args: Array<String>,
    environment: Map<String, String> = System.getenv(),
    output: (String) -> Unit = LoggerFactory.getLogger("DBMigration")::info
): Boolean {
    if (args.firstOrNull() != "--database") return false
    val migrationCommand = databaseMigrationCommand(args)
    val rawUrl = environment["DATABASE_URL"].orEmpty()
    val username = environment["DATABASE_USER"].orEmpty()
    val password = environment["DATABASE_PASSWORD"].orEmpty()
    require(rawUrl.matches(regex = "^((r2dbc(:pool)?)|jdbc):postgresql://.+".toRegex())) {
        "DATABASE_URL [$rawUrl] must be a PostgreSQL JDBC or R2DBC URL"
    }
    require(username.isNotBlank()) { "DATABASE_USER must be set" }
    require(password.isNotBlank()) { "DATABASE_PASSWORD must be set" }
    val jdbcUrl = PostgresRepositoryProvider.toJdbcUrl(rawUrl)
    val dataSource = PGSimpleDataSource().apply {
        setURL(jdbcUrl)
        user = username
        this.password = password
    }
    val flyway = migrationFlyway(dataSource)
    when (migrationCommand) {
        DatabaseMigrationCommand.info -> flyway.info().all().forEach { migration ->
            output("${migration.version ?: "-"}: ${migration.description} [${migration.state}]")
        }

        DatabaseMigrationCommand.validate -> {
            try {
                flyway.validate()
                check(flyway.info().pending().isEmpty()) {
                    "PostgreSQL schema has pending migrations"
                }
                output("PostgreSQL migrations validated")
            } catch (e: FlywayException) {
                output(e.localizedMessage)
            }
        }

        DatabaseMigrationCommand.migrate -> {
            val result = flyway.migrate()
            output("Applied ${result.migrationsExecuted} migration(s)")
        }

        DatabaseMigrationCommand.generate -> {
            val r2dbcUrl = PostgresRepositoryProvider.toR2dbcUrl(rawUrl)
            val scriptDir = environment["MIGRATIONS_DIRECTORY"]?.let(::Path)
                ?: (Path("server") / "resources" / "db" / "migration")
            val scriptName = args.getOrNull(2)?.takeIf { it.isNotBlank() }
                ?: createNextFlywayMigration(dir = scriptDir)
            val r2dbcDb =
                R2dbcDatabase.connect(url = r2dbcUrl, user = username, password = password)
            runBlocking {
                r2dbcDb.withTransaction {
                    MigrationUtils.generateMigrationScript(
                        ProjectUsersTable,
                        ProjectsTable,
                        ProjectMembershipsTable,
                        ProjectExpenseCategoriesTable,
                        ProjectInvitationsTable,
                        ProjectExpensesTable,
                        ProjectExpenseSplitsTable,
                        ProjectTranchesTable,
                        LegacyPartnersTable,
                        LegacyExpensesTable,
                        LegacyTranchesTable,
                        LegacyNotificationsTable,
                        scriptDirectory = scriptDir.absolutePathString(),
                        scriptName = scriptName,
                    )
                }
            }
            output("Generated migration script ${(scriptDir / "$scriptName.sql").toUri()}")
        }
    }
    return true
}

private fun databaseMigrationCommand(args: Array<String>): DatabaseMigrationCommand {
    val message =
        "Usage: [./]kotlin run -m server -- --database <info|validate|migrate|generate [scriptName]>"
    require(args.size in 2..3) { message }
    try {
        return DatabaseMigrationCommand.valueOf(args[1])
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException(message, e)
    }
}

private fun createNextFlywayMigration(dir: Path): String {
    val latestVersion = dir.listDirectoryEntries()
        .filter { it.isRegularFile() && it.name.startsWith("V") && "__" in it.name }
        .maxByOrNull { file ->
            file.name.substringAfter("V").substringBefore("__").toLongOrNull() ?: 0L
        }
        ?.name
        ?.substringAfter("V")
        ?.substringBefore("__")
        ?.toLongOrNull()
        ?: 0L

    val nextVersion = latestVersion + 1
    val description = if (nextVersion == 1L) "initial" else {
        val timestamp = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)
            .format(Instant.now())
        "auto_$timestamp"
    }
    return "V${nextVersion}__${description}"
}

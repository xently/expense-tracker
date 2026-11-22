package co.ke.xently.expense.tracker.server.repository

import co.ke.xently.expense.tracker.model.AppNotification
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.Partner
import co.ke.xently.expense.tracker.model.TranchePayment
import co.ke.xently.expense.tracker.server.migrationFlyway
import io.r2dbc.spi.ConnectionFactoryOptions
import io.r2dbc.spi.Option
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabaseConfig
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.update
import org.jetbrains.exposed.v1.r2dbc.upsert
import org.postgresql.ds.PGSimpleDataSource
import java.time.Duration
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

private val repositoryJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

class PostgresExpenseRepository(private val database: R2dbcDatabase) : ExpenseRepository {
    override suspend fun getAll(): List<Expense> = database.withTransaction {
        LegacyExpensesTable.selectAll()
            .map { repositoryJson.decodeFromString<Expense>(it[LegacyExpensesTable.payload]) }
            .toList()
    }

    override suspend fun getById(id: Uuid): Expense? = database.withTransaction {
        LegacyExpensesTable.selectAll().where { LegacyExpensesTable.id eq id }
            .singleOrNull()
            ?.let { repositoryJson.decodeFromString<Expense>(it[LegacyExpensesTable.payload]) }
    }

    override suspend fun create(expense: Expense): Expense = database.withTransaction {
        val now = Clock.System.now()
        LegacyExpensesTable.upsert(LegacyExpensesTable.id) { row ->
            row[LegacyExpensesTable.id] = expense.id
            row[LegacyExpensesTable.payload] = repositoryJson.encodeToString(expense)
            row[LegacyExpensesTable.createdAt] = now
            row[LegacyExpensesTable.updatedAt] = now
        }
        expense
    }

    override suspend fun update(expense: Expense): Expense? = database.withTransaction {
        val updated = LegacyExpensesTable.update({ LegacyExpensesTable.id eq expense.id }) { row ->
            row[LegacyExpensesTable.payload] = repositoryJson.encodeToString(expense)
            row[LegacyExpensesTable.updatedAt] = Clock.System.now()
        }
        if (updated > 0) expense else null
    }

    override suspend fun delete(id: Uuid): Boolean = database.withTransaction {
        LegacyExpensesTable.deleteWhere { LegacyExpensesTable.id eq id } > 0
    }
}

class PostgresTrancheRepository(private val database: R2dbcDatabase) : TranchePaymentRepository {
    override suspend fun getAll(): List<TranchePayment> = database.withTransaction {
        LegacyTranchesTable.selectAll()
            .map { repositoryJson.decodeFromString<TranchePayment>(it[LegacyTranchesTable.payload]) }
            .toList()
    }

    override suspend fun getById(id: Uuid): TranchePayment? = database.withTransaction {
        LegacyTranchesTable.selectAll().where { LegacyTranchesTable.id eq id }
            .singleOrNull()
            ?.let { repositoryJson.decodeFromString<TranchePayment>(it[LegacyTranchesTable.payload]) }
    }

    override suspend fun create(payment: TranchePayment): TranchePayment =
        database.withTransaction {
            val now = Clock.System.now()
            LegacyTranchesTable.upsert(LegacyTranchesTable.id) { row ->
                row[LegacyTranchesTable.id] = payment.id
                row[LegacyTranchesTable.partnerId] = payment.partnerId
                row[LegacyTranchesTable.paymentDate] = payment.paymentDate
                row[LegacyTranchesTable.payload] = repositoryJson.encodeToString(payment)
                row[LegacyTranchesTable.createdAt] = now
                row[LegacyTranchesTable.updatedAt] = now
            }
            payment
        }

    override suspend fun getByPartnerId(partnerId: Uuid): List<TranchePayment> =
        database.withTransaction {
            LegacyTranchesTable.selectAll()
                .map { repositoryJson.decodeFromString<TranchePayment>(it[LegacyTranchesTable.payload]) }
                .toList()
                .filter { it.partnerId == partnerId }
        }

    override suspend fun delete(id: Uuid): Boolean = database.withTransaction {
        LegacyTranchesTable.deleteWhere { LegacyTranchesTable.id eq id } > 0
    }
}

class PostgresPartnerRepository(private val database: R2dbcDatabase) : PartnerRepository {
    override suspend fun getAll(): List<Partner> = database.withTransaction {
        LegacyPartnersTable.selectAll().map { row ->
            Partner(
                id = row[LegacyPartnersTable.id].value,
                name = row[LegacyPartnersTable.name],
                email = row[LegacyPartnersTable.email],
                phone = row[LegacyPartnersTable.phone],
                fcmToken = row[LegacyPartnersTable.fcmToken]
            )
        }.toList()
    }

    override suspend fun getById(id: Uuid): Partner? = database.withTransaction {
        LegacyPartnersTable.selectAll().where { LegacyPartnersTable.id eq id }.singleOrNull()
            ?.let { row ->
                Partner(
                    id = row[LegacyPartnersTable.id].value,
                    name = row[LegacyPartnersTable.name],
                    email = row[LegacyPartnersTable.email],
                    phone = row[LegacyPartnersTable.phone],
                    fcmToken = row[LegacyPartnersTable.fcmToken]
                )
            }
    }

    override suspend fun save(partner: Partner): Partner = database.withTransaction {
        val now = Clock.System.now()
        LegacyPartnersTable.upsert(LegacyPartnersTable.id) { row ->
            row[LegacyPartnersTable.id] = partner.id
            row[LegacyPartnersTable.name] = partner.name
            row[LegacyPartnersTable.email] = partner.email
            row[LegacyPartnersTable.phone] = partner.phone
            row[LegacyPartnersTable.fcmToken] = partner.fcmToken
            row[LegacyPartnersTable.createdAt] = now
            row[LegacyPartnersTable.updatedAt] = now
        }
        partner
    }
}

class PostgresNotificationRepository(private val database: R2dbcDatabase) : NotificationRepository {
    override suspend fun getAll(): List<AppNotification> = database.withTransaction {
        LegacyNotificationsTable.selectAll()
            .orderBy(LegacyNotificationsTable.timestamp to SortOrder.DESC)
            .map { repositoryJson.decodeFromString<AppNotification>(it[LegacyNotificationsTable.payload]) }
            .toList()
    }

    override suspend fun create(notification: AppNotification): AppNotification =
        database.withTransaction {
            val now = Clock.System.now()
            LegacyNotificationsTable.upsert(LegacyNotificationsTable.id) { row ->
                row[LegacyNotificationsTable.id] = notification.id
                row[LegacyNotificationsTable.partnerId] = notification.partnerId
                row[LegacyNotificationsTable.timestamp] =
                    Instant.fromEpochMilliseconds(notification.timestampEpochMs)
                row[LegacyNotificationsTable.payload] = repositoryJson.encodeToString(notification)
                row[LegacyNotificationsTable.createdAt] = now
                row[LegacyNotificationsTable.updatedAt] = now
            }
            notification
        }

    override suspend fun getByPartnerId(partnerId: Uuid): List<AppNotification> =
        database.withTransaction {
            LegacyNotificationsTable.selectAll()
                .where { LegacyNotificationsTable.partnerId eq partnerId }
                .orderBy(LegacyNotificationsTable.timestamp to SortOrder.DESC)
                .map { repositoryJson.decodeFromString<AppNotification>(it[LegacyNotificationsTable.payload]) }
                .toList()
        }
}

data class PostgresConnectionSettings(
    val jdbcUrl: String,
    val username: String,
    val password: String,
    val maximumPoolSize: Int = 10,
    val connectionTimeoutMs: Long = 30_000,
    val migrateOnStartup: Boolean = false
)

class PostgresRepositoryProvider(
    private val database: R2dbcDatabase,
    jdbcUrl: String,
    username: String,
    password: String,
    migrateOnStartup: Boolean = false
) : RepositoryProvider, AutoCloseable {
    override val projectRepository: ProjectRepository = PostgresProjectRepository(database)
    override val expenseRepository: ExpenseRepository = PostgresExpenseRepository(database)
    override val trancheRepository: TranchePaymentRepository = PostgresTrancheRepository(database)
    override val partnerRepository: PartnerRepository = PostgresPartnerRepository(database)
    override val notificationRepository: NotificationRepository =
        PostgresNotificationRepository(database)

    init {
        val migrationDataSource = PGSimpleDataSource().apply {
            setURL(jdbcUrl)
            user = username
            this.password = password
        }
        val flyway = migrationFlyway(migrationDataSource)
        if (migrateOnStartup) {
            flyway.migrate()
        }
        flyway.validate()
        val pending = flyway.info().pending()
        check(pending.isEmpty()) {
            "PostgreSQL schema is not up to date; run ./kotlin run -m server -- --database migrate"
        }
        runBlocking {
            database.withTransaction {
                exec("SELECT 1") {}
            }
        }
    }

    override fun close() {
        TransactionManager.closeAndUnregister(database)
    }

    companion object {
        internal fun toR2dbcUrl(url: String): String = when {
            url.startsWith("r2dbc:postgresql://") -> url
            url.startsWith("r2dbc:pool:postgresql://") -> url
            url.startsWith("jdbc:postgresql://") -> "r2dbc:${url.removePrefix("jdbc:")}"
            else -> throw IllegalArgumentException("PostgreSQL URL must start with r2dbc:postgresql:// or jdbc:postgresql://")
        }

        internal fun toPooledR2dbcUrl(url: String): String = when {
            url.startsWith("r2dbc:pool:postgresql://") -> url
            url.startsWith("r2dbc:postgresql://") -> "r2dbc:pool:${url.removePrefix("r2dbc:")}"
            url.startsWith("jdbc:postgresql://") -> "r2dbc:pool:${url.removePrefix("jdbc:")}"
            else -> throw IllegalArgumentException("PostgreSQL URL must start with r2dbc:postgresql:// or jdbc:postgresql://")
        }

        internal fun toJdbcUrl(url: String): String = when {
            url.startsWith("jdbc:postgresql://") -> url
            url.startsWith("r2dbc:pool:postgresql://") -> "jdbc:${url.removePrefix("r2dbc:pool:")}"
            url.startsWith("r2dbc:postgresql://") -> "jdbc:${url.removePrefix("r2dbc:")}"
            else -> throw IllegalArgumentException("PostgreSQL URL must start with r2dbc:postgresql:// or jdbc:postgresql://")
        }

        fun connect(settings: PostgresConnectionSettings): PostgresRepositoryProvider {
            val r2dbcPoolUrl = toPooledR2dbcUrl(settings.jdbcUrl)
            val jdbcUrl = toJdbcUrl(settings.jdbcUrl)
            require(settings.username.isNotBlank()) { "PostgreSQL username must not be blank" }
            require(settings.password.isNotBlank()) { "PostgreSQL password must not be blank" }
            require(settings.maximumPoolSize >= 1) { "PostgreSQL maximumPoolSize must be at least 1" }
            require(settings.connectionTimeoutMs >= 250) { "PostgreSQL connectionTimeoutMs must be at least 250ms" }

            val database = R2dbcDatabase.connect(
                url = r2dbcPoolUrl,
                user = settings.username,
                password = settings.password,
                databaseConfig = R2dbcDatabaseConfig.Builder().apply {
                    connectionFactoryOptions {
                        option(
                            ConnectionFactoryOptions.CONNECT_TIMEOUT,
                            Duration.ofMillis(settings.connectionTimeoutMs)
                        )
                        option(Option.valueOf("maxSize"), settings.maximumPoolSize)
                        option(Option.valueOf("initialSize"), minOf(2, settings.maximumPoolSize))
                        option(
                            Option.valueOf("maxAcquireTime"),
                            Duration.ofMillis(settings.connectionTimeoutMs)
                        )
                    }
                }
            )
            return try {
                PostgresRepositoryProvider(
                    database = database,
                    jdbcUrl = jdbcUrl,
                    username = settings.username,
                    password = settings.password,
                    migrateOnStartup = settings.migrateOnStartup
                )
            } catch (cause: Throwable) {
                TransactionManager.closeAndUnregister(database)
                throw cause
            }
        }
    }
}

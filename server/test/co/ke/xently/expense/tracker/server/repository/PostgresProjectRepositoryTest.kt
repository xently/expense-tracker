package co.ke.xently.expense.tracker.server.repository

import co.ke.xently.expense.tracker.model.AppNotification
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.ExpenseCategory
import co.ke.xently.expense.tracker.model.Partner
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.model.TranchePayment
import co.ke.xently.expense.tracker.server.module
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.oidc.OpenIdProviderMetadata
import io.ktor.server.auth.oidc.OpenIdTestKeys
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresProjectRepositoryTest {
    private lateinit var r2dbcUrl: String

    @BeforeAll
    fun migrateSchema() {
        val dataSource = PGSimpleDataSource().apply {
            setURL(postgres.jdbcUrl)
            user = postgres.username
            password = postgres.password
        }
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate()
        r2dbcUrl = PostgresRepositoryProvider.toR2dbcUrl(postgres.jdbcUrl)
    }

    private fun connectR2dbc(): R2dbcDatabase =
        R2dbcDatabase.connect(r2dbcUrl, user = postgres.username, password = postgres.password)

    private fun assertUuidV7(id: Uuid) {
        val version = id.toJavaUuid().version()
        assertEquals(7, version, "Expected UUIDv7 version nibble in $id")
    }

    @Test
    fun persistsProjectInvitationsAndProjectScopedFinanceAcrossRepositoryInstances() = runBlocking {
        val repository = PostgresProjectRepository(connectR2dbc())
        val owner = user("owner")
        val invitee = user("invitee")
        val stranger = user("stranger")
        assertEquals(RegistrationStatus.CREATED, repository.registerUser(owner).status)
        assertEquals(RegistrationStatus.CREATED, repository.registerUser(invitee).status)
        assertEquals(RegistrationStatus.CREATED, repository.registerUser(stranger).status)
        assertEquals(
            RegistrationStatus.USERNAME_TAKEN,
            repository.registerUser(user("duplicate", owner.username.uppercase())).status
        )

        val project = assertNotNull(
            repository.createProject(
                owner.id,
                "Test project",
                "PostgreSQL",
                listOf("Soil testing", "Transport")
            )
        )
        assertUuidV7(project.id)
        assertNull(
            repository.createProject(
                owner.id,
                "Invalid",
                "duplicate",
                listOf("Tools", " tools ")
            )
        )
        val otherProject = assertNotNull(
            repository.createProject(owner.id, "Other project", "Isolation", listOf("Seedlings"))
        )
        assertUuidV7(otherProject.id)
        val invitation = assertNotNull(
            repository.invitePartner(
                project.id,
                owner.id,
                invitee.username
            ).invitation
        )
        assertUuidV7(invitation.id)
        assertEquals(
            InviteStatus.DUPLICATE_PENDING,
            repository.invitePartner(project.id, owner.id, invitee.username).status
        )
        assertEquals(
            InvitationResponseStatus.UPDATED,
            repository.respondToInvitation(invitation.id, invitee.id, accept = true).status
        )
        assertEquals(listOf(project.id), repository.getProjectsForUser(invitee.id).map { it.id })

        val expense = assertNotNull(
            repository.createExpense(
                project.id,
                owner.id,
                Expense(
                    id = Uuid.generateV7(),
                    title = "Seedlings",
                    category = ExpenseCategory.SEEDLINGS,
                    categoryName = "soil testing",
                    totalAmount = 90_000.0,
                    transactionDate = LocalDate(2026, 1, 15),
                    payingPartnerId = owner.id
                )
            )
        )
        assertUuidV7(expense.id)
        assertEquals("Soil testing", expense.categoryName)
        assertEquals(2, expense.splits.size)
        assertEquals(90_000.0, expense.splits.sumOf { it.shareAmount })
        assertNull(
            repository.createExpense(
                otherProject.id,
                owner.id,
                expense.copy(id = Uuid.generateV7())
            )
        )
        val tranche = assertNotNull(
            repository.createTranche(
                project.id,
                invitee.id,
                TranchePayment(
                    id = Uuid.generateV7(),
                    partnerId = invitee.id,
                    amount = 20_000.0,
                    paymentDate = LocalDate(2026, 2, 1)
                )
            )
        )
        assertUuidV7(tranche.id)

        val freshRepository = PostgresProjectRepository(connectR2dbc())
        assertEquals(
            listOf("Soil testing", "Transport"),
            freshRepository.getProjectForMember(project.id, owner.id)?.expenseCategories
        )
        assertEquals(
            listOf("Seedlings"),
            freshRepository.getProjectForMember(otherProject.id, owner.id)?.expenseCategories
        )
        assertEquals(
            listOf(expense.id),
            freshRepository.getExpenses(project.id, invitee.id)?.map { it.id })
        assertEquals(
            "Soil testing",
            freshRepository.getExpenses(project.id, invitee.id)?.single()?.categoryName
        )
        assertEquals(1, freshRepository.getTranches(project.id, invitee.id)?.size)
        assertNull(freshRepository.getExpenses(project.id, stranger.id))

        postgres.createConnection("").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT updated_at >= created_at FROM project_invitations WHERE id = '${invitation.id}'"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertTrue(rs.getBoolean(1))
                }
            }
        }
    }

    @Test
    fun concurrentRegistrationEnforcesCaseInsensitiveUsernameUniqueness() = runBlocking {
        val repository = PostgresProjectRepository(connectR2dbc())
        val username = "parallel-${System.nanoTime()}"
        val results = (1..12).map { index ->
            async {
                repository.registerUser(
                    user(
                        "parallel-$index",
                        if (index % 2 == 0) username.uppercase() else username
                    )
                )
            }
        }.awaitAll()

        assertEquals(1, results.count { it.status == RegistrationStatus.CREATED })
        assertEquals(11, results.count { it.status == RegistrationStatus.USERNAME_TAKEN })
    }

    @Test
    fun concurrentInvitesAndAcceptancePreserveSingleMembership() = runBlocking {
        val repository = PostgresProjectRepository(connectR2dbc())
        val owner = user("invite-owner")
        val invitee = user("invitee")
        assertEquals(RegistrationStatus.CREATED, repository.registerUser(owner).status)
        assertEquals(RegistrationStatus.CREATED, repository.registerUser(invitee).status)
        val project = assertNotNull(repository.createProject(owner.id, "Invitations", "Concurrent"))

        val inviteResults = (1..8).map {
            async { repository.invitePartner(project.id, owner.id, invitee.username) }
        }.awaitAll()
        assertEquals(1, inviteResults.count { it.status == InviteStatus.CREATED })
        assertEquals(7, inviteResults.count { it.status == InviteStatus.DUPLICATE_PENDING })
        val invitation =
            assertNotNull(inviteResults.single { it.status == InviteStatus.CREATED }.invitation)

        val responseResults = (1..8).map {
            async { repository.respondToInvitation(invitation.id, invitee.id, accept = true) }
        }.awaitAll()
        assertEquals(1, responseResults.count { it.status == InvitationResponseStatus.UPDATED })
        assertEquals(
            7,
            responseResults.count { it.status == InvitationResponseStatus.ALREADY_RESPONDED })
        assertEquals(listOf(project.id), repository.getProjectsForUser(invitee.id).map { it.id })
    }

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun projectRoutesUsePostgresAndRejectNonMembers() {
        val authenticatedUserId = Uuid.generateV7()
        val outsiderUserId = Uuid.generateV7()
        val testIssuer = "https://oauth2.xently.co.ke/realms/xently"
        val testKeys = OpenIdTestKeys.rsa(issuer = testIssuer, audience = "*")
        val ownerToken = testKeys.accessToken {
            subject = authenticatedUserId.toString()
            audience = "*"
        }
        val outsiderToken = testKeys.accessToken {
            subject = outsiderUserId.toString()
            audience = "*"
        }
        testApplication {
            val provider = PostgresRepositoryProvider.connect(
                PostgresConnectionSettings(
                    jdbcUrl = postgres.jdbcUrl,
                    username = postgres.username,
                    password = postgres.password
                )
            )
            application {
                module(
                    repositoryProvider = provider,
                    oauth2Config = {
                        issuer = testIssuer
                        metadata = OpenIdProviderMetadata(
                            issuer = testIssuer,
                            authorizationEndpoint = "$testIssuer/protocol/openid-connect/auth",
                            tokenEndpoint = "$testIssuer/protocol/openid-connect/token",
                            jwksUri = "$testIssuer/protocol/openid-connect/certs"
                        )
                        jwt(testKeys)
                        bearer {
                            audience = setOf("*")
                        }
                    }
                )
            }
            val registration = client.post("/api/v1/me/profile") {
                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"username":"http-owner","displayName":"Owner"}""")
            }
            assertEquals(HttpStatusCode.Created, registration.status)
            val created = client.post("/api/v1/projects") {
                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"name":"Postgres HTTP","expenseCategories":["Tools"]}""")
            }
            assertEquals(HttpStatusCode.Created, created.status)
            val project = json.decodeFromString<Project>(created.bodyAsText())
            assertUuidV7(project.id)
            val expense = client.post("/api/v1/projects/${project.id}/expenses") {
                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"title":"Hammer","category":"MISCELLANEOUS","categoryName":"Tools","totalAmount":100.0,"transactionDate":"2026-01-15","payingPartnerId":"$authenticatedUserId"}""")
            }
            assertEquals(HttpStatusCode.Created, expense.status)
            val denied = client.get("/api/v1/projects/${project.id}/expenses") {
                header(HttpHeaders.Authorization, "Bearer $outsiderToken")
            }
            assertEquals(HttpStatusCode.NotFound, denied.status)
            val loaded = PostgresProjectRepository(connectR2dbc()).getExpenses(
                project.id,
                authenticatedUserId
            )
            assertEquals("Tools", loaded?.single()?.categoryName)
            provider.close()
        }
    }

    @Test
    fun legacyRepositoriesPersistFinanceAndFcmDetails() = runBlocking {
        val database = connectR2dbc()
        val partners = PostgresPartnerRepository(database)
        val expenses = PostgresExpenseRepository(database)
        val tranches = PostgresTrancheRepository(database)
        val notifications = PostgresNotificationRepository(database)
        val partner = Partner(
            id = Uuid.generateV7(),
            name = "Legacy",
            email = "legacy@example.test",
            fcmToken = "device-token"
        )
        assertEquals(partner, partners.save(partner))
        assertEquals(partner, PostgresPartnerRepository(connectR2dbc()).getById(partner.id))
        (1..20).map { index ->
            async { partners.save(partner.copy(fcmToken = "device-token-$index")) }
        }.awaitAll()
        assertEquals(true, partners.getById(partner.id)?.fcmToken?.startsWith("device-token-"))
        val expense = Expense(
            id = Uuid.generateV7(),
            title = "Tools",
            category = ExpenseCategory.MISCELLANEOUS,
            totalAmount = 15.0,
            transactionDate = LocalDate(2026, 1, 1),
            payingPartnerId = partner.id
        )
        assertNull(expenses.update(expense))
        assertEquals(expense, expenses.create(expense))
        assertEquals(
            expense.copy(totalAmount = 20.0),
            expenses.update(expense.copy(totalAmount = 20.0))
        )
        assertEquals(20.0, expenses.getById(expense.id)?.totalAmount)
        val tranche = TranchePayment(Uuid.generateV7(), partner.id, 5.0, LocalDate(2026, 2, 1))
        tranches.create(tranche)
        assertEquals(listOf(tranche), tranches.getByPartnerId(partner.id))
        val notification = AppNotification(
            id = Uuid.generateV7(),
            partnerId = partner.id,
            partnerName = partner.name,
            title = "Reminder",
            message = "Past due",
            amountOverdue = 15.0,
            monthYear = "February 2026",
            timestampEpochMs = 1L,
            fcmMessageId = "message-id",
        )
        notifications.create(notification)
        assertEquals(listOf(notification), notifications.getByPartnerId(partner.id))
        assertEquals(true, expenses.delete(expense.id))
        assertEquals(true, tranches.delete(tranche.id))
    }

    private fun user(id: String, username: String = "$id-${System.nanoTime()}"): ProjectUser =
        ProjectUser(
            id = Uuid.generateV7(),
            username = username,
            displayName = id,
            email = "$id@example.com"
        )

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer = PostgreSQLContainer("postgres:18-alpine").apply {
            withDatabaseName("expense_tracker")
            withUsername("expense_tracker")
            withPassword("expense_tracker")
        }
    }
}

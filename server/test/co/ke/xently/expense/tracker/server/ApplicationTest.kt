package co.ke.xently.expense.tracker.server

import co.ke.xently.expense.tracker.model.DashboardSummary
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.MyProjectsResponse
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.ProjectInvitation
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.server.repository.DEMO_USER_ID
import co.ke.xently.expense.tracker.server.repository.InMemoryRepositoryProvider
import co.ke.xently.expense.tracker.server.repository.seedDemoWorkspace
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.oidc.OidcProviderConfig
import io.ktor.server.auth.oidc.OpenIdProviderMetadata
import io.ktor.server.auth.oidc.OpenIdTestKeys
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class ApplicationTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun missingLegacyDevelopmentConfigUsesAmperClasspathResource() {
        val args = arrayOf("-config=src/main/resources/application-dev.yaml", "-port=9090")

        val normalized = normalizeEngineArgs(
            args = args,
            fileExists = { false },
            resourceExists = { it == "application-dev.yaml" }
        )

        assertEquals(listOf("-config=application-dev.yaml", "-port=9090"), normalized.toList())
    }

    @Test
    fun existingLegacyDevelopmentConfigTakesPrecedenceOverClasspathFallback() {
        val args = arrayOf("-config=src/main/resources/application-dev.yaml")

        val normalized = normalizeEngineArgs(
            args = args,
            fileExists = { it == "src/main/resources/application-dev.yaml" },
            resourceExists = { it == "application-dev.yaml" }
        )

        assertEquals(args.toList(), normalized.toList())
    }

    @Test
    fun existingLegacyClasspathResourceTakesPrecedenceOverAmperFallback() {
        val args = arrayOf("-config=src/main/resources/application-dev.yaml")

        val normalized = normalizeEngineArgs(
            args = args,
            fileExists = { false },
            resourceExists = { it == "src/main/resources/application-dev.yaml" || it == "application-dev.yaml" }
        )

        assertEquals(args.toList(), normalized.toList())
    }

    @Test
    fun otherConfigArgumentsAreNotRewrittenWhenNoMatchingResourceExists() {
        val args = arrayOf("-config=unavailable.yaml", "-port=9090")

        val normalized = normalizeEngineArgs(
            args = args,
            fileExists = { false },
            resourceExists = { false }
        )

        assertEquals(args.toList(), normalized.toList())
    }

    @Test
    fun serverConfigurationsUseApiPort8081() {
        listOf("application.yaml", "application-dev.yaml").forEach { configName ->
            val config = requireNotNull(javaClass.classLoader.getResourceAsStream(configName)) {
                "Missing server configuration: $configName"
            }.bufferedReader().use { it.readText() }

            val configuredPort = Regex("(?m)^\\s+port:\\s*(\\d+)\\s*$")
                .find(config)
                ?.groupValues
                ?.get(1)
            assertEquals("8081", configuredPort, "$configName should use the API port")
        }
    }

    private val testIssuer = "https://oauth2.xently.co.ke/realms/xently"
    private val testKeys = OpenIdTestKeys.rsa(
        issuer = testIssuer,
        audience = "*"
    )

    private fun testOAuth2Config(): OidcProviderConfig.() -> Unit = {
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

    private fun tokenFor(userId: Uuid): String = testKeys.accessToken {
        subject = userId.toString()
        audience = "*"
    }

    private val ownerUserId = Uuid.generateV7()
    private val partnerUserId = Uuid.generateV7()
    private val outsiderUserId = Uuid.generateV7()
    private val newUserId = Uuid.generateV7()

    private val ownerToken = tokenFor(ownerUserId)
    private val partnerToken = tokenFor(partnerUserId)
    private val outsiderToken = tokenFor(outsiderUserId)
    private val newUserToken = tokenFor(newUserId)

    @Test
    fun oidcRejectsUnauthenticatedAndInvalidTokens() = testApplication {
        application {
            module()
        }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me/projects").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/v1/me/projects") {
                header(HttpHeaders.Authorization, "Bearer untrusted-token")
            }.status
        )
        val wrongIssuerKeys = OpenIdTestKeys.rsa(
            issuer = "https://other.example.test/realms/other",
            audience = "*"
        )
        val wrongToken = wrongIssuerKeys.accessToken {
            subject = ownerUserId.toString()
            audience = "*"
        }
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/v1/me/projects") {
                header(HttpHeaders.Authorization, "Bearer $wrongToken")
            }.status
        )
    }

    @Test
    fun demoAuthenticationRequiresExplicitInMemoryConfiguration() {
        assertEquals(false, demoAuthenticationEnabled("inmemory", false))
        assertEquals(false, demoAuthenticationEnabled("postgres", false))
        assertEquals(true, demoAuthenticationEnabled("inmemory", true))
        assertFailsWith<IllegalArgumentException> {
            demoAuthenticationEnabled("postgres", true)
        }
    }

    @Test
    fun demoWorkspaceIsSeededAndAccessibleWithValidOidcToken() = testApplication {
        val repositoryProvider = InMemoryRepositoryProvider()
        val project = seedDemoWorkspace(repositoryProvider.projectRepository)
        application {
            module(
                repositoryProvider = repositoryProvider
            )
        }

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me/projects").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/v1/me/projects") {
                header(HttpHeaders.Authorization, "Bearer invalid-demo-token")
            }.status
        )

        val headers = HttpHeaders.Authorization to "Bearer ${tokenFor(DEMO_USER_ID)}"
        val profile = client.get("/api/v1/me/profile") { header(headers.first, headers.second) }
        assertEquals(HttpStatusCode.OK, profile.status)
        assertTrue(profile.bodyAsText().contains("vin"))

        val projectsResponse =
            client.get("/api/v1/me/projects") { header(headers.first, headers.second) }
        assertEquals(HttpStatusCode.OK, projectsResponse.status)
        val projects = json.decodeFromString<MyProjectsResponse>(projectsResponse.bodyAsText())
        assertEquals(listOf(project.id), projects.projects.map { it.id })
        assertEquals(project.id, projects.defaultProjectId)

        val invitations =
            client.get("/api/v1/me/invitations") { header(headers.first, headers.second) }
        assertEquals(HttpStatusCode.OK, invitations.status)
        assertTrue(invitations.bodyAsText().contains("Community Orchard"))

        val expenses = client.get("/api/v1/projects/${project.id}/expenses") {
            header(headers.first, headers.second)
        }
        assertEquals(HttpStatusCode.OK, expenses.status)
        assertTrue(expenses.bodyAsText().contains("Land preparation"))
        assertTrue(expenses.bodyAsText().contains("Seedlings and delivery"))

        val tranches = client.get("/api/v1/projects/${project.id}/tranches") {
            header(headers.first, headers.second)
        }
        assertEquals(HttpStatusCode.OK, tranches.status)
        assertTrue(tranches.bodyAsText().contains("DEMO-001"))
    }

    @Test
    fun projectExpenseCategoriesAreValidatedScopedAndReturned() = testApplication {
        val repositoryProvider = InMemoryRepositoryProvider()
        repositoryProvider.projectRepository.registerUser(
            ProjectUser(ownerUserId, "owner", "Owner", "owner@example.test")
        )
        application {
            module(
                repositoryProvider = repositoryProvider
            )
        }
        val authHeader = HttpHeaders.Authorization to "Bearer $ownerToken"

        val firstProjectResponse = client.post("/api/v1/projects") {
            header(authHeader.first, authHeader.second)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"name":"Orchard","expenseCategories":["Soil testing","Transport"]}""")
        }
        assertEquals(HttpStatusCode.Created, firstProjectResponse.status)
        val firstProject = json.decodeFromString<Project>(firstProjectResponse.bodyAsText())
        assertEquals(listOf("Soil testing", "Transport"), firstProject.expenseCategories)

        val secondProjectResponse = client.post("/api/v1/projects") {
            header(authHeader.first, authHeader.second)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"name":"Greenhouse","expenseCategories":["Seedlings"]}""")
        }
        assertEquals(HttpStatusCode.Created, secondProjectResponse.status)
        val secondProject = json.decodeFromString<Project>(secondProjectResponse.bodyAsText())

        val createdExpense = client.post("/api/v1/projects/${firstProject.id}/expenses") {
            header(authHeader.first, authHeader.second)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(
                """{"title":"Soil sample","category":"MISCELLANEOUS","categoryName":"soil TESTING","totalAmount":1200.0,"transactionDate":"2026-05-01","payingPartnerId":"$ownerUserId"}"""
            )
        }
        assertEquals(HttpStatusCode.Created, createdExpense.status)
        assertEquals(
            "Soil testing",
            json.decodeFromString<Expense>(createdExpense.bodyAsText()).categoryName
        )

        val savedExpenses = client.get("/api/v1/projects/${firstProject.id}/expenses") {
            header(authHeader.first, authHeader.second)
        }
        assertEquals(
            "Soil testing",
            json.decodeFromString<List<Expense>>(savedExpenses.bodyAsText()).single().categoryName
        )
        val dashboard = client.get("/api/v1/projects/${firstProject.id}/dashboard") {
            header(authHeader.first, authHeader.second)
        }
        assertEquals(
            1200.0,
            json.decodeFromString<DashboardSummary>(dashboard.bodyAsText()).categoryBreakdownsByName["Soil testing"]
        )

        val categoryFromOtherProject =
            client.post("/api/v1/projects/${secondProject.id}/expenses") {
                header(authHeader.first, authHeader.second)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(
                    """{"title":"Soil sample","category":"MISCELLANEOUS","categoryName":"Soil testing","totalAmount":1200.0,"transactionDate":"2026-05-01","payingPartnerId":"$ownerUserId"}"""
                )
            }
        assertEquals(HttpStatusCode.BadRequest, categoryFromOtherProject.status)

        val missingCategoryName = client.post("/api/v1/projects/${firstProject.id}/expenses") {
            header(authHeader.first, authHeader.second)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(
                """{"title":"Soil sample","category":"MISCELLANEOUS","totalAmount":1200.0,"transactionDate":"2026-05-01","payingPartnerId":"$ownerUserId"}"""
            )
        }
        assertEquals(HttpStatusCode.BadRequest, missingCategoryName.status)

        val duplicateCategory = client.post("/api/v1/projects") {
            header(authHeader.first, authHeader.second)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"name":"Invalid","expenseCategories":["Tools"," tools "]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, duplicateCategory.status)
        val blankCategory = client.post("/api/v1/projects") {
            header(authHeader.first, authHeader.second)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"name":"Invalid","expenseCategories":[" "]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, blankCategory.status)
    }

    @Test
    fun testRootAndHealth() = testApplication {
        val repo = InMemoryRepositoryProvider()
        application {
            module(
                repositoryProvider = repo
            )
        }

        val rootResponse = client.get("/")
        assertEquals(HttpStatusCode.OK, rootResponse.status)
        assertTrue(rootResponse.bodyAsText().contains("Sugarcane Season Expense Tracker"))

        val healthResponse = client.get("/api/v1/health")
        assertEquals(HttpStatusCode.OK, healthResponse.status)
        assertTrue(healthResponse.bodyAsText().contains("healthy"))

        val openApiResponse = client.get("/api/v1/openapi.json")
        assertEquals(HttpStatusCode.OK, openApiResponse.status)
        val openApiBody = openApiResponse.bodyAsText()
        json.parseToJsonElement(openApiBody)
        assertTrue(openApiBody.contains("openapi"))
        assertTrue(openApiBody.contains("Project Expense Tracker API"))
        assertTrue(openApiBody.contains("/api/v1/projects/{projectId}/expenses"))
        assertTrue(openApiBody.contains("BearerAuth"))
        assertTrue(openApiBody.contains("\"url\": \"http://localhost:8081\""))

        val swaggerUiResponse = client.get("/api/v1/swagger")
        assertEquals(HttpStatusCode.OK, swaggerUiResponse.status)
        assertTrue(swaggerUiResponse.bodyAsText().contains("SwaggerUIBundle"))
    }

    @Test
    fun testDashboardAndLedgers() = testApplication {
        val repo = InMemoryRepositoryProvider()
        application {
            module(
                enableLegacyFinanceRoutes = true,
                repositoryProvider = repo
            )
        }

        val response = client.get("/api/v1/dashboard?asOfDate=2026-11-02")
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        val dashboard = json.decodeFromString<DashboardSummary>(body)

        assertTrue(dashboard.totalExpenses > 0)
        assertEquals(3, dashboard.partnerSummaries.size)
        assertTrue(dashboard.partnerSummaries.any { it.partnerId == InMemoryRepositoryProvider.partnerHarrisonId })
    }

    @Test
    fun testCreateExpenseAndTranche() = testApplication {
        val repo = InMemoryRepositoryProvider()
        application {
            module(
                enableLegacyFinanceRoutes = true,
                repositoryProvider = repo
            )
        }

        // Post expense
        // language=JSON
        val expenseJson = """
            {
                "title": "Sugarcane Loading & Transport",
                "category": "TRANSPORT",
                "totalAmount": 36000.0,
                "currency": "KES",
                "transactionDate": "2026-08-10",
                "payingPartnerId": "${InMemoryRepositoryProvider.partnerHarrisonId}",
                "notes": "Lorry transport to factory"
            }
        """.trimIndent()

        val expRes = client.post("/api/v1/expenses") {
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(expenseJson)
        }
        assertEquals(HttpStatusCode.Created, expRes.status)
        assertTrue(expRes.bodyAsText().contains("TRANSPORT"))

        // Post tranche
        // language=JSON
        val trancheJson = """
            {
                "partnerId": "${InMemoryRepositoryProvider.partnerVinId}",
                "amount": 12000.0,
                "paymentDate": "2026-08-15",
                "notes": "Transport share contribution",
                "referenceNumber": "MPESA-TRX999"
            }
        """.trimIndent()

        val trancheRes = client.post("/api/v1/tranches") {
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(trancheJson)
        }
        assertEquals(HttpStatusCode.Created, trancheRes.status)
        assertTrue(trancheRes.bodyAsText().contains("MPESA-TRX999"))
    }

    @Test
    fun testRevenueSplitCalculationRoute() = testApplication {
        val repo = InMemoryRepositoryProvider()
        application {
            module(
                enableLegacyFinanceRoutes = true,
                repositoryProvider = repo
            )
        }

        // language=JSON
        val requestJson = """
            {
                "grossFactoryPayout": 450000.0,
                "harvestOperationsExpenses": 60000.0
            }
        """.trimIndent()

        val response = client.post("/api/v1/revenue-split") {
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(requestJson)
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertTrue(body.contains("netFactoryPayout"))
        assertTrue(body.contains("390000"))
    }

    @Test
    fun testTriggerOverdueNotificationCheck() = testApplication {
        val repo = InMemoryRepositoryProvider()
        application {
            module(
                enableLegacyFinanceRoutes = true,
                repositoryProvider = repo
            )
        }

        val response = client.post("/api/v1/notifications/trigger-check?asOfDate=2026-11-02")
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertTrue(body.contains("dispatchedCount"))
    }

    @Test
    fun projectMembershipAndFinanceAreScopedToAuthenticatedUsers() = testApplication {
        application {
            module()
        }

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me/projects").status)

        suspend fun register(token: String, username: String) = client.post("/api/v1/me/profile") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"username":"$username","displayName":"${username.replaceFirstChar { it.uppercase() }}"}""")
        }

        assertEquals(HttpStatusCode.Created, register(ownerToken, "owner").status)
        assertEquals(HttpStatusCode.Created, register(partnerToken, "partner").status)
        assertEquals(HttpStatusCode.Created, register(outsiderToken, "outsider").status)
        assertEquals(HttpStatusCode.Conflict, register(newUserToken, "partner").status)

        val projectResponse = client.post("/api/v1/projects") {
            header(HttpHeaders.Authorization, "Bearer $ownerToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"name":"Community Garden","description":"Shared land"}""")
        }
        assertEquals(HttpStatusCode.Created, projectResponse.status)
        val project = json.decodeFromString<Project>(projectResponse.bodyAsText())

        val ownerProjects = client.get("/api/v1/me/projects") {
            header(HttpHeaders.Authorization, "Bearer $ownerToken")
        }
        assertEquals(HttpStatusCode.OK, ownerProjects.status)
        assertTrue(ownerProjects.bodyAsText().contains(project.id.toString()))

        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/v1/projects/${project.id}") {
                header(HttpHeaders.Authorization, "Bearer $outsiderToken")
            }.status
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/v1/me/projects") {
                header(HttpHeaders.Authorization, "Bearer invalid-token")
            }.status
        )

        val inviteBody = """{"username":"partner"}"""
        val nonOwnerInvite = client.post("/api/v1/projects/${project.id}/invitations") {
            header(HttpHeaders.Authorization, "Bearer $partnerToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(inviteBody)
        }
        assertEquals(HttpStatusCode.Forbidden, nonOwnerInvite.status)

        val invitationResponse = client.post("/api/v1/projects/${project.id}/invitations") {
            header(HttpHeaders.Authorization, "Bearer $ownerToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(inviteBody)
        }
        assertEquals(HttpStatusCode.Created, invitationResponse.status)
        val invitation = json.decodeFromString<ProjectInvitation>(invitationResponse.bodyAsText())
        val duplicateInvite = client.post("/api/v1/projects/${project.id}/invitations") {
            header(HttpHeaders.Authorization, "Bearer $ownerToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(inviteBody)
        }
        assertEquals(HttpStatusCode.Conflict, duplicateInvite.status)

        val wrongUserResponse = client.post("/api/v1/invitations/${invitation.id}/respond") {
            header(HttpHeaders.Authorization, "Bearer $outsiderToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"accept":true}""")
        }
        assertEquals(HttpStatusCode.Forbidden, wrongUserResponse.status)

        val acceptResponse = client.post("/api/v1/invitations/${invitation.id}/respond") {
            header(HttpHeaders.Authorization, "Bearer $partnerToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"accept":true}""")
        }
        assertEquals(HttpStatusCode.OK, acceptResponse.status)
        val partnerProjects = json.decodeFromString<MyProjectsResponse>(
            client.get("/api/v1/me/projects") {
                header(HttpHeaders.Authorization, "Bearer $partnerToken")
            }.bodyAsText()
        )
        assertEquals(project.id, partnerProjects.defaultProjectId)

        val expenseResponse = client.post("/api/v1/projects/${project.id}/expenses") {
            header(HttpHeaders.Authorization, "Bearer $ownerToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(
                """{"title":"Seeds","category":"SEEDLINGS","totalAmount":100.0,"transactionDate":"2026-04-03","payingPartnerId":"$ownerUserId"}"""
            )
        }
        assertEquals(HttpStatusCode.Created, expenseResponse.status)
        assertTrue(expenseResponse.bodyAsText().contains(partnerUserId.toString()))

        val secondProjectResponse = client.post("/api/v1/projects") {
            header(HttpHeaders.Authorization, "Bearer $outsiderToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"name":"Art Collective"}""")
        }
        assertEquals(HttpStatusCode.Created, secondProjectResponse.status)
        val secondProject = json.decodeFromString<Project>(secondProjectResponse.bodyAsText())
        val secondInvitation = client.post("/api/v1/projects/${secondProject.id}/invitations") {
            header(HttpHeaders.Authorization, "Bearer $outsiderToken")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(inviteBody)
        }
        assertEquals(HttpStatusCode.Created, secondInvitation.status)
        val secondInvitationId =
            json.decodeFromString<ProjectInvitation>(secondInvitation.bodyAsText()).id
        val acceptSecondInvitation =
            client.post("/api/v1/invitations/$secondInvitationId/respond") {
                header(HttpHeaders.Authorization, "Bearer $partnerToken")
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"accept":true}""")
            }
        assertEquals(HttpStatusCode.OK, acceptSecondInvitation.status)

        val partnerProjectsWithMultipleMemberships = json.decodeFromString<MyProjectsResponse>(
            client.get("/api/v1/me/projects") {
                header(HttpHeaders.Authorization, "Bearer $partnerToken")
            }.bodyAsText()
        )
        assertEquals(2, partnerProjectsWithMultipleMemberships.projects.size)
        assertEquals(null, partnerProjectsWithMultipleMemberships.defaultProjectId)

        val secondProjectExpenses = client.get("/api/v1/projects/${secondProject.id}/expenses") {
            header(HttpHeaders.Authorization, "Bearer $partnerToken")
        }
        assertEquals(HttpStatusCode.OK, secondProjectExpenses.status)
        assertEquals("[]", secondProjectExpenses.bodyAsText())

        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/v1/projects/${secondProject.id}") {
                header(HttpHeaders.Authorization, "Bearer $ownerToken")
            }.status
        )

        val outsiderExpenses = client.get("/api/v1/projects/${project.id}/expenses") {
            header(HttpHeaders.Authorization, "Bearer $outsiderToken")
        }
        assertEquals(HttpStatusCode.NotFound, outsiderExpenses.status)

        val legacyGlobalDashboard = client.get("/api/v1/dashboard") {
            header(HttpHeaders.Authorization, "Bearer $ownerToken")
        }
        assertEquals(HttpStatusCode.NotFound, legacyGlobalDashboard.status)
    }
}

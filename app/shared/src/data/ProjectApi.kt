package co.ke.xently.expense.tracker.data

import co.ke.xently.expense.tracker.model.CreateProjectRequest
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.InviteProjectPartnerRequest
import co.ke.xently.expense.tracker.model.MyProjectsResponse
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.ProjectInvitation
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.model.RegistrationRequest
import co.ke.xently.expense.tracker.model.RespondToInvitationRequest
import co.ke.xently.expense.tracker.model.SeasonRevenueCalculation
import co.ke.xently.expense.tracker.model.TranchePayment
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.auth.Auth
import io.ktor.client.plugins.auth.authProvider
import io.ktor.client.plugins.auth.providers.BearerAuthProvider
import io.ktor.client.plugins.auth.providers.BearerTokens
import io.ktor.client.plugins.auth.providers.bearer
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isWebsocket
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

const val DEMO_ACCESS_TOKEN = "local-demo-token"

expect fun defaultDemoServiceUrl(): String
expect fun defaultHttpClientEngine(): HttpClientEngineFactory<*>
expect fun defaultHttpLogger(): Logger
expect fun createPlatformHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient

@Serializable
data class ProjectMemberResponse(
    val user: ProjectUser,
    val membership: co.ke.xently.expense.tracker.model.ProjectMembership
)

@Serializable
data class CreateExpensePayload(
    val title: String,
    val category: String,
    val categoryName: String? = null,
    val totalAmount: Double,
    val currency: String = "KES",
    val transactionDate: String,
    val payingPartnerId: Uuid,
    val notes: String = ""
)

@Serializable
data class CreateTranchePayload(
    val partnerId: Uuid,
    val amount: Double,
    val paymentDate: String,
    val notes: String = "",
    val referenceNumber: String = ""
)

@Serializable
data class RevenueSplitPayload(
    val grossFactoryPayout: Double,
    val harvestOperationsExpenses: Double
)

interface ProjectApi {
    suspend fun getProfile(baseUrl: String): ProjectUser
    suspend fun register(
        baseUrl: String,
        username: String,
        displayName: String
    ): ProjectUser

    suspend fun getProjects(baseUrl: String): MyProjectsResponse
    suspend fun getInvitations(baseUrl: String): List<ProjectInvitation>
    suspend fun createProject(
        baseUrl: String,
        name: String,
        description: String,
        expenseCategories: List<String> = emptyList()
    ): Project

    suspend fun invite(
        baseUrl: String,
        projectId: Uuid,
        username: String
    ): ProjectInvitation

    suspend fun respondToInvitation(
        baseUrl: String,
        invitationId: Uuid,
        accept: Boolean
    ): ProjectInvitation

    suspend fun getMembers(
        baseUrl: String,
        projectId: Uuid
    ): List<ProjectMemberResponse>

    suspend fun getExpenses(baseUrl: String, projectId: Uuid): List<Expense>
    suspend fun createExpense(
        baseUrl: String,
        projectId: Uuid,
        payload: CreateExpensePayload
    ): Expense

    suspend fun deleteExpense(baseUrl: String, projectId: Uuid, expenseId: Uuid)
    suspend fun getTranches(baseUrl: String, projectId: Uuid): List<TranchePayment>
    suspend fun createTranche(
        baseUrl: String,
        projectId: Uuid,
        payload: CreateTranchePayload
    ): TranchePayment

    suspend fun calculateRevenueSplit(
        baseUrl: String,
        projectId: Uuid,
        payload: RevenueSplitPayload
    ): SeasonRevenueCalculation

    fun clearAuthCache() {}
}

class ApiException(val statusCode: Int, message: String) : Exception(message)

fun createDefaultHttpClient(
    tokenStore: AuthTokenStore = InMemoryAuthTokenStore(),
    refreshAccessToken: suspend () -> String? = { null }
): HttpClient = createPlatformHttpClient {
    expectSuccess = false
    defaultRequest {
        contentType(ContentType.Application.Json)
    }
    install(HttpRedirect) {
        checkHttpMethod = false
    }
    install(HttpRequestRetry) {
        retryIf(maxRetries = 3) { _, response ->
            response.status == HttpStatusCode.RequestTimeout ||
                response.status.value in 500..599
        }
        exponentialDelay(baseDelayMs = 3_000L)
    }
    install(ContentNegotiation) {
        json(Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        })
    }
    install(Logging) {
        logger = defaultHttpLogger()
        level = LogLevel.HEADERS
        sanitizeHeader { header -> header == HttpHeaders.Authorization }
    }
    install(HttpTimeout) {
        val timeout = 30.seconds.inWholeMilliseconds
        connectTimeoutMillis = timeout
        requestTimeoutMillis = timeout
        socketTimeoutMillis = timeout
    }
    install(Auth) {
        bearer {
            loadTokens {
                tokenStore.read()?.let { stored ->
                    BearerTokens(
                        accessToken = stored.accessToken,
                        refreshToken = stored.refreshToken
                    )
                }
            }
            refreshTokens {
                val freshToken = refreshAccessToken()?.takeIf { it.isNotBlank() }
                if (freshToken != null) {
                    val refreshToken = tokenStore.read()?.refreshToken ?: oldTokens?.refreshToken
                    tokenStore.save(freshToken, refreshToken)
                    BearerTokens(accessToken = freshToken, refreshToken = refreshToken)
                } else {
                    tokenStore.clear()
                    null
                }
            }
            sendWithoutRequest { request ->
                request.headers[HttpHeaders.Authorization] != "" &&
                    !request.url.protocol.isWebsocket()
            }
        }
    }
}

class KtorProjectApi(
    private val tokenStore: AuthTokenStore = InMemoryAuthTokenStore(),
    private val refreshAccessToken: suspend () -> String? = { null },
    private val client: HttpClient = createDefaultHttpClient(
        tokenStore = tokenStore,
        refreshAccessToken = refreshAccessToken
    )
) : ProjectApi {
    override fun clearAuthCache() {
        client.authProvider<BearerAuthProvider>()?.clearToken()
    }

    override suspend fun getProfile(baseUrl: String): ProjectUser =
        client.get(url(baseUrl, "/me/profile")).decode()

    override suspend fun register(
        baseUrl: String,
        username: String,
        displayName: String
    ): ProjectUser = client.post(url(baseUrl, "/me/profile")) {
        jsonBody(RegistrationRequest(username, displayName))
    }.decode()

    override suspend fun getProjects(baseUrl: String): MyProjectsResponse =
        client.get(url(baseUrl, "/me/projects")).decode()

    override suspend fun getInvitations(baseUrl: String): List<ProjectInvitation> =
        client.get(url(baseUrl, "/me/invitations")).decode()

    override suspend fun createProject(
        baseUrl: String,
        name: String,
        description: String,
        expenseCategories: List<String>
    ): Project = client.post(url(baseUrl, "/projects")) {
        jsonBody(CreateProjectRequest(name, description, expenseCategories))
    }.decode()

    override suspend fun invite(
        baseUrl: String,
        projectId: Uuid,
        username: String
    ): ProjectInvitation = client.post(url(baseUrl, "/projects/$projectId/invitations")) {
        jsonBody(InviteProjectPartnerRequest(username))
    }.decode()

    override suspend fun respondToInvitation(
        baseUrl: String,
        invitationId: Uuid,
        accept: Boolean
    ): ProjectInvitation = client.post(url(baseUrl, "/invitations/$invitationId/respond")) {
        jsonBody(RespondToInvitationRequest(accept))
    }.decode()

    override suspend fun getMembers(
        baseUrl: String,
        projectId: Uuid
    ): List<ProjectMemberResponse> =
        client.get(url(baseUrl, "/projects/$projectId/members")).decode()

    override suspend fun getExpenses(
        baseUrl: String,
        projectId: Uuid
    ): List<Expense> =
        client.get(url(baseUrl, "/projects/$projectId/expenses")).decode()

    override suspend fun createExpense(
        baseUrl: String,
        projectId: Uuid,
        payload: CreateExpensePayload
    ): Expense = client.post(url(baseUrl, "/projects/$projectId/expenses")) {
        jsonBody(payload)
    }.decode()

    override suspend fun deleteExpense(
        baseUrl: String,
        projectId: Uuid,
        expenseId: Uuid
    ) {
        client.delete(url(baseUrl, "/projects/$projectId/expenses/$expenseId")).decode<Unit>()
    }

    override suspend fun getTranches(
        baseUrl: String,
        projectId: Uuid
    ): List<TranchePayment> =
        client.get(url(baseUrl, "/projects/$projectId/tranches")).decode()

    override suspend fun createTranche(
        baseUrl: String,
        projectId: Uuid,
        payload: CreateTranchePayload
    ): TranchePayment = client.post(url(baseUrl, "/projects/$projectId/tranches")) {
        jsonBody(payload)
    }.decode()

    override suspend fun calculateRevenueSplit(
        baseUrl: String,
        projectId: Uuid,
        payload: RevenueSplitPayload
    ): SeasonRevenueCalculation = client.post(url(baseUrl, "/projects/$projectId/revenue-split")) {
        jsonBody(payload)
    }.decode()

    private fun io.ktor.client.request.HttpRequestBuilder.jsonBody(body: Any) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend inline fun <reified T> HttpResponse.decode(): T {
        if (status == HttpStatusCode.NotFound) throw ApiException(status.value, "Not found")
        if (status.value !in 200..299) throw ApiException(
            status.value,
            "Request failed (${status.value})"
        )
        return if (status == HttpStatusCode.NoContent || T::class == Unit::class) Unit as T else body()
    }

    private fun url(baseUrl: String, path: String): String =
        "${baseUrl.trim().trimEnd('/')}/api/v1$path"
}
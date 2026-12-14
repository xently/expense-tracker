package co.ke.xently.expense.tracker.data

import co.ke.xently.expense.tracker.auth.OAuthConfig
import co.ke.xently.expense.tracker.auth.createOAuthClient
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class ProjectApiWasmJsTest {
    @Test
    fun profileRequestUsesBrowserFetch() = runTest {
        installFetchMock()
        try {
            val tokenStore = InMemoryAuthTokenStore(StoredAuthTokens(accessToken = "demo-token"))
            val profile = KtorProjectApi(
                baseUrl = "http://localhost:8081",
                tokenStore = tokenStore
            ).getProfile()

            assertEquals(Uuid.parse("01a20044-7326-74a6-80a9-3afe68aa4bef"), profile.id)
            assertEquals("http://localhost:8081/api/v1/me/profile", lastFetchUrl())
            assertEquals("Bearer demo-token", lastFetchAuthorization())
        } finally {
            restoreFetch()
        }
    }

    @Test
    fun resolveWebServiceUrlSelectsDevOrProductionApi() {
        assertEquals("https://dev.api.expense.tracker.xently.co.ke", resolveWebServiceUrl(""))
        assertEquals("https://dev.api.expense.tracker.xently.co.ke", resolveWebServiceUrl("localhost"))
        assertEquals("https://dev.api.expense.tracker.xently.co.ke", resolveWebServiceUrl("127.0.0.1"))
        assertEquals(
            "https://api.expense.tracker.xently.co.ke",
            resolveWebServiceUrl("expense.tracker.xently.co.ke")
        )
        assertEquals(
            "https://custom.api.example",
            resolveWebServiceUrl("expense.tracker.xently.co.ke", "https://custom.api.example/")
        )
        assertEquals(
            "http://localhost:8081",
            resolveWebServiceUrl("localhost", "http://localhost:8081/")
        )
    }

    @Test
    fun unauthorizedResponseWithFailedRefreshClearsTokensAndThrows401() = runTest {
        installUnauthorizedFetchMock()
        try {
            val tokenStore = InMemoryAuthTokenStore(
                StoredAuthTokens(accessToken = "expired-token", refreshToken = "expired-refresh")
            )
            val api = KtorProjectApi(
                baseUrl = "http://localhost:8081",
                tokenStore = tokenStore,
                refreshAccessToken = { null }
            )
            val error = assertFailsWith<ApiException> {
                api.getProfile()
            }
            assertEquals(401, error.statusCode)
            assertNull(tokenStore.read())
        } finally {
            restoreFetch()
        }
    }

    @Test
    fun webOAuthRefreshFailureReturnsNullWithoutNullCastError() = runTest {
        installMockAppAuthAndWindow(failRefresh = true)
        try {
            val tokenStore = InMemoryAuthTokenStore(
                StoredAuthTokens(accessToken = "expired-token", refreshToken = "expired-refresh")
            )
            val client = createOAuthClient(
                config = OAuthConfig(issuer = "https://oauth.example", clientId = "client-1"),
                tokenStore = tokenStore
            )
            val fresh = client.getFreshAccessToken()
            assertNull(fresh)
            assertNull(tokenStore.read())
        } finally {
            restoreMockAppAuthAndWindow()
        }
    }

    @Test
    fun dataStoreTokenStoreAnd401FlowWorkInWasmJs() = runTest {
        initializeClientStorage(null)
        installUnauthorizedFetchMock()
        installMockAppAuthAndWindow(failRefresh = true)
        try {
            val tokenStore = createAuthTokenStore()
            tokenStore.save("expired-token", "expired-refresh")
            val oauthClient = createOAuthClient(
                config = OAuthConfig(issuer = "https://oauth.example", clientId = "client-1"),
                tokenStore = tokenStore
            )
            val api = KtorProjectApi(
                baseUrl = "http://localhost:8081",
                tokenStore = tokenStore,
                refreshAccessToken = { oauthClient.getFreshAccessToken() }
            )
            val error = assertFailsWith<ApiException> {
                api.getProfile()
            }
            assertEquals(401, error.statusCode)
            assertNull(tokenStore.read())
        } finally {
            restoreMockAppAuthAndWindow()
            restoreFetch()
        }
    }
}

private fun installFetchMock(): Unit = js(
    // language=JS
    code = """{
        globalThis.__projectApiOriginalFetch = globalThis.fetch;
        globalThis.fetch = async (input, init = {}) => {
            globalThis.__projectApiFetchUrl = typeof input === "string" ? input : input.url;
            globalThis.__projectApiFetchAuthorization = new Headers(init.headers).get("Authorization");
            return new Response(
                JSON.stringify({
                    id: "01a20044-7326-74a6-80a9-3afe68aa4bef",
                    username: "browser-user",
                    displayName: "Browser User",
                    email: "browser@example.test"
                }),
                { status: 200, headers: { "Content-Type": "application/json" } }
            );
        };
    }"""
)

private fun lastFetchUrl(): String = js("globalThis.__projectApiFetchUrl")

private fun lastFetchAuthorization(): String = js("globalThis.__projectApiFetchAuthorization")

private fun restoreFetch(): Unit =
    js("{ globalThis.fetch = globalThis.__projectApiOriginalFetch; }")

private fun installUnauthorizedFetchMock(): Unit = js(
    // language=JS
    code = """{
        globalThis.__projectApiOriginalFetch = globalThis.fetch;
        globalThis.fetch = async () => new Response(
            JSON.stringify({ error: "Unauthorized" }),
            { status: 401, headers: { "Content-Type": "application/json" } }
        );
    }"""
)

private fun installMockAppAuthAndWindow(failRefresh: Boolean): Unit = js(
    // language=JS
    code = """{
        globalThis.__savedAppAuth = window.AppAuth;
        window.AppAuth = {
            FetchRequestor: class {},
            GRANT_TYPE_REFRESH_TOKEN: "refresh_token",
            AuthorizationServiceConfiguration: {
                fetchFromIssuer: async () => ({})
            },
            TokenRequest: class {
                constructor(opts) { this.opts = opts; }
            },
            BaseTokenRequestHandler: class {
                performTokenRequest() {
                    if (failRefresh) {
                        return Promise.reject(new Error("invalid_grant"));
                    }
                    return Promise.resolve({ accessToken: "new-access", refreshToken: "new-refresh" });
                }
            }
        };
    }"""
)

private fun restoreMockAppAuthAndWindow(): Unit = js(
    "{ window.AppAuth = globalThis.__savedAppAuth; }"
)
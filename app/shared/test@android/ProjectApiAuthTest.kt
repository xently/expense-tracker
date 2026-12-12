package co.ke.xently.expense.tracker.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProjectApiAuthTest {
    @Test
    fun androidDefaultHttpClientEngineIsOkHttp() {
        assertEquals(OkHttp, defaultHttpClientEngine())
    }

    @Test
    fun ktorProjectApiReloadsTokenAfterClearAuthCache() = runTest {
        val seenAuthHeaders = mutableListOf<String?>()
        val server = startTestHttpServer(seenAuthHeaders) { _, _ ->
            200 to """{"id":"01a20044-7326-74a6-80a9-3afe68aa4bef","username":"vin","displayName":"Vin","email":"vin@example.test"}"""
        }
        try {
            val tokenStore = InMemoryAuthTokenStore(StoredAuthTokens("token-one"))
            val api = KtorProjectApi(
                baseUrl = "http://127.0.0.1:${server.localPort}",
                tokenStore = tokenStore
            )

            api.getProfile()
            tokenStore.save("token-two")
            api.clearAuthCache()
            api.getProfile()

            assertEquals(listOf<String?>("Bearer token-one", "Bearer token-two"), seenAuthHeaders)
        } finally {
            server.close()
        }
    }

    @Test
    fun dataStoreTokenStoreSavesPreservesRefreshTokenAndClears() = runTest {
        val tempDir = createTempDirectory("datastore-auth-test").toFile()
        try {
            val dataStore = PreferenceDataStoreFactory.createWithPath(
                produceFile = { File(tempDir, "auth.preferences_pb").absolutePath.toPath() }
            )
            val store = DataStoreAuthTokenStore(dataStore)

            assertNull(store.read())

            store.save(accessToken = "access-1", refreshToken = "refresh-1")
            assertEquals(StoredAuthTokens("access-1", "refresh-1"), store.read())

            store.save(accessToken = "access-2")
            assertEquals(StoredAuthTokens("access-2", "refresh-1"), store.read())

            store.clear()
            assertNull(store.read())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun ktorProjectApiRefreshesTokenOn401AndRetriesRequest() = runTest {
        val tempDir = createTempDirectory("api-refresh-test").toFile()
        val seenAuthHeaders = mutableListOf<String?>()
        val server = startTestHttpServer(seenAuthHeaders) { callIndex, authHeader ->
            if (callIndex == 0) {
                assertEquals("Bearer expired-token", authHeader)
                401 to """{"error":"Unauthorized"}"""
            } else {
                assertEquals("Bearer fresh-token", authHeader)
                200 to """{"id":"01a20044-7326-74a6-80a9-3afe68aa4bef","username":"vin","displayName":"Vin","email":"vin@example.test"}"""
            }
        }
        try {
            val dataStore = PreferenceDataStoreFactory.createWithPath(
                produceFile = { File(tempDir, "auth.preferences_pb").absolutePath.toPath() }
            )
            val tokenStore = DataStoreAuthTokenStore(dataStore)
            tokenStore.save(accessToken = "expired-token", refreshToken = "refresh-token")

            var refreshCalls = 0
            val api = KtorProjectApi(
                baseUrl = "http://127.0.0.1:${server.localPort}",
                tokenStore = tokenStore,
                refreshAccessToken = {
                    refreshCalls++
                    "fresh-token"
                }
            )

            val profile = api.getProfile()
            assertEquals("vin", profile.username)
            assertEquals(1, refreshCalls)
            assertEquals(listOf<String?>("Bearer expired-token", "Bearer fresh-token"), seenAuthHeaders)
            assertEquals(StoredAuthTokens("fresh-token", "refresh-token"), tokenStore.read())
        } finally {
            server.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun ktorProjectApiClearsTokensAndThrows401WhenRefreshFails() = runTest {
        val tempDir = createTempDirectory("api-refresh-fail-test").toFile()
        val seenAuthHeaders = mutableListOf<String?>()
        val server = startTestHttpServer(seenAuthHeaders) { _, _ ->
            401 to """{"error":"Unauthorized"}"""
        }
        try {
            val dataStore = PreferenceDataStoreFactory.createWithPath(
                produceFile = { File(tempDir, "auth.preferences_pb").absolutePath.toPath() }
            )
            val tokenStore = DataStoreAuthTokenStore(dataStore)
            tokenStore.save(accessToken = "expired-token", refreshToken = "refresh-token")

            var refreshCalls = 0
            val api = KtorProjectApi(
                baseUrl = "http://127.0.0.1:${server.localPort}",
                tokenStore = tokenStore,
                refreshAccessToken = {
                    refreshCalls++
                    null
                }
            )

            val error = assertFailsWith<ApiException> {
                api.getProfile()
            }
            assertEquals(401, error.statusCode)
            assertEquals(1, refreshCalls)
            assertEquals(listOf<String?>("Bearer expired-token"), seenAuthHeaders)
            assertNull(tokenStore.read())
        } finally {
            server.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun ktorProjectApiSurfacesBackendErrorMessage() = runTest {
        val seenAuthHeaders = mutableListOf<String?>()
        val server = startTestHttpServer(seenAuthHeaders) { _, _ ->
            403 to """{"error":"Username contains unsupported characters"}"""
        }
        try {
            val api = KtorProjectApi(
                baseUrl = "http://127.0.0.1:${server.localPort}",
                tokenStore = InMemoryAuthTokenStore(StoredAuthTokens("valid-token"))
            )

            val error = assertFailsWith<ApiException> {
                api.register("bad.user", "Bad User")
            }
            assertEquals(403, error.statusCode)
            assertEquals("Username contains unsupported characters", error.message)
        } finally {
            server.close()
        }
    }

    @Test
    fun isLocalNetworkUrlDetectsPrivateAndPublicHosts() {
        assertTrue(isLocalNetworkUrl("http://192.168.100.13:8081"))
        assertTrue(isLocalNetworkUrl("http://10.0.2.2:8081"))
        assertTrue(isLocalNetworkUrl("http://172.16.0.10:8081"))
        assertTrue(isLocalNetworkUrl("http://127.0.0.1:8081"))
        assertTrue(isLocalNetworkUrl("http://localhost:8081"))
        assertTrue(isLocalNetworkUrl("http://my-mac.local:8081"))
        assertFalse(isLocalNetworkUrl("https://api.xently.co.ke"))
        assertFalse(isLocalNetworkUrl("https://172.32.0.1/api"))
    }

    private fun startTestHttpServer(
        seenAuthHeaders: MutableList<String?>,
        handler: (callIndex: Int, authHeader: String?) -> Pair<Int, String>
    ): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            var index = 0
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { client ->
                    val reader = client.getInputStream().bufferedReader()
                    reader.readLine() // request line
                    var authHeader: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0 && line.substring(0, colon).equals("Authorization", ignoreCase = true)) {
                            authHeader = line.substring(colon + 1).trim()
                        }
                    }
                    seenAuthHeaders += authHeader
                    val (status, body) = handler(index++, authHeader)
                    val statusText = if (status == 200) "OK" else "Unauthorized"
                    val responseBytes = body.toByteArray()
                    val header = "HTTP/1.1 $status $statusText\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${responseBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    val out = client.getOutputStream()
                    out.write(header.toByteArray())
                    out.write(responseBytes)
                    out.flush()
                }
            }
        }
        return server
    }
}

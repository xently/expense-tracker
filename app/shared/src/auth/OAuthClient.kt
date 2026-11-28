package co.ke.xently.expense.tracker.auth

import co.ke.xently.expense.tracker.data.AuthTokenStore
import co.ke.xently.expense.tracker.data.createAuthTokenStore
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

data class OAuthConfig(
    val issuer: String = "https://oauth2.xently.co.ke/realms/xently",
    val clientId: String = "expense-tracker",
    val scopes: List<String> = listOf("openid", "email", "profile")
)

data class OidcUserProfile(
    val username: String? = null,
    val displayName: String? = null,
    val email: String? = null
)

sealed interface OAuthSessionState {
    data object SignedOut : OAuthSessionState
    data object SigningIn : OAuthSessionState
    data class SignedIn(val accessToken: String) : OAuthSessionState
    data class Error(val message: String) : OAuthSessionState
}

interface OAuthClient {
    val sessionState: StateFlow<OAuthSessionState>
    suspend fun restoreSession(): String?
    suspend fun signIn(): Result<String>
    suspend fun getFreshAccessToken(): String?
    suspend fun currentUserProfile(): OidcUserProfile? = null
    suspend fun signOut()
}

internal fun parseOidcUserProfileFromIdToken(idToken: String?): OidcUserProfile? {
    val token = idToken?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val parts = token.split('.')
    if (parts.size < 2) return null
    return runCatching {
        val payloadBytes = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
            .decode(parts[1])
        val payload = Json.parseToJsonElement(payloadBytes.decodeToString()).jsonObject
        val preferredUsername = payload["preferred_username"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
        val email = payload["email"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
        val fullName = payload["name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
        val givenName = payload["given_name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
        val familyName = payload["family_name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
        val combinedName = listOfNotNull(givenName, familyName).joinToString(" ").trim()
            .takeIf { it.isNotEmpty() }
        val displayName = fullName ?: combinedName ?: preferredUsername
        val username = preferredUsername ?: email?.substringBefore('@')?.takeIf { it.isNotBlank() }
        if (username == null && displayName == null && email == null) {
            null
        } else {
            OidcUserProfile(username = username, displayName = displayName, email = email)
        }
    }.getOrNull()
}

expect fun createOAuthClient(
    config: OAuthConfig = OAuthConfig(),
    tokenStore: AuthTokenStore = createAuthTokenStore(),
): OAuthClient

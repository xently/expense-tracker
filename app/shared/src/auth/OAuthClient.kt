package co.ke.xently.expense.tracker.auth

import co.ke.xently.expense.tracker.data.AuthTokenStore
import co.ke.xently.expense.tracker.data.createAuthTokenStore
import kotlinx.coroutines.flow.StateFlow

data class OAuthConfig(
    val issuer: String = "https://oauth2.xently.co.ke/realms/xently",
    val clientId: String = "expense-tracker",
    val scopes: List<String> = listOf("openid", "email", "profile")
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
    suspend fun signOut()
}

expect fun createOAuthClient(
    config: OAuthConfig = OAuthConfig(),
    tokenStore: AuthTokenStore = createAuthTokenStore(),
): OAuthClient

package co.ke.xently.expense.tracker.auth

import co.ke.xently.expense.tracker.data.AuthTokenStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val IOS_REDIRECT_URI = "co.ke.xently.expense.tracker://oauth2redirect"

interface IosOAuthProvider {
    fun restoreSession(callback: (accessToken: String?, refreshToken: String?, error: String?) -> Unit)
    fun signIn(
        issuer: String,
        clientId: String,
        redirectUri: String,
        scopes: List<String>,
        callback: (accessToken: String?, refreshToken: String?, error: String?) -> Unit
    )

    fun getFreshAccessToken(callback: (accessToken: String?, refreshToken: String?, error: String?) -> Unit)
    fun signOut(callback: () -> Unit)
}

private object IosAppAuthHost {
    var provider: IosOAuthProvider? = null
}

fun registerIosOAuthProvider(provider: IosOAuthProvider) {
    IosAppAuthHost.provider = provider
}

actual fun createOAuthClient(
    config: OAuthConfig,
    tokenStore: AuthTokenStore
): OAuthClient = IosAppAuthClient(config, tokenStore)

private class IosAppAuthClient(
    private val config: OAuthConfig,
    private val tokenStore: AuthTokenStore
) : OAuthClient {
    override val sessionState: StateFlow<OAuthSessionState>
        field = MutableStateFlow<OAuthSessionState>(OAuthSessionState.SignedOut)

    override suspend fun restoreSession(): String? {
        val provider = IosAppAuthHost.provider ?: return tokenStore.read()?.accessToken?.also {
            sessionState.value = OAuthSessionState.SignedIn(it)
        }
        val tokens = suspendCancellableCoroutine<Pair<String?, String?>> { cont ->
            provider.restoreSession { accessToken, refreshToken, _ ->
                cont.resume(accessToken?.takeIf { it.isNotBlank() } to refreshToken?.takeIf { it.isNotBlank() })
            }
        }
        val token = tokens.first
        if (token != null) {
            tokenStore.save(token, tokens.second)
            sessionState.value = OAuthSessionState.SignedIn(token)
        } else {
            tokenStore.clear()
            sessionState.value = OAuthSessionState.SignedOut
        }
        return token
    }

    override suspend fun signIn(): Result<String> {
        val provider = IosAppAuthHost.provider
            ?: return Result.failure(
                IllegalStateException("AppAuth-iOS provider is not registered")
            )
        sessionState.value = OAuthSessionState.SigningIn
        val outcome = suspendCancellableCoroutine<Triple<String?, String?, String?>> { cont ->
            provider.signIn(
                issuer = config.issuer,
                clientId = config.clientId,
                redirectUri = IOS_REDIRECT_URI,
                scopes = config.scopes
            ) { accessToken, refreshToken, error ->
                cont.resume(Triple(accessToken, refreshToken, error))
            }
        }
        val accessToken = outcome.first?.takeIf { it.isNotBlank() }
        return if (accessToken != null) {
            tokenStore.save(accessToken, outcome.second)
            sessionState.value = OAuthSessionState.SignedIn(accessToken)
            Result.success(accessToken)
        } else {
            val message = outcome.third ?: "OAuth2 sign-in failed"
            sessionState.value = OAuthSessionState.Error(message)
            Result.failure(IllegalStateException(message))
        }
    }

    override suspend fun getFreshAccessToken(): String? {
        val provider = IosAppAuthHost.provider ?: return null
        val tokens = suspendCancellableCoroutine<Pair<String?, String?>> { cont ->
            provider.getFreshAccessToken { accessToken, refreshToken, _ ->
                cont.resume(accessToken?.takeIf { it.isNotBlank() } to refreshToken?.takeIf { it.isNotBlank() })
            }
        }
        val token = tokens.first
        if (token != null) {
            tokenStore.save(token, tokens.second)
            sessionState.value = OAuthSessionState.SignedIn(token)
        } else {
            tokenStore.clear()
            sessionState.value = OAuthSessionState.SignedOut
        }
        return token
    }

    override suspend fun signOut() {
        tokenStore.clear()
        sessionState.value = OAuthSessionState.SignedOut
        val provider = IosAppAuthHost.provider ?: return
        suspendCancellableCoroutine { cont ->
            provider.signOut {
                if (cont.isActive) cont.resume(Unit)
            }
        }
    }
}

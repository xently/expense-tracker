package co.ke.xently.expense.tracker.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val IOS_REDIRECT_URI = "co.ke.xently.expense.tracker://oauth2redirect"

interface IosOAuthProvider {
    fun restoreSession(callback: (accessToken: String?, error: String?) -> Unit)
    fun signIn(
        issuer: String,
        clientId: String,
        redirectUri: String,
        scopes: List<String>,
        callback: (accessToken: String?, error: String?) -> Unit
    )

    fun getFreshAccessToken(callback: (accessToken: String?, error: String?) -> Unit)
    fun signOut()
}

private object IosAppAuthHost {
    var provider: IosOAuthProvider? = null
}

fun registerIosOAuthProvider(provider: IosOAuthProvider) {
    IosAppAuthHost.provider = provider
}

actual fun createOAuthClient(config: OAuthConfig): OAuthClient = IosAppAuthClient(config)

private class IosAppAuthClient(
    private val config: OAuthConfig
) : OAuthClient {
    private val _sessionState = MutableStateFlow<OAuthSessionState>(OAuthSessionState.SignedOut)
    override val sessionState: StateFlow<OAuthSessionState> = _sessionState.asStateFlow()

    override suspend fun restoreSession(): String? {
        val provider = IosAppAuthHost.provider ?: return null
        val token = suspendCancellableCoroutine<String?> { cont ->
            provider.restoreSession { accessToken, _ ->
                cont.resume(accessToken?.takeIf { it.isNotBlank() })
            }
        }
        _sessionState.value = if (token != null) {
            OAuthSessionState.SignedIn(token)
        } else {
            OAuthSessionState.SignedOut
        }
        return token
    }

    override suspend fun signIn(): Result<String> {
        val provider = IosAppAuthHost.provider
            ?: return Result.failure(
                IllegalStateException("AppAuth-iOS provider is not registered")
            )
        _sessionState.value = OAuthSessionState.SigningIn
        return suspendCancellableCoroutine { cont ->
            provider.signIn(
                issuer = config.issuer,
                clientId = config.clientId,
                redirectUri = IOS_REDIRECT_URI,
                scopes = config.scopes
            ) { accessToken, error ->
                if (!accessToken.isNullOrBlank()) {
                    _sessionState.value = OAuthSessionState.SignedIn(accessToken)
                    cont.resume(Result.success(accessToken))
                } else {
                    val message = error ?: "OAuth2 sign-in failed"
                    _sessionState.value = OAuthSessionState.Error(message)
                    cont.resume(Result.failure(IllegalStateException(message)))
                }
            }
        }
    }

    override suspend fun getFreshAccessToken(): String? {
        val provider = IosAppAuthHost.provider ?: return null
        return suspendCancellableCoroutine { cont ->
            provider.getFreshAccessToken { accessToken, _ ->
                cont.resume(accessToken?.takeIf { it.isNotBlank() })
            }
        }
    }

    override suspend fun signOut() {
        IosAppAuthHost.provider?.signOut()
        _sessionState.value = OAuthSessionState.SignedOut
    }
}

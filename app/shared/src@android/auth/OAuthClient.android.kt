package co.ke.xently.expense.tracker.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import kotlin.coroutines.resume
import androidx.core.content.edit
import androidx.core.net.toUri

private const val AUTH_PREFS = "xently_oauth_prefs"
private const val AUTH_STATE_KEY = "auth_state_json"
private const val ANDROID_REDIRECT_URI = "co.ke.xently.expense.tracker://oauth2redirect"

private object AndroidAppAuthHost {
    private var appContext: Context? = null
    private var authService: AuthorizationService? = null
    private var authLauncher: ActivityResultLauncher<Intent>? = null
    private var pendingAuthResult: CompletableDeferred<ActivityResult>? = null

    fun initialize(activity: ComponentActivity) {
        val context = activity.applicationContext
        if (appContext == null) {
            appContext = context
            authService = AuthorizationService(context)
        }
        authLauncher = activity.registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            pendingAuthResult?.complete(result)
            pendingAuthResult = null
        }
    }

    fun requireContext(): Context =
        requireNotNull(appContext) { "Call initializeAndroidOAuth(activity) in MainActivity.onCreate" }

    fun requireService(): AuthorizationService =
        requireNotNull(authService) { "Call initializeAndroidOAuth(activity) in MainActivity.onCreate" }

    suspend fun launchAuthorization(intent: Intent): ActivityResult {
        val launcher = requireNotNull(authLauncher) {
            "OAuth activity launcher is not registered"
        }
        pendingAuthResult?.cancel()
        val deferred = CompletableDeferred<ActivityResult>()
        pendingAuthResult = deferred
        launcher.launch(intent)
        return deferred.await()
    }
}

fun initializeAndroidOAuth(activity: ComponentActivity) {
    AndroidAppAuthHost.initialize(activity)
}

actual fun createOAuthClient(config: OAuthConfig): OAuthClient = AndroidAppAuthClient(config)

private class AndroidAppAuthClient(
    private val config: OAuthConfig
) : OAuthClient {
    private val _sessionState = MutableStateFlow<OAuthSessionState>(OAuthSessionState.SignedOut)
    override val sessionState: StateFlow<OAuthSessionState> = _sessionState.asStateFlow()

    private fun readAuthState(): AuthState {
        val prefs = AndroidAppAuthHost.requireContext()
            .getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(AUTH_STATE_KEY, null) ?: return AuthState()
        return runCatching { AuthState.jsonDeserialize(raw) }.getOrElse { AuthState() }
    }

    private fun writeAuthState(authState: AuthState?) {
        val prefs = AndroidAppAuthHost.requireContext()
            .getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        prefs.edit {
            if (authState == null) remove(AUTH_STATE_KEY)
            else putString(AUTH_STATE_KEY, authState.jsonSerializeString())
        }
    }

    override suspend fun restoreSession(): String? {
        val authState = readAuthState()
        if (!authState.isAuthorized) {
            _sessionState.value = OAuthSessionState.SignedOut
            return null
        }
        val token = refreshWithAuthState(authState)
        _sessionState.value = if (token != null) {
            OAuthSessionState.SignedIn(token)
        } else {
            OAuthSessionState.SignedOut
        }
        return token
    }

    override suspend fun signIn(): Result<String> {
        _sessionState.value = OAuthSessionState.SigningIn
        return runCatching {
            val serviceConfig = fetchServiceConfig()
            val request = AuthorizationRequest.Builder(
                serviceConfig,
                config.clientId,
                ResponseTypeValues.CODE,
                ANDROID_REDIRECT_URI.toUri()
            ).setScopes(config.scopes)
                .build()

            val authService = AndroidAppAuthHost.requireService()
            val authIntent = authService.getAuthorizationRequestIntent(request)
            val result = AndroidAppAuthHost.launchAuthorization(authIntent)
            val data = result.data
                ?: throw IllegalStateException("Authorization was cancelled")

            val response = AuthorizationResponse.fromIntent(data)
            val exception = AuthorizationException.fromIntent(data)
            val authState = AuthState(response, exception)
            if (response == null) {
                writeAuthState(null)
                throw (exception ?: IllegalStateException("Authorization failed"))
            }

            val tokenResponse = suspendCancellableCoroutine { cont ->
                authService.performTokenRequest(
                    response.createTokenExchangeRequest()
                ) { tokenResp, tokenEx ->
                    authState.update(tokenResp, tokenEx)
                    writeAuthState(authState)
                    if (tokenResp != null) {
                        cont.resume(Result.success(tokenResp))
                    } else {
                        cont.resume(
                            Result.failure(
                                tokenEx ?: IllegalStateException("Token exchange failed")
                            )
                        )
                    }
                }
            }.getOrThrow()

            val accessToken = tokenResponse.accessToken
                ?: throw IllegalStateException("Missing access token in token response")
            _sessionState.value = OAuthSessionState.SignedIn(accessToken)
            accessToken
        }.onFailure { error ->
            _sessionState.value = OAuthSessionState.Error(error.message ?: "Sign-in failed")
        }
    }

    override suspend fun getFreshAccessToken(): String? {
        val authState = readAuthState()
        if (!authState.isAuthorized) return null
        return refreshWithAuthState(authState)
    }

    override suspend fun signOut() {
        writeAuthState(null)
        _sessionState.value = OAuthSessionState.SignedOut
    }

    private suspend fun fetchServiceConfig(): AuthorizationServiceConfiguration =
        suspendCancellableCoroutine { cont ->
            AuthorizationServiceConfiguration.fetchFromIssuer(
                config.issuer.toUri()
            ) { serviceConfig, ex ->
                if (serviceConfig != null) {
                    cont.resume(Result.success(serviceConfig))
                } else {
                    cont.resume(
                        Result.failure(
                            ex ?: IllegalStateException("Failed to fetch OIDC configuration")
                        )
                    )
                }
            }
        }.getOrThrow()

    private suspend fun refreshWithAuthState(authState: AuthState): String? {
        val authService = AndroidAppAuthHost.requireService()
        return suspendCancellableCoroutine { cont ->
            authState.performActionWithFreshTokens(authService) { accessToken, _, ex ->
                writeAuthState(authState)
                if (ex == null && !accessToken.isNullOrBlank()) {
                    cont.resume(accessToken)
                } else {
                    cont.resume(null)
                }
            }
        }
    }
}

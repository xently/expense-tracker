package co.ke.xently.expense.tracker.auth

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import co.ke.xently.expense.tracker.data.AuthTokenStore
import co.ke.xently.expense.tracker.data.requireAndroidPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import kotlin.coroutines.resume

private val AUTH_STATE_KEY = stringPreferencesKey("auth.appauth_state_json")
private const val ANDROID_REDIRECT_URI = "co.ke.xently.expense.tracker://oauth2redirect"

private object AndroidAppAuthHost {
    private var authService: AuthorizationService? = null
    private var authLauncher: ActivityResultLauncher<Intent>? = null
    private var registeredActivity: ComponentActivity? = null
    private var pendingAuthResult: CompletableDeferred<ActivityResult>? = null

    fun initialize(application: Application) {
        val context = application.applicationContext
        authService = AuthorizationService(context)
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    if (activity is ComponentActivity && !activity.javaClass.name.startsWith("net.openid.appauth.")) {
                        registeredActivity = activity
                        authLauncher = activity.registerForActivityResult(
                            ActivityResultContracts.StartActivityForResult()
                        ) { result ->
                            pendingAuthResult?.complete(result)
                            pendingAuthResult = null
                        }
                    }
                }

                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) {
                    if (registeredActivity === activity) {
                        registeredActivity = null
                        authLauncher = null
                    }
                }
            }
        )
    }

    fun requireService(): AuthorizationService =
        requireNotNull(authService) { "Call initializeAndroidOAuth(application) in Application.onCreate" }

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

fun initializeAndroidOAuth(application: Application) {
    AndroidAppAuthHost.initialize(application)
}

actual fun createOAuthClient(
    config: OAuthConfig,
    tokenStore: AuthTokenStore
): OAuthClient = AndroidAppAuthClient(config, tokenStore)

private class AndroidAppAuthClient(
    private val config: OAuthConfig,
    private val tokenStore: AuthTokenStore
) : OAuthClient {
    private val _sessionState = MutableStateFlow<OAuthSessionState>(OAuthSessionState.SignedOut)
    override val sessionState: StateFlow<OAuthSessionState> = _sessionState.asStateFlow()

    private suspend fun readAuthState(): AuthState {
        val raw = requireAndroidPreferences().data.first()[AUTH_STATE_KEY] ?: return AuthState()
        return runCatching { AuthState.jsonDeserialize(raw) }.getOrElse { AuthState() }
    }

    private suspend fun writeAuthState(authState: AuthState?) {
        requireAndroidPreferences().edit { prefs ->
            if (authState == null) prefs.remove(AUTH_STATE_KEY)
            else prefs[AUTH_STATE_KEY] = authState.jsonSerializeString()
        }
    }

    override suspend fun restoreSession(): String? {
        val authState = readAuthState()
        if (!authState.isAuthorized) {
            val storedToken = tokenStore.read()?.accessToken
            _sessionState.value = if (storedToken != null) {
                OAuthSessionState.SignedIn(storedToken)
            } else {
                OAuthSessionState.SignedOut
            }
            return storedToken
        }
        val token = refreshWithAuthState(authState, forceRefresh = false)
        if (token != null) {
            tokenStore.save(token, authState.refreshToken)
            _sessionState.value = OAuthSessionState.SignedIn(token)
        } else {
            tokenStore.clear()
            _sessionState.value = OAuthSessionState.SignedOut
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

            val tokenResponseResult = suspendCancellableCoroutine { cont ->
                authService.performTokenRequest(
                    response.createTokenExchangeRequest()
                ) { tokenResp, tokenEx ->
                    authState.update(tokenResp, tokenEx)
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
            }
            writeAuthState(authState)
            val tokenResponse = tokenResponseResult.getOrThrow()

            val accessToken = tokenResponse.accessToken
                ?: throw IllegalStateException("Missing access token in token response")
            tokenStore.save(accessToken, tokenResponse.refreshToken ?: authState.refreshToken)
            _sessionState.value = OAuthSessionState.SignedIn(accessToken)
            accessToken
        }.onFailure { error ->
            _sessionState.value = OAuthSessionState.Error(error.message ?: "Sign-in failed")
        }
    }

    override suspend fun getFreshAccessToken(): String? {
        val authState = readAuthState()
        if (!authState.isAuthorized) {
            tokenStore.clear()
            _sessionState.value = OAuthSessionState.SignedOut
            return null
        }
        val token = refreshWithAuthState(authState, forceRefresh = true)
        if (token != null) {
            tokenStore.save(token, authState.refreshToken)
            _sessionState.value = OAuthSessionState.SignedIn(token)
        } else {
            tokenStore.clear()
            _sessionState.value = OAuthSessionState.SignedOut
        }
        return token
    }

    override suspend fun signOut() {
        writeAuthState(null)
        tokenStore.clear()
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

    private suspend fun refreshWithAuthState(
        authState: AuthState,
        forceRefresh: Boolean
    ): String? {
        val authService = AndroidAppAuthHost.requireService()
        if (forceRefresh) {
            if (authState.refreshToken.isNullOrBlank()) return null
            authState.needsTokenRefresh = true
        }
        val token = suspendCancellableCoroutine { cont ->
            authState.performActionWithFreshTokens(authService) { accessToken, _, ex ->
                if (ex == null && !accessToken.isNullOrBlank()) {
                    cont.resume(accessToken)
                } else {
                    cont.resume(null)
                }
            }
        }
        writeAuthState(authState)
        return token
    }
}

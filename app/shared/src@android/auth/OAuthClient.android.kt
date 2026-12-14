package co.ke.xently.expense.tracker.auth

import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.core.net.toUri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import co.ke.xently.expense.tracker.data.AuthTokenStore
import co.ke.xently.expense.tracker.data.requireAndroidPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.EndSessionRequest
import net.openid.appauth.ResponseTypeValues
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import kotlin.coroutines.resume

private val AUTH_STATE_KEY = stringPreferencesKey("auth.appauth_state_json")
private const val ANDROID_REDIRECT_URI = "co.ke.xently.expense.tracker://oauth2redirect"

class AndroidOAuthLauncher {
    private var launcher: ActivityResultLauncher<Intent>? = null
    private var pendingAuthResult: CompletableDeferred<ActivityResult>? = null

    fun register(launcher: ActivityResultLauncher<Intent>) {
        this.launcher = launcher
    }

    fun unregister(launcher: ActivityResultLauncher<Intent>) {
        if (this.launcher === launcher) {
            this.launcher = null
        }
    }

    fun onActivityResult(result: ActivityResult) {
        pendingAuthResult?.complete(result)
        pendingAuthResult = null
    }

    suspend fun launchAuthorization(intent: Intent): ActivityResult {
        val currentLauncher = requireNotNull(launcher) {
            "OAuth activity launcher is not registered"
        }
        pendingAuthResult?.cancel()
        val deferred = CompletableDeferred<ActivityResult>()
        pendingAuthResult = deferred
        currentLauncher.launch(intent)
        return deferred.await()
    }
}

fun androidOAuthModule(context: Context): Module = module {
    val appContext = context.applicationContext
    single { AuthorizationService(appContext) }
    single { AndroidOAuthLauncher() }
}

actual fun createOAuthClient(
    config: OAuthConfig,
    tokenStore: AuthTokenStore
): OAuthClient {
    val koin = KoinPlatformTools.defaultContext().get()
    return AndroidAppAuthClient(
        config = config,
        tokenStore = tokenStore,
        authService = koin.get(),
        authLauncher = koin.get()
    )
}

private class AndroidAppAuthClient(
    private val config: OAuthConfig,
    private val tokenStore: AuthTokenStore,
    private val authService: AuthorizationService,
    private val authLauncher: AndroidOAuthLauncher
) : OAuthClient {
    override val sessionState: StateFlow<OAuthSessionState>
        field = MutableStateFlow<OAuthSessionState>(OAuthSessionState.SignedOut)

    private suspend fun readAuthState(): AuthState {
        val raw = requireAndroidPreferences().data.first()[AUTH_STATE_KEY] ?: return AuthState()
        return runCatching { AuthState.jsonDeserialize(raw) }.getOrElse { AuthState() }
    }

    private suspend fun writeAuthState(authState: AuthState?) {
        requireAndroidPreferences().edit { prefs ->
            if (authState == null) {
                if (AUTH_STATE_KEY in prefs) prefs.remove(AUTH_STATE_KEY)
            } else {
                prefs[AUTH_STATE_KEY] = authState.jsonSerializeString()
            }
        }
    }

    override suspend fun restoreSession(): String? {
        val authState = readAuthState()
        if (!authState.isAuthorized) {
            val storedToken = tokenStore.read()?.accessToken
            sessionState.value = if (storedToken != null) {
                OAuthSessionState.SignedIn(storedToken)
            } else {
                OAuthSessionState.SignedOut
            }
            return storedToken
        }
        val token = refreshWithAuthState(authState, forceRefresh = false)
        if (token != null) {
            tokenStore.save(token, authState.refreshToken)
            sessionState.value = OAuthSessionState.SignedIn(token)
        } else {
            tokenStore.clear()
            sessionState.value = OAuthSessionState.SignedOut
        }
        return token
    }

    override suspend fun signIn(): Result<String> {
        sessionState.value = OAuthSessionState.SigningIn
        return runCatching {
            val serviceConfig = fetchServiceConfig()
            val request = AuthorizationRequest.Builder(
                serviceConfig,
                config.clientId,
                ResponseTypeValues.CODE,
                ANDROID_REDIRECT_URI.toUri()
            ).setScopes(config.scopes)
                .build()

            val authIntent = authService.getAuthorizationRequestIntent(request)
            val result = authLauncher.launchAuthorization(authIntent)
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
            sessionState.value = OAuthSessionState.SignedIn(accessToken)
            accessToken
        }.onFailure { error ->
            sessionState.value = OAuthSessionState.Error(error.message ?: "Sign-in failed")
        }
    }

    override suspend fun getFreshAccessToken(): String? {
        val authState = readAuthState()
        if (!authState.isAuthorized) {
            tokenStore.clear()
            sessionState.value = OAuthSessionState.SignedOut
            return null
        }
        val token = refreshWithAuthState(authState, forceRefresh = true)
        if (token != null) {
            tokenStore.save(token, authState.refreshToken)
            sessionState.value = OAuthSessionState.SignedIn(token)
        } else {
            tokenStore.clear()
            sessionState.value = OAuthSessionState.SignedOut
        }
        return token
    }

    override suspend fun currentUserProfile(): OidcUserProfile? {
        val authState = readAuthState()
        return parseOidcUserProfileFromIdToken(authState.idToken)
    }

    override suspend fun signOut() {
        val authState = readAuthState()
        val idToken = authState.idToken
        val serviceConfig = authState.authorizationServiceConfiguration
            ?: runCatching { fetchServiceConfig() }.getOrNull()
        writeAuthState(null)
        tokenStore.clear()
        sessionState.value = OAuthSessionState.SignedOut
        if (serviceConfig?.endSessionEndpoint != null) {
            try {
                val endSessionRequest = EndSessionRequest.Builder(serviceConfig)
                    .setIdTokenHint(idToken)
                    .setPostLogoutRedirectUri(ANDROID_REDIRECT_URI.toUri())
                    .build()
                val intent = authService.getEndSessionRequestIntent(endSessionRequest)
                authLauncher.launchAuthorization(intent)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Local session is already cleared; ignore end-session browser errors.
            }
        }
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

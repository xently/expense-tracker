package co.ke.xently.expense.tracker.auth

import co.ke.xently.expense.tracker.data.AuthTokenStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val ISSUER_STORAGE_KEY = "xently_appauth_issuer"
private const val CLIENT_ID_STORAGE_KEY = "xently_appauth_client_id"
private const val ID_TOKEN_STORAGE_KEY = "xently_appauth_id_token"

@JsFun("() => window.location.origin + window.location.pathname")
private external fun currentRedirectUri(): String

@JsFun("(key) => window.localStorage.getItem(key)")
private external fun getLocalStorageItem(key: String): String?

@JsFun("(key, value) => window.localStorage.setItem(key, value)")
private external fun setLocalStorageItem(key: String, value: String)

@JsFun("(key) => window.localStorage.removeItem(key)")
private external fun removeLocalStorageItem(key: String)

@JsFun("() => ((window.location.search.includes('code=') || window.location.search.includes('error=')) && window.location.search.includes('state=')) || ((window.location.hash.includes('code=') || window.location.hash.includes('error=')) && window.location.hash.includes('state='))")
private external fun hasAuthorizationCodeCallback(): Boolean

@JsFun(
    // language=JS
    """(issuer, clientId, redirectUri, scope, onError) => {
        let settled = false;
        const fail = (err) => {
            if (settled) return;
            settled = true;
            const message = err && err.message ? err.message : String(err || 'Failed to redirect to authorization server');
            onError(message);
        };
        const waitForAppAuth = (attemptsLeft) => {
            const AppAuth = window.AppAuth;
            if (AppAuth) {
                try {
                    const requestor = new AppAuth.FetchRequestor();
                    AppAuth.AuthorizationServiceConfiguration.fetchFromIssuer(issuer, requestor)
                        .then(config => {
                            let redirected = false;
                            const baseStorage = new AppAuth.LocalStorageBackend();
                            const safeStorage = {
                                getItem: (name) => baseStorage.getItem(name).catch(err => { fail(err); throw err; }),
                                setItem: (name, value) => baseStorage.setItem(name, value).catch(err => { fail(err); throw err; }),
                                removeItem: (name) => baseStorage.removeItem(name).catch(err => { fail(err); throw err; }),
                                clear: () => baseStorage.clear().catch(err => { fail(err); throw err; })
                            };
                            const locationLike = {
                                origin: window.location.origin,
                                pathname: window.location.pathname,
                                assign: (url) => {
                                    redirected = true;
                                    settled = true;
                                    window.location.assign(url);
                                }
                            };
                            const handler = new AppAuth.RedirectRequestHandler(
                                safeStorage,
                                new AppAuth.BasicQueryStringUtils(),
                                locationLike
                            );
                            const request = new AppAuth.AuthorizationRequest({
                                client_id: clientId,
                                redirect_uri: redirectUri,
                                scope: scope,
                                response_type: AppAuth.AuthorizationRequest.RESPONSE_TYPE_CODE,
                                state: undefined,
                                extras: undefined
                            });
                            handler.performAuthorizationRequest(config, request);
                            setTimeout(() => {
                                if (!redirected && !settled) {
                                    fail('Authorization redirect did not start');
                                }
                            }, 5000);
                        })
                        .catch(err => fail(err));
                } catch (err) {
                    fail(err);
                }
            } else if (attemptsLeft > 0) {
                setTimeout(() => waitForAppAuth(attemptsLeft - 1), 50);
            } else {
                fail('AppAuth-JS (@openid/appauth) is not loaded');
            }
        };
        waitForAppAuth(100);
    }"""
)
private external fun jsPerformAppAuthRedirect(
    issuer: String,
    clientId: String,
    redirectUri: String,
    scope: String,
    onError: (String) -> Unit
)

@JsFun(
    // language=JS
    """(issuer, clientId, redirectUri, onResult) => {
        let settled = false;
        const finish = (access, refresh, error) => {
            if (settled) return;
            settled = true;
            onResult(access, refresh, error);
        };
        const run = (AppAuth) => {
            const requestor = new AppAuth.FetchRequestor();
            const queryUtils = new AppAuth.BasicQueryStringUtils();
            const baseParse = queryUtils.parse.bind(queryUtils);
            queryUtils.parse = (input, useHash) => {
                if (useHash && (!input.hash || input.hash.length <= 1) && input.search) {
                    return baseParse(input, false);
                }
                return baseParse(input, useHash);
            };
            const handler = new AppAuth.RedirectRequestHandler(
                new AppAuth.LocalStorageBackend(),
                queryUtils,
                window.location
            );
            const notifier = new AppAuth.AuthorizationNotifier();
            let authorizationDelivered = false;
            handler.setAuthorizationNotifier(notifier);
            notifier.setAuthorizationListener((request, response, error) => {
                authorizationDelivered = true;
                if (error || !response) {
                    window.history.replaceState({}, document.title, window.location.pathname);
                    finish(null, null, error ? (error.errorDescription || error.error) : 'Authorization failed');
                    return;
                }
                AppAuth.AuthorizationServiceConfiguration.fetchFromIssuer(issuer, requestor)
                    .then(config => {
                        const tokenHandler = new AppAuth.BaseTokenRequestHandler(requestor);
                        const extras = request.internal && request.internal.code_verifier
                            ? { code_verifier: request.internal.code_verifier }
                            : undefined;
                        const tokenRequest = new AppAuth.TokenRequest({
                            client_id: clientId,
                            redirect_uri: redirectUri,
                            grant_type: AppAuth.GRANT_TYPE_AUTHORIZATION_CODE,
                            code: response.code,
                            refresh_token: undefined,
                            extras: extras
                        });
                        return tokenHandler.performTokenRequest(config, tokenRequest);
                    })
                    .then(tokenResponse => {
                        window.history.replaceState({}, document.title, window.location.pathname);
                        if (tokenResponse.idToken) {
                            window.localStorage.setItem('xently_appauth_id_token', tokenResponse.idToken);
                        }
                        finish(tokenResponse.accessToken || null, tokenResponse.refreshToken || null, null);
                    })
                    .catch(err => {
                        window.history.replaceState({}, document.title, window.location.pathname);
                        finish(null, null, err && err.message ? err.message : String(err));
                    });
            });
            handler.completeAuthorizationRequestIfPossible()
                .then(() => {
                    if (!authorizationDelivered) {
                        window.history.replaceState({}, document.title, window.location.pathname);
                        finish(null, null, 'Authorization state mismatch or expired login session');
                    }
                })
                .catch(err => {
                    window.history.replaceState({}, document.title, window.location.pathname);
                    finish(null, null, err && err.message ? err.message : String(err));
                });
        };
        const waitForAppAuth = (attemptsLeft) => {
            if (window.AppAuth) {
                run(window.AppAuth);
            } else if (attemptsLeft > 0) {
                setTimeout(() => waitForAppAuth(attemptsLeft - 1), 50);
            } else {
                finish(null, null, 'AppAuth-JS (@openid/appauth) is not loaded');
            }
        };
        waitForAppAuth(100);
    }"""
)
private external fun jsCompleteAppAuthRedirect(
    issuer: String,
    clientId: String,
    redirectUri: String,
    onResult: (accessToken: String?, refreshToken: String?, error: String?) -> Unit
)

@JsFun(
    // language=JS
    """(issuer, clientId, redirectUri, refreshToken, onResult) => {
        const AppAuth = window.AppAuth;
        if (!AppAuth) {
            onResult(null, null, 'AppAuth-JS (@openid/appauth) is not loaded');
            return;
        }
        const requestor = new AppAuth.FetchRequestor();
        AppAuth.AuthorizationServiceConfiguration.fetchFromIssuer(issuer, requestor)
            .then(config => {
                const tokenHandler = new AppAuth.BaseTokenRequestHandler(requestor);
                const tokenRequest = new AppAuth.TokenRequest({
                    client_id: clientId,
                    redirect_uri: redirectUri,
                    grant_type: AppAuth.GRANT_TYPE_REFRESH_TOKEN,
                    code: undefined,
                    refresh_token: refreshToken,
                    extras: undefined
                });
                return tokenHandler.performTokenRequest(config, tokenRequest);
            })
            .then(tokenResponse => {
                onResult(tokenResponse.accessToken || null, tokenResponse.refreshToken || null, null);
            })
            .catch(err => onResult(null, null, err && err.message ? err.message : String(err)));
    }"""
)
private external fun jsRefreshAppAuthToken(
    issuer: String,
    clientId: String,
    redirectUri: String,
    refreshToken: String,
    onResult: (accessToken: String?, refreshToken: String?, error: String?) -> Unit
)

@JsFun(
    // language=JS
    """(issuer, clientId, redirectUri, idToken) => {
        const AppAuth = window.AppAuth;
        if (!AppAuth) {
            return;
        }
        const requestor = new AppAuth.FetchRequestor();
        AppAuth.AuthorizationServiceConfiguration.fetchFromIssuer(issuer, requestor)
            .then(config => {
                if (!config || !config.endSessionEndpoint) {
                    return;
                }
                const params = new URLSearchParams();
                params.set('post_logout_redirect_uri', redirectUri);
                params.set('client_id', clientId);
                if (idToken) {
                    params.set('id_token_hint', idToken);
                }
                window.location.assign(config.endSessionEndpoint + '?' + params.toString());
            })
            .catch(() => {});
    }"""
)
private external fun jsPerformAppAuthSignOut(
    issuer: String,
    clientId: String,
    redirectUri: String,
    idToken: String
)

actual fun createOAuthClient(
    config: OAuthConfig,
    tokenStore: AuthTokenStore
): OAuthClient = WebAppAuthClient(config, tokenStore)

private class WebAppAuthClient(
    private val config: OAuthConfig,
    private val tokenStore: AuthTokenStore
) : OAuthClient {
    override val sessionState: StateFlow<OAuthSessionState>
        field = MutableStateFlow<OAuthSessionState>(OAuthSessionState.SignedOut)

    override suspend fun restoreSession(): String? {
        if (hasAuthorizationCodeCallback()) {
            sessionState.value = OAuthSessionState.SigningIn
            val issuer = getLocalStorageItem(ISSUER_STORAGE_KEY) ?: config.issuer
            val clientId = getLocalStorageItem(CLIENT_ID_STORAGE_KEY) ?: config.clientId
            val completed = suspendCancellableCoroutine<Triple<String?, String?, String?>> { cont ->
                jsCompleteAppAuthRedirect(issuer, clientId, currentRedirectUri()) { access, refresh, error ->
                    cont.resume(
                        Triple(
                            access?.takeIf { it.isNotBlank() },
                            refresh?.takeIf { it.isNotBlank() },
                            error?.takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
            val accessToken = completed.first
            if (accessToken != null) {
                tokenStore.save(accessToken, completed.second)
                sessionState.value = OAuthSessionState.SignedIn(accessToken)
                return accessToken
            }
            val error = completed.third
            if (error != null) {
                sessionState.value = OAuthSessionState.Error(error)
                return null
            }
        }

        val existing = tokenStore.read()?.accessToken?.takeIf { it.isNotBlank() }
        sessionState.value = if (existing != null) {
            OAuthSessionState.SignedIn(existing)
        } else {
            OAuthSessionState.SignedOut
        }
        return existing
    }

    override suspend fun signIn(): Result<String> {
        sessionState.value = OAuthSessionState.SigningIn
        setLocalStorageItem(ISSUER_STORAGE_KEY, config.issuer)
        setLocalStorageItem(CLIENT_ID_STORAGE_KEY, config.clientId)
        val scope = config.scopes.joinToString(" ")
        return suspendCancellableCoroutine { cont ->
            jsPerformAppAuthRedirect(
                issuer = config.issuer,
                clientId = config.clientId,
                redirectUri = currentRedirectUri(),
                scope = scope
            ) { error ->
                sessionState.value = OAuthSessionState.Error(error)
                if (cont.isActive) cont.resume(Result.failure(IllegalStateException(error)))
            }
        }
    }

    override suspend fun getFreshAccessToken(): String? {
        val refreshToken = tokenStore.read()?.refreshToken?.takeIf { it.isNotBlank() }
            ?: run {
                tokenStore.clear()
                sessionState.value = OAuthSessionState.SignedOut
                return null
            }
        val refreshed = suspendCancellableCoroutine { cont ->
            jsRefreshAppAuthToken(
                issuer = config.issuer,
                clientId = config.clientId,
                redirectUri = currentRedirectUri(),
                refreshToken = refreshToken
            ) { access, newRefresh, _ ->
                cont.resume(access?.takeIf { it.isNotBlank() } to newRefresh?.takeIf { it.isNotBlank() })
            }
        }
        val access = refreshed.first
        if (access != null) {
            tokenStore.save(access, refreshed.second)
            sessionState.value = OAuthSessionState.SignedIn(access)
        } else {
            tokenStore.clear()
            sessionState.value = OAuthSessionState.SignedOut
        }
        return access
    }

    override suspend fun currentUserProfile(): OidcUserProfile? =
        parseOidcUserProfileFromIdToken(getLocalStorageItem(ID_TOKEN_STORAGE_KEY))

    override suspend fun signOut() {
        val issuer = getLocalStorageItem(ISSUER_STORAGE_KEY) ?: config.issuer
        val clientId = getLocalStorageItem(CLIENT_ID_STORAGE_KEY) ?: config.clientId
        val idToken = getLocalStorageItem(ID_TOKEN_STORAGE_KEY).orEmpty()
        tokenStore.clear()
        removeLocalStorageItem(ISSUER_STORAGE_KEY)
        removeLocalStorageItem(CLIENT_ID_STORAGE_KEY)
        removeLocalStorageItem(ID_TOKEN_STORAGE_KEY)
        sessionState.value = OAuthSessionState.SignedOut
        jsPerformAppAuthSignOut(
            issuer = issuer,
            clientId = clientId,
            redirectUri = currentRedirectUri(),
            idToken = idToken
        )
    }
}

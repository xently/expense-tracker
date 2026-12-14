package co.ke.xently.expense.tracker.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.okio.WebLocalStorage
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer

private const val DEV_API_URL = "https://dev.api.expense.tracker.xently.co.ke"
private const val PRODUCTION_WEB_HOST = "expense.tracker.xently.co.ke"
private const val PRODUCTION_API_URL = "https://api.expense.tracker.xently.co.ke"

private var preferences: DataStore<Preferences>? = null

@JsFun("() => (typeof window !== 'undefined' && window.location && window.location.hostname) ? window.location.hostname : ''")
private external fun currentHostname(): String

@JsFun(
    "() => (typeof window !== 'undefined' && typeof window.__EXPENSE_TRACKER_API_URL__ === 'string' && window.__EXPENSE_TRACKER_API_URL__.trim().length > 0) " +
        "? window.__EXPENSE_TRACKER_API_URL__ " +
        ": ((typeof window !== 'undefined' && window.localStorage) ? (window.localStorage.getItem('EXPENSE_TRACKER_API_URL') || '') : '')"
)
private external fun configuredServiceUrl(): String

internal fun resolveWebServiceUrl(
    hostname: String,
    configuredUrl: String? = null,
): String {
    val override = configuredUrl?.trim()?.takeIf { it.isNotEmpty() }
    if (override != null) return override.trimEnd('/')
    val normalizedHost = hostname.trim().lowercase()
    return when {
        normalizedHost == PRODUCTION_WEB_HOST -> PRODUCTION_API_URL
        normalizedHost.isEmpty() ||
            normalizedHost == "localhost" ||
            normalizedHost == "127.0.0.1" ||
            normalizedHost == "0.0.0.0" ||
            normalizedHost == "::1" ||
            normalizedHost == "[::1]" -> DEV_API_URL
        else -> "https://api.$normalizedHost"
    }
}

actual fun defaultServiceUrl(): String = resolveWebServiceUrl(
    hostname = currentHostname(),
    configuredUrl = configuredServiceUrl(),
)

actual fun initializeClientStorage(platformContext: Any?) {
    preferences = DataStoreFactory.create(
        storage = WebLocalStorage(
            serializer = PreferencesSerializer,
            name = "project-ledger.preferences"
        )
    )
}

actual fun createWorkspaceCache(): WorkspaceCache =
    DataStoreWorkspaceCache(requireNotNull(preferences) { "Client storage was not initialized" })

actual fun createThemePreferenceStore(): ThemePreferenceStore =
    ThemePreferenceStore(requireNotNull(preferences) { "Client storage was not initialized" })

actual fun createAuthTokenStore(): AuthTokenStore =
    DataStoreAuthTokenStore(requireNotNull(preferences) { "Client storage was not initialized" })

actual fun createSelectedProjectStore(): SelectedProjectStore =
    DataStoreSelectedProjectStore(requireNotNull(preferences) { "Client storage was not initialized" })
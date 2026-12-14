package co.ke.xently.expense.tracker.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import okio.Path.Companion.toPath

private const val DEFAULT_SERVICE_URL = "https://dev.api.expense.tracker.xently.co.ke"
private const val SERVICE_URL_RESOURCE_NAME = "service_url"
private const val LEGACY_DEMO_SERVICE_URL_RESOURCE_NAME = "demo_service_url"

private var appContextRef: Context? = null
private var database: ProjectWorkspaceDatabase? = null
private var preferences: DataStore<Preferences>? = null
private var serviceUrl: String = DEFAULT_SERVICE_URL

actual fun defaultServiceUrl(): String = serviceUrl

internal fun resolveServiceUrl(configuredServiceUrl: String?): String =
    configuredServiceUrl?.trim()?.takeIf { it.isNotEmpty() }?.trimEnd('/') ?: DEFAULT_SERVICE_URL

actual fun initializeClientStorage(platformContext: Any?) {
    if (database != null && preferences != null) return
    val appContext = (platformContext as? Context)?.applicationContext
        ?: error("Android application context is required")
    appContextRef = appContext
    val serviceUrlResourceId = appContext.resources.getIdentifier(
        SERVICE_URL_RESOURCE_NAME,
        "string",
        appContext.packageName
    ).takeIf { it != 0 } ?: appContext.resources.getIdentifier(
        LEGACY_DEMO_SERVICE_URL_RESOURCE_NAME,
        "string",
        appContext.packageName
    )
    serviceUrl = resolveServiceUrl(
        serviceUrlResourceId.takeIf { it != 0 }?.let { appContext.getString(it) }
    )
    database = Room.databaseBuilder<ProjectWorkspaceDatabase>(
        context = appContext,
        name = appContext.getDatabasePath("project-ledger.db").absolutePath
    ).setDriver(BundledSQLiteDriver())
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
    preferences = PreferenceDataStoreFactory.createWithPath(
        produceFile = { appContext.filesDir.resolve("project-ledger.preferences_pb").absolutePath.toPath() }
    )
}

actual fun createWorkspaceCache(): WorkspaceCache =
    RoomWorkspaceCache(requireNotNull(database) { "Client storage was not initialized" }.projectSnapshotDao())

actual fun createThemePreferenceStore(): ThemePreferenceStore =
    ThemePreferenceStore(requireNotNull(preferences) { "Client storage was not initialized" })

actual fun createAuthTokenStore(): AuthTokenStore =
    DataStoreAuthTokenStore(requireNotNull(preferences) { "Client storage was not initialized" })

actual fun createSelectedProjectStore(): SelectedProjectStore =
    DataStoreSelectedProjectStore(requireNotNull(preferences) { "Client storage was not initialized" })

internal fun requireAndroidPreferences(): DataStore<Preferences> =
    requireNotNull(preferences) { "Client storage was not initialized" }

internal fun requireAndroidAppContext(): Context =
    requireNotNull(appContextRef) { "Client storage was not initialized" }
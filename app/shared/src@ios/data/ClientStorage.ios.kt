package co.ke.xently.expense.tracker.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.cinterop.ExperimentalForeignApi
import okio.Path.Companion.toPath
import platform.Foundation.NSBundle
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSUserDomainMask

private const val DEFAULT_SERVICE_URL = "https://dev.api.expense.tracker.xently.co.ke"
private const val SERVICE_URL_CONFIG_KEY = "EXPENSE_TRACKER_API_URL"

private var database: ProjectWorkspaceDatabase? = null
private var preferences: DataStore<Preferences>? = null

internal fun resolveIosServiceUrl(
    envUrl: String?,
    bundleUrl: String? = null,
): String =
    envUrl?.trim()?.takeIf { it.isNotEmpty() }?.trimEnd('/')
        ?: bundleUrl?.trim()?.takeIf { it.isNotEmpty() }?.trimEnd('/')
        ?: DEFAULT_SERVICE_URL

actual fun defaultServiceUrl(): String = resolveIosServiceUrl(
    envUrl = NSProcessInfo.processInfo.environment[SERVICE_URL_CONFIG_KEY] as? String,
    bundleUrl = NSBundle.mainBundle.objectForInfoDictionaryKey(SERVICE_URL_CONFIG_KEY) as? String,
)

@OptIn(ExperimentalForeignApi::class)
actual fun initializeClientStorage(platformContext: Any?) {
    if (database != null && preferences != null) return
    val documentDirectory = NSFileManager.defaultManager.URLForDirectory(
        directory = NSDocumentDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = false,
        error = null
    )
    val directoryPath = requireNotNull(documentDirectory?.path)
    database =
        Room.databaseBuilder<ProjectWorkspaceDatabase>(name = "$directoryPath/project-ledger.db")
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
    preferences = PreferenceDataStoreFactory.createWithPath(
        produceFile = { "$directoryPath/project-ledger.preferences_pb".toPath() }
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
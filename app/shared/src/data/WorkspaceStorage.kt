package co.ke.xently.expense.tracker.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room3.ConstructedBy
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.model.TranchePayment
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

@Serializable
data class CachedProjectMember(
    val membership: co.ke.xently.expense.tracker.model.ProjectMembership,
    val user: ProjectUser
)

@Serializable
data class CachedProjectSnapshot(
    val project: Project,
    val members: List<CachedProjectMember>,
    val expenses: List<Expense>,
    val tranches: List<TranchePayment>
)

@Entity(tableName = "project_snapshots")
data class ProjectSnapshotEntity(
    @PrimaryKey val projectId: Uuid,
    val snapshotJson: String
)

@Dao
interface ProjectSnapshotDao {
    @Query("SELECT * FROM project_snapshots WHERE projectId = :projectId")
    suspend fun get(projectId: Uuid): ProjectSnapshotEntity?

    @Query("SELECT * FROM project_snapshots WHERE projectId = :projectId")
    fun observe(projectId: Uuid): Flow<ProjectSnapshotEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(snapshot: ProjectSnapshotEntity)

    @Query("DELETE FROM project_snapshots WHERE projectId = :projectId")
    suspend fun delete(projectId: Uuid)

    @Query("DELETE FROM project_snapshots")
    suspend fun clearAll()
}

@Database(entities = [ProjectSnapshotEntity::class], version = 2, exportSchema = false)
@ConstructedBy(ProjectWorkspaceDatabaseConstructor::class)
abstract class ProjectWorkspaceDatabase : RoomDatabase() {
    abstract fun projectSnapshotDao(): ProjectSnapshotDao
}

expect object ProjectWorkspaceDatabaseConstructor :
    RoomDatabaseConstructor<ProjectWorkspaceDatabase>

interface WorkspaceCache {
    fun observe(projectId: Uuid): Flow<CachedProjectSnapshot?>
    suspend fun read(projectId: Uuid): CachedProjectSnapshot?
    suspend fun write(snapshot: CachedProjectSnapshot)
    suspend fun clear(projectId: Uuid)
    suspend fun clearAll()
}

class RoomWorkspaceCache(
    private val dao: ProjectSnapshotDao,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : WorkspaceCache {
    override fun observe(projectId: Uuid): Flow<CachedProjectSnapshot?> =
        dao.observe(projectId).map { entity ->
            entity?.let {
                runCatching { json.decodeFromString<CachedProjectSnapshot>(it.snapshotJson) }.getOrNull()
            }
        }

    override suspend fun read(projectId: Uuid): CachedProjectSnapshot? =
        dao.get(projectId)?.let { json.decodeFromString<CachedProjectSnapshot>(it.snapshotJson) }

    override suspend fun write(snapshot: CachedProjectSnapshot) {
        dao.save(ProjectSnapshotEntity(snapshot.project.id, json.encodeToString(snapshot)))
    }

    override suspend fun clear(projectId: Uuid) = dao.delete(projectId)

    override suspend fun clearAll() = dao.clearAll()
}

class DataStoreWorkspaceCache(
    private val dataStore: DataStore<Preferences>,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : WorkspaceCache {
    override fun observe(projectId: Uuid): Flow<CachedProjectSnapshot?> {
        val key = stringPreferencesKey("project.snapshot.$projectId")
        return dataStore.data.map { prefs ->
            prefs[key]?.let {
                runCatching { json.decodeFromString<CachedProjectSnapshot>(it) }.getOrNull()
            }
        }
    }

    override suspend fun read(projectId: Uuid): CachedProjectSnapshot? {
        val key = stringPreferencesKey("project.snapshot.$projectId")
        return dataStore.data.first()[key]?.let { json.decodeFromString<CachedProjectSnapshot>(it) }
    }

    override suspend fun write(snapshot: CachedProjectSnapshot) {
        val key = stringPreferencesKey("project.snapshot.${snapshot.project.id}")
        dataStore.edit { it[key] = json.encodeToString(snapshot) }
    }

    override suspend fun clear(projectId: Uuid) {
        val key = stringPreferencesKey("project.snapshot.$projectId")
        dataStore.edit {
            if (key in it) it.remove(key)
        }
    }

    override suspend fun clearAll() {
        dataStore.edit { prefs ->
            prefs.asMap().keys
                .filter { it.name.startsWith("project.snapshot.") }
                .forEach { key -> prefs.remove(key) }
        }
    }
}

class InMemoryWorkspaceCache(initialSnapshots: List<CachedProjectSnapshot> = emptyList()) :
    WorkspaceCache {
    private val snapshots = MutableStateFlow(initialSnapshots.associateBy { it.project.id })

    override fun observe(projectId: Uuid): Flow<CachedProjectSnapshot?> =
        snapshots.map { it[projectId] }

    override suspend fun read(projectId: Uuid): CachedProjectSnapshot? = snapshots.value[projectId]

    override suspend fun write(snapshot: CachedProjectSnapshot) {
        snapshots.update { it + (snapshot.project.id to snapshot) }
    }

    override suspend fun clear(projectId: Uuid) {
        snapshots.update { it - projectId }
    }

    override suspend fun clearAll() {
        snapshots.value = emptyMap()
    }
}

enum class SavedThemePreference {
    SYSTEM,
    LIGHT,
    DARK
}

class ThemePreferenceStore(private val dataStore: DataStore<Preferences>) {
    private val themeKey = stringPreferencesKey("theme.preference")

    val preference: Flow<SavedThemePreference> = dataStore.data
        .map { preferences ->
            preferences[themeKey]?.let { value ->
                SavedThemePreference.entries.firstOrNull { it.name == value }
                    ?: SavedThemePreference.SYSTEM
            } ?: SavedThemePreference.SYSTEM
        }
        .catch { emit(SavedThemePreference.SYSTEM) }

    suspend fun save(preference: SavedThemePreference) {
        dataStore.edit { it[themeKey] = preference.name }
    }
}

data class StoredAuthTokens(
    val accessToken: String,
    val refreshToken: String? = null
)

interface AuthTokenStore {
    val tokens: Flow<StoredAuthTokens?>
    suspend fun read(): StoredAuthTokens?
    suspend fun save(accessToken: String, refreshToken: String? = null)
    suspend fun clear()
}

class DataStoreAuthTokenStore(private val dataStore: DataStore<Preferences>) : AuthTokenStore {
    private val accessTokenKey = stringPreferencesKey("auth.access_token")
    private val refreshTokenKey = stringPreferencesKey("auth.refresh_token")

    override val tokens: Flow<StoredAuthTokens?> = dataStore.data
        .map { preferences -> preferences.toStoredAuthTokens() }
        .catch { emit(null) }

    override suspend fun read(): StoredAuthTokens? =
        dataStore.data.first().toStoredAuthTokens()

    override suspend fun save(accessToken: String, refreshToken: String?) {
        val normalizedAccess = accessToken.trim()
        if (normalizedAccess.isEmpty()) {
            clear()
            return
        }
        val normalizedRefresh = refreshToken?.trim()?.takeIf { it.isNotEmpty() }
        dataStore.edit { preferences ->
            preferences[accessTokenKey] = normalizedAccess
            if (normalizedRefresh != null) {
                preferences[refreshTokenKey] = normalizedRefresh
            }
        }
    }

    override suspend fun clear() {
        dataStore.edit { preferences ->
            if (accessTokenKey in preferences) preferences.remove(accessTokenKey)
            if (refreshTokenKey in preferences) preferences.remove(refreshTokenKey)
        }
    }

    private fun Preferences.toStoredAuthTokens(): StoredAuthTokens? {
        val access = this[accessTokenKey]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val refresh = this[refreshTokenKey]?.trim()?.takeIf { it.isNotEmpty() }
        return StoredAuthTokens(accessToken = access, refreshToken = refresh)
    }
}

class InMemoryAuthTokenStore(initialTokens: StoredAuthTokens? = null) : AuthTokenStore {
    override val tokens: Flow<StoredAuthTokens?>
        field = MutableStateFlow(initialTokens)

    override suspend fun read(): StoredAuthTokens? = tokens.value

    override suspend fun save(accessToken: String, refreshToken: String?) {
        val normalizedAccess = accessToken.trim()
        if (normalizedAccess.isEmpty()) {
            clear()
            return
        }
        val normalizedRefresh = refreshToken?.trim()?.takeIf { it.isNotEmpty() }
            ?: tokens.value?.refreshToken
        tokens.value = StoredAuthTokens(
            accessToken = normalizedAccess,
            refreshToken = normalizedRefresh
        )
    }

    override suspend fun clear() {
        tokens.value = null
    }
}

expect fun initializeClientStorage(platformContext: Any? = null)
expect fun createWorkspaceCache(): WorkspaceCache
expect fun createThemePreferenceStore(): ThemePreferenceStore
expect fun createAuthTokenStore(): AuthTokenStore
expect fun createSelectedProjectStore(): SelectedProjectStore

interface SelectedProjectStore {
    suspend fun read(userId: Uuid): Uuid?
    suspend fun save(userId: Uuid, projectId: Uuid)
    suspend fun clear(userId: Uuid? = null)
}

class DataStoreSelectedProjectStore(private val dataStore: DataStore<Preferences>) :
    SelectedProjectStore {
    override suspend fun read(userId: Uuid): Uuid? {
        val raw = dataStore.data.first()[keyFor(userId)]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        return Uuid.parseOrNull(raw)
    }

    override suspend fun save(userId: Uuid, projectId: Uuid) {
        dataStore.edit { preferences ->
            preferences[keyFor(userId)] = projectId.toString()
        }
    }

    override suspend fun clear(userId: Uuid?) {
        dataStore.edit { preferences ->
            if (userId != null) {
                val key = keyFor(userId)
                if (key in preferences) preferences.remove(key)
            } else {
                preferences.asMap().keys
                    .filter { it.name.startsWith(KEY_PREFIX) }
                    .forEach { key -> preferences.remove(key) }
            }
        }
    }

    private fun keyFor(userId: Uuid) = stringPreferencesKey("$KEY_PREFIX$userId")

    private companion object {
        const val KEY_PREFIX = "project.selected."
    }
}

class InMemorySelectedProjectStore(initialSelections: Map<Uuid, Uuid> = emptyMap()) :
    SelectedProjectStore {
    private val selections = MutableStateFlow(initialSelections)

    override suspend fun read(userId: Uuid): Uuid? = selections.value[userId]

    override suspend fun save(userId: Uuid, projectId: Uuid) {
        selections.update { it + (userId to projectId) }
    }

    override suspend fun clear(userId: Uuid?) {
        selections.update { current ->
            if (userId != null) current - userId else emptyMap()
        }
    }
}

package co.ke.xently.expense.tracker.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class ClientStorageAndroidTest {
    @Test
    fun configuredServiceUrlIsUsed() {
        assertEquals(
            "http://192.168.1.25:8081",
            resolveServiceUrl("http://192.168.1.25:8081/")
        )
    }

    @Test
    fun missingServiceUrlUsesHostedDevDefault() {
        assertEquals("https://dev.api.expense.tracker.xently.co.ke", resolveServiceUrl(null))
    }

    @Test
    fun blankServiceUrlUsesHostedDevDefault() {
        assertEquals("https://dev.api.expense.tracker.xently.co.ke", resolveServiceUrl("  \t "))
    }

    @Test
    fun dataStoreSelectedProjectStorePersistsAndClearsPerAccount() = runTest {
        val tempDir = Files.createTempDirectory("selected-project-store-test")
        try {
            val filePath = tempDir.resolve("test.preferences_pb").toAbsolutePath().toString().toPath()
            val dataStore = PreferenceDataStoreFactory.createWithPath(produceFile = { filePath })
            val store = DataStoreSelectedProjectStore(dataStore)
            val userOne = Uuid.generateV7()
            val userTwo = Uuid.generateV7()
            val projectOne = Uuid.generateV7()
            val projectTwo = Uuid.generateV7()

            assertNull(store.read(userOne))

            store.save(userOne, projectOne)
            store.save(userTwo, projectTwo)
            assertEquals(projectOne, store.read(userOne))
            assertEquals(projectTwo, store.read(userTwo))

            store.clear(userOne)
            assertNull(store.read(userOne))
            assertEquals(projectTwo, store.read(userTwo))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
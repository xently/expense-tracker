package co.ke.xently.expense.tracker.data

import kotlin.test.Test
import kotlin.test.assertEquals

class ClientStorageIosTest {
    @Test
    fun envServiceUrlOverridesBundleAndDefault() {
        assertEquals(
            "http://127.0.0.1:8081",
            resolveIosServiceUrl(
                envUrl = "http://127.0.0.1:8081/",
                bundleUrl = "http://192.168.1.25:8081"
            )
        )
    }

    @Test
    fun bundleServiceUrlIsUsedWhenEnvIsMissingOrBlank() {
        assertEquals(
            "http://192.168.1.25:8081",
            resolveIosServiceUrl(envUrl = "  ", bundleUrl = "http://192.168.1.25:8081/")
        )
    }

    @Test
    fun missingServiceUrlUsesHostedDevDefault() {
        assertEquals(
            "https://dev.api.expense.tracker.xently.co.ke",
            resolveIosServiceUrl(envUrl = null, bundleUrl = null)
        )
        assertEquals(
            "https://dev.api.expense.tracker.xently.co.ke",
            resolveIosServiceUrl(envUrl = " ", bundleUrl = "\t")
        )
    }
}

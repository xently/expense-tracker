package co.ke.xently.expense.tracker.data

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.logging.ANDROID
import io.ktor.client.plugins.logging.Logger
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

actual fun defaultHttpClientEngine(): HttpClientEngineFactory<*> = OkHttp

actual fun defaultHttpLogger(): Logger = object : Logger {
    override fun log(message: String) {
        try {
            Logger.ANDROID.log(message)
        } catch (_: RuntimeException) {
            println(message)
        }
    }
}

actual fun createPlatformHttpClient(
    block: HttpClientConfig<*>.() -> Unit
): HttpClient = HttpClient(OkHttp) {
    engine {
        preconfigured = OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
    block()
}
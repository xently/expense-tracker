package co.ke.xently.expense.tracker.data

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.logging.DEFAULT
import io.ktor.client.plugins.logging.Logger

actual fun defaultHttpClientEngine(): HttpClientEngineFactory<*> = CIO

actual fun defaultHttpLogger(): Logger = Logger.DEFAULT

actual fun createPlatformHttpClient(
    block: HttpClientConfig<*>.() -> Unit
): HttpClient = HttpClient(CIO) {
    block()
}
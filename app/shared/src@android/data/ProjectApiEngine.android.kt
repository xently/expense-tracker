package co.ke.xently.expense.tracker.data

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.logging.ANDROID
import io.ktor.client.plugins.logging.Logger
import okhttp3.Dns
import java.net.Inet4Address
import java.net.URI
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
        config {
            pingInterval(20, TimeUnit.SECONDS)
            val ipv4FirstDns = Dns { hostname ->
                Dns.SYSTEM.lookup(hostname)
                    .sortedBy { it !is Inet4Address } // IPv4 first, IPv6 fallback
            }
            dns(ipv4FirstDns)
        }
    }
    block()
}

fun isLocalNetworkUrl(url: String): Boolean {
    val host = runCatching { URI(url.trim()).host }.getOrNull()?.lowercase()?.trim('[', ']')
        ?: return false
    if (host == "localhost" || host.endsWith(".local") || !host.contains('.')) {
        return true
    }
    val ipv4Parts = host.split('.').mapNotNull { it.toIntOrNull() }
    if (ipv4Parts.size == 4 && ipv4Parts.all { it in 0..255 }) {
        val [a, b, _, _] = ipv4Parts
        return a == 10 ||
            a == 127 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254)
    }
    return host == "::1" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")
}
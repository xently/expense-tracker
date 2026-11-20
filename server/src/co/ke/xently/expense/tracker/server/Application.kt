package co.ke.xently.expense.tracker.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import co.ke.xently.expense.tracker.server.auth.AuthTokenVerifier
import co.ke.xently.expense.tracker.server.auth.DevelopmentAuthTokenVerifier
import co.ke.xently.expense.tracker.server.auth.FirebaseAuthTokenVerifier
import co.ke.xently.expense.tracker.server.notification.BackgroundScheduler
import co.ke.xently.expense.tracker.server.notification.FcmPushNotificationService
import co.ke.xently.expense.tracker.server.notification.OverdueNotificationManager
import co.ke.xently.expense.tracker.server.repository.DEMO_ACCESS_TOKEN
import co.ke.xently.expense.tracker.server.repository.DEMO_USER
import co.ke.xently.expense.tracker.server.repository.FirestoreRepositoryProvider
import co.ke.xently.expense.tracker.server.repository.InMemoryRepositoryProvider
import co.ke.xently.expense.tracker.server.repository.RepositoryProvider
import co.ke.xently.expense.tracker.server.repository.seedDemoWorkspace
import co.ke.xently.expense.tracker.server.routes.apiRoutes
import co.ke.xently.expense.tracker.server.routes.projectRoutes
import co.ke.xently.expense.tracker.server.sse.EventBroadcaster
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.netty.EngineMain
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.calllogging.processingTimeMillis
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.sse.SSE
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.File
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val LEGACY_DEVELOPMENT_CONFIG = "src/main/resources/application-dev.yaml"
private const val DEVELOPMENT_CONFIG_RESOURCE = "application-dev.yaml"

fun main(args: Array<String>): Unit = EngineMain.main(normalizeEngineArgs(args))

internal fun normalizeEngineArgs(
    args: Array<String>,
    fileExists: (String) -> Boolean = { File(it).isFile },
    resourceExists: (String) -> Boolean = {
        Application::class.java.classLoader.getResource(it) != null
    }
): Array<String> = args.map { argument ->
    if (
        argument == "-config=$LEGACY_DEVELOPMENT_CONFIG" &&
        !fileExists(LEGACY_DEVELOPMENT_CONFIG) &&
        !resourceExists(LEGACY_DEVELOPMENT_CONFIG) &&
        resourceExists(DEVELOPMENT_CONFIG_RESOURCE)
    ) {
        "-config=$DEVELOPMENT_CONFIG_RESOURCE"
    } else {
        argument
    }
}.toTypedArray()

fun Application.mainModule() {
    val config = environment.config
    val enableLegacyFinanceRoutes = config.booleanOrDefault("app.enableLegacyFinanceRoutes", false)
    val repositoryType = config.stringOrDefault("app.projectRepository", "inmemory").lowercase()
    val (repositoryProvider, authTokenVerifier) = when (repositoryType) {
        "inmemory" -> {
            val provider = InMemoryRepositoryProvider()
            runBlocking { seedDemoWorkspace(repository = provider.projectRepository) }
            provider to DevelopmentAuthTokenVerifier(usersByToken = mapOf(DEMO_ACCESS_TOKEN to DEMO_USER))
        }

        "firestore" -> {
            FirebaseAdmin.init(config.stringOrDefault("app.firebaseProjectId", ""))
            FirestoreRepositoryProvider() to FirebaseAuthTokenVerifier()
        }

        else -> error("app.projectRepository must be either 'inmemory' or 'firestore'")
    }
    module(
        repositoryProvider = repositoryProvider,
        authTokenVerifier = authTokenVerifier,
        enableLegacyFinanceRoutes = enableLegacyFinanceRoutes,
    )
}

private fun ApplicationConfig.stringOrDefault(path: String, default: String): String =
    propertyOrNull(path)?.getString() ?: default

private fun ApplicationConfig.booleanOrDefault(path: String, default: Boolean): Boolean =
    propertyOrNull(path)?.getString()?.toBooleanStrictOrNull() ?: default

@Serializable
data class ServerRootResponse(
    val service: String,
    val version: String
)

fun Application.module(
    repositoryProvider: RepositoryProvider = InMemoryRepositoryProvider(),
    authTokenVerifier: AuthTokenVerifier = FirebaseAuthTokenVerifier(),
    enableLegacyFinanceRoutes: Boolean = false
) {
    configureLogLevels()
    configureMonitoring()
    install(ContentNegotiation) {
        json(Json {
            prettyPrint = true
            isLenient = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        })
    }

    install(CORS) {
        allowMethod(HttpMethod.Options)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowMethod(HttpMethod.Patch)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Get)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        anyHost()
    }

    install(SSE)

    install(StatusPages) {
        exception<Throwable> { call, cause ->
            call.respond(
                HttpStatusCode.InternalServerError,
                mapOf("error" to (cause.message ?: "Internal server error"))
            )
        }
    }

    val eventBroadcaster = EventBroadcaster()
    val pushNotificationService = FcmPushNotificationService()
    val overdueNotificationManager = OverdueNotificationManager(
        repositoryProvider = repositoryProvider,
        pushNotificationService = pushNotificationService,
        eventBroadcaster = eventBroadcaster
    )

    val backgroundScheduler = BackgroundScheduler(overdueNotificationManager)
    if (enableLegacyFinanceRoutes) {
        backgroundScheduler.start()
        monitor.subscribe(ApplicationStopped) {
            backgroundScheduler.stop()
        }
    }

    routing {
        get("/") {
            call.respond(
                ServerRootResponse(
                    service = "Sugarcane Season Expense Tracker Server",
                    version = "1.0.0"
                )
            )
        }

        apiRoutes(
            repositoryProvider = repositoryProvider,
            eventBroadcaster = eventBroadcaster,
            overdueNotificationManager = overdueNotificationManager,
            enableLegacyFinanceRoutes = enableLegacyFinanceRoutes
        )
        projectRoutes(repositoryProvider.projectRepository, authTokenVerifier)
    }
}

@OptIn(ExperimentalUuidApi::class)
private fun Application.configureMonitoring() {
    install(CallId) {
        header(HttpHeaders.XRequestId)
        generate { Uuid.generateV7().toString().take(8) }
        verify { it.isNotEmpty() }
    }

    install(CallLogging) {
        level = org.slf4j.event.Level.INFO
        callIdMdc("callId")
        filter { call -> !call.request.path().startsWith("/health") }
        format { call ->
            val status = call.response.status() ?: "Unhandled"
            val method = call.request.httpMethod.value
            val path = call.request.uri
            val duration = call.processingTimeMillis()
            "$method $path -> $status (${duration}ms)"
        }
    }
}

private fun Application.configureLogLevels() {
    val loggerContext = LoggerFactory.getILoggerFactory() as? LoggerContext ?: return
    val rootMap = environment.config.toMap()
    val loggingMap = (rootMap["logging"] as? Map<*, *>)?.get("level") as? Map<*, *> ?: return

    fun flatten(map: Map<*, *>, prefix: String = ""): Map<String, String> =
        map.flatMap { (k, v) ->
            val key = if (prefix.isEmpty()) "$k" else "$prefix.$k"
            when (v) {
                is Map<*, *> -> flatten(v, key).toList()
                null -> emptyList()
                else -> listOf(key to v.toString())
            }
        }.toMap()

    flatten(loggingMap).forEach { (loggerName, levelStr) ->
        val target = if (loggerName.equals("root", ignoreCase = true)) {
            loggerContext.getLogger(Logger.ROOT_LOGGER_NAME)
        } else {
            loggerContext.getLogger(loggerName)
        }
        target.level = Level.toLevel(levelStr, Level.INFO)
    }
}
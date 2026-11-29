package co.ke.xently.expense.tracker.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import co.ke.xently.expense.tracker.server.notification.BackgroundScheduler
import co.ke.xently.expense.tracker.server.notification.FcmPushNotificationService
import co.ke.xently.expense.tracker.server.notification.OverdueNotificationManager
import co.ke.xently.expense.tracker.server.repository.InMemoryRepositoryProvider
import co.ke.xently.expense.tracker.server.repository.PostgresConnectionSettings
import co.ke.xently.expense.tracker.server.repository.PostgresRepositoryProvider
import co.ke.xently.expense.tracker.server.repository.RepositoryProvider
import co.ke.xently.expense.tracker.server.routes.apiRoutes
import co.ke.xently.expense.tracker.server.routes.projectRoutes
import co.ke.xently.expense.tracker.server.sse.EventBroadcaster
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.authenticateWith
import io.ktor.server.auth.oidc.Oidc
import io.ktor.server.auth.oidc.OidcProviderConfig
import io.ktor.server.auth.oidc.OidcSigningKeyUnavailableException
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.File
import kotlin.uuid.Uuid

private const val LEGACY_DEVELOPMENT_CONFIG = "src/main/resources/application-dev.yaml"
private const val DEVELOPMENT_CONFIG_RESOURCE = "application-dev.yaml"

fun main(args: Array<String>) {
    if (!runDatabaseCommand(args)) EngineMain.main(normalizeEngineArgs(args))
}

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

suspend fun Application.mainModule() {
    val config = environment.config
    val repositoryProvider = createDependencies(config = config)
    val enableLegacyFinanceRoutes = config.booleanOrDefault("app.enableLegacyFinanceRoutes", false)
    module(
        enableLegacyFinanceRoutes = enableLegacyFinanceRoutes,
        repositoryProvider = repositoryProvider,
    )
}

private suspend fun createDependencies(config: ApplicationConfig): RepositoryProvider {
    val repositoryType = config.stringOrDefault("app.projectRepository", "postgres").lowercase()
    return when (repositoryType) {
        "inmemory" -> {
            FirebaseAdmin.init(config.stringOrDefault("app.firebaseProjectId", ""))
            InMemoryRepositoryProvider()
        }

        "postgres" -> {
            FirebaseAdmin.init(config.stringOrDefault("app.firebaseProjectId", ""))
            val settings = PostgresConnectionSettings(
                jdbcUrl = config.stringOrEnvironment("app.database.jdbcUrl", "DATABASE_URL"),
                username = config.stringOrEnvironment("app.database.username", "DATABASE_USER"),
                password = config.stringOrEnvironment("app.database.password", "DATABASE_PASSWORD"),
                maximumPoolSize = config.intOrDefault("app.database.maximumPoolSize", 10),
                connectionTimeoutMs = config.longOrDefault(
                    "app.database.connectionTimeoutMs",
                    30_000
                ),
                migrateOnStartup = config.booleanOrDefault("app.database.migrateOnStartup", false)
            )
            PostgresRepositoryProvider.connect(settings)
        }

        else -> error("app.projectRepository must be either 'inmemory' or 'postgres'")
    }
}

private fun ApplicationConfig.stringOrDefault(path: String, default: String): String =
    propertyOrNull(path)?.getString() ?: default

private fun ApplicationConfig.booleanOrDefault(path: String, default: Boolean): Boolean =
    propertyOrNull(path)?.getString()?.let {
        requireNotNull(it.toBooleanStrictOrNull()) { "$path must be true or false" }
    } ?: default

private fun ApplicationConfig.intOrDefault(path: String, default: Int): Int =
    propertyOrNull(path)?.getString()?.toIntOrNull() ?: default

private fun ApplicationConfig.longOrDefault(path: String, default: Long): Long =
    propertyOrNull(path)?.getString()?.toLongOrNull() ?: default

private fun ApplicationConfig.stringOrEnvironment(
    path: String,
    environmentVariable: String,
    default: String = ""
): String = System.getenv(environmentVariable)?.takeIf(String::isNotBlank)
        ?: propertyOrNull(path)?.getString()?.takeIf(String::isNotBlank)
        ?: default

@Serializable
data class ServerRootResponse(
    val service: String,
    val version: String
)

suspend fun Application.module(
    enableLegacyFinanceRoutes: Boolean = false,
    repositoryProvider: RepositoryProvider = InMemoryRepositoryProvider(),
    oauth2Config: (OidcProviderConfig.() -> Unit)? = null,
) {
    if (repositoryProvider is AutoCloseable) {
        monitor.subscribe(ApplicationStopped) { repositoryProvider.close() }
    }
    configureLogLevels()
    configureMonitoring()
    val oidc = install(Oidc) {
        httpClient = HttpClient(OkHttp) {
            install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                    }
                )
            }
        }
    }

    val oauth2 = oidc.identityProvider("oauth2") {
        if (oauth2Config != null) {
            oauth2Config()
        } else {
            issuer = "https://oauth2.xently.co.ke/realms/xently"
            bearer {
                audience = setOf("expense-tracker-api")
            }
        }
    }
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
        allowHeader(HttpHeaders.CacheControl)
        allowHeader(HttpHeaders.Pragma)
        allowHeader(HttpHeaders.Accept)
        allowHeader("Last-Event-ID")
        anyHost()
    }

    install(SSE)

    install(StatusPages) {
        exception<OidcSigningKeyUnavailableException> { call, cause ->
            val log = call.application.log
            log.error("Signing key unavailable", cause)
            call.respond(message = HttpStatusCode.ServiceUnavailable)
        }
        exception<ApiError> { call, cause ->
            call.application.log.error("Unexpected error was encountered", cause)
            call.respond(status = cause.statusCode, message = cause.toResponse())
        }
        exception<Throwable> { call, cause ->
            call.application.log.error("Unexpected error was encountered", cause)
            call.respond(
                status = HttpStatusCode.InternalServerError,
                message = ApiError.Response(
                    code = "SERVER_ERROR",
                    error = cause.message ?: "Internal server error",
                ),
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
                    service = "Expense Tracker Server",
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
        authenticateWith(oauth2.jwtBearer) {
            projectRoutes(
                projectRepository = repositoryProvider.projectRepository,
                eventBroadcaster = eventBroadcaster
            )
        }
    }
}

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
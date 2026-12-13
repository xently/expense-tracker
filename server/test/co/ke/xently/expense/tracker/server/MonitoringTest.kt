package co.ke.xently.expense.tracker.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.joran.JoranConfigurator
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MonitoringTest {
    private fun loadLogbackConfig(
        resourceName: String,
        lokiUrl: String? = null,
        serviceName: String? = null,
    ): LoggerContext {
        val context = LoggerContext()
        if (lokiUrl != null) {
            context.putProperty("LOKI_URL", lokiUrl)
        }
        if (serviceName != null) {
            context.putProperty("OTEL_SERVICE_NAME", serviceName)
        }
        val configurator = JoranConfigurator().apply {
            this.context = context
        }
        val configStream = checkNotNull(javaClass.classLoader.getResourceAsStream(resourceName)) {
            "$resourceName resource not found"
        }
        configStream.use { configurator.doConfigure(it) }
        return context
    }

    @Test
    fun logbackConfigDoesNotAttachLokiAppenderWhenUrlIsUnsetOrEmpty() {
        for (lokiUrl in listOf(null, "")) {
            val context = loadLogbackConfig("logback.xml", lokiUrl = lokiUrl)
            try {
                val root = context.getLogger(Logger.ROOT_LOGGER_NAME)
                assertNotNull(root.getAppender("STDOUT"))
                assertNull(root.getAppender("LOKI"))
            } finally {
                context.stop()
            }
        }
    }

    @Test
    fun logbackConfigAttachesStartedLokiAppenderWhenUrlIsConfigured() {
        val context = loadLogbackConfig(
            resourceName = "logback.xml",
            lokiUrl = "http://xently-monitoring-loki:3100/loki/api/v1/push",
            serviceName = "expense-tracker-server",
        )
        try {
            val root = context.getLogger(Logger.ROOT_LOGGER_NAME)
            assertNotNull(root.getAppender("STDOUT"))
            val appender = root.getAppender("LOKI")
            assertNotNull(appender)
            assertTrue(appender.isStarted)
        } finally {
            context.stop()
        }
    }
}

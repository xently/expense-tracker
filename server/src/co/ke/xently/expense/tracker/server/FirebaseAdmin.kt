package co.ke.xently.expense.tracker.server

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.FileInputStream
import java.io.IOException
import java.util.Base64

object FirebaseAdmin {
    private val log = LoggerFactory.getLogger(javaClass)
    suspend fun init(projectId: String) {
        withContext(Dispatchers.IO) {
            if (!FirebaseApp.getApps().none { it.name == FirebaseApp.DEFAULT_APP_NAME }) {
                log.info("Firebase app already initialized")
                return@withContext
            }

            val credentialsJson =
                System.getenv("FIREBASE_CREDENTIALS_JSON")?.takeIf(String::isNotBlank)
            val serviceAccountPath =
                System.getenv("GOOGLE_APPLICATION_CREDENTIALS")?.takeIf(String::isNotBlank)
            val credentials = when {
                credentialsJson != null -> {
                    log.info("Initializing Firebase app from FIREBASE_CREDENTIALS_JSON")
                    val jsonBytes = if (credentialsJson.startsWith("{")) {
                        credentialsJson.toByteArray(Charsets.UTF_8)
                    } else {
                        Base64.getDecoder().decode(credentialsJson)
                    }
                    GoogleCredentials.fromStream(jsonBytes.inputStream())
                }

                serviceAccountPath != null -> {
                    log.info("Initializing Firebase app with service account from $serviceAccountPath")
                    GoogleCredentials.fromStream(FileInputStream(serviceAccountPath))
                }

                else -> {
                    try {
                        log.info("Initializing Firebase app with default credentials")
                        // Works automatically on Cloud Run, App Engine, or local gcloud CLI auth
                        GoogleCredentials.getApplicationDefault()
                    } catch (e: IOException) {
                        log.warn("Firebase credentials unavailable; FCM push notifications disabled: ${e.message}")
                        return@withContext
                    }
                }
            }

            val options = FirebaseOptions.builder()
                .setCredentials(credentials)
                .apply {
                    projectId.takeIf(String::isNotBlank)?.let(::setProjectId)
                }
                .build()

            FirebaseApp.initializeApp(options)
        }
    }
}

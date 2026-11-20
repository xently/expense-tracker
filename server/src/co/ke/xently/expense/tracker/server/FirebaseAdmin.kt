package co.ke.xently.expense.tracker.server

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import org.slf4j.LoggerFactory
import java.io.FileInputStream

object FirebaseAdmin {
    private val log = LoggerFactory.getLogger(javaClass)
    fun init(projectId: String) {
        if (!FirebaseApp.getApps().none { it.name == FirebaseApp.DEFAULT_APP_NAME }) {
            log.info("Firebase app already initialized")
            return
        }

        val serviceAccountPath = System.getenv("GOOGLE_APPLICATION_CREDENTIALS")
        val credentials = if (serviceAccountPath != null) {
            log.info("Initializing Firebase app with service account from $serviceAccountPath")
            GoogleCredentials.fromStream(FileInputStream(serviceAccountPath))
        } else {
            log.info("Initializing Firebase app with default credentials")
            // Works automatically on Cloud Run, App Engine, or local gcloud CLI auth
            GoogleCredentials.getApplicationDefault()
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

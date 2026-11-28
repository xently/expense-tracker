package co.ke.xently.expense.tracker

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import co.ke.xently.expense.tracker.auth.AndroidOAuthLauncher
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class MainActivity : ComponentActivity(), KoinComponent {
    private val oauthLauncher: AndroidOAuthLauncher by inject()
    private val authResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
        oauthLauncher::onActivityResult
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        oauthLauncher.register(authResultLauncher)
        setContent {
            App()
        }
    }

    override fun onDestroy() {
        oauthLauncher.unregister(authResultLauncher)
        super.onDestroy()
    }
}

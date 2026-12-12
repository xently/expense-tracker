package co.ke.xently.expense.tracker

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import co.ke.xently.expense.tracker.auth.AndroidOAuthLauncher
import co.ke.xently.expense.tracker.data.defaultServiceUrl
import co.ke.xently.expense.tracker.data.isLocalNetworkUrl
import co.ke.xently.expense.tracker.ui.LocalNetworkPermissionScreen
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private const val ACCESS_LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
private const val KEY_PERMISSION_REQUESTED = "local_network_permission_requested"
private const val KEY_CONTINUE_WITHOUT_PERMISSION = "continue_without_local_network_permission"

class MainActivity : ComponentActivity(), KoinComponent {
    private val oauthLauncher: AndroidOAuthLauncher by inject()
    private val authResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
        oauthLauncher::onActivityResult
    )

    private var hasLocalNetworkPermission by mutableStateOf(false)
    private var permissionRequested by mutableStateOf(false)
    private var permanentlyDenied by mutableStateOf(false)
    private var continueWithoutPermission by mutableStateOf(false)

    private val localNetworkPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasLocalNetworkPermission = granted
        permanentlyDenied = !granted &&
            !shouldShowRequestPermissionRationale(ACCESS_LOCAL_NETWORK_PERMISSION)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        permissionRequested = savedInstanceState?.getBoolean(KEY_PERMISSION_REQUESTED) == true
        continueWithoutPermission =
            savedInstanceState?.getBoolean(KEY_CONTINUE_WITHOUT_PERMISSION) == true
        refreshLocalNetworkPermissionState()
        if (!hasLocalNetworkPermission && !continueWithoutPermission && !permissionRequested) {
            permissionRequested = true
            localNetworkPermissionLauncher.launch(ACCESS_LOCAL_NETWORK_PERMISSION)
        }
        oauthLauncher.register(authResultLauncher)
        setContent {
            if (hasLocalNetworkPermission || continueWithoutPermission) {
                App()
            } else {
                LocalNetworkPermissionScreen(
                    serviceUrl = defaultServiceUrl(),
                    permanentlyDenied = permanentlyDenied,
                    onRequestPermission = {
                        permissionRequested = true
                        localNetworkPermissionLauncher.launch(ACCESS_LOCAL_NETWORK_PERMISSION)
                    },
                    onOpenSettings = {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)
                        )
                        startActivity(intent)
                    },
                    onContinueAnyway = {
                        continueWithoutPermission = true
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshLocalNetworkPermissionState()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PERMISSION_REQUESTED, permissionRequested)
        outState.putBoolean(KEY_CONTINUE_WITHOUT_PERMISSION, continueWithoutPermission)
    }

    override fun onDestroy() {
        oauthLauncher.unregister(authResultLauncher)
        super.onDestroy()
    }

    private fun refreshLocalNetworkPermissionState() {
        hasLocalNetworkPermission = !requiresLocalNetworkPermission() ||
            ContextCompat.checkSelfPermission(
                this,
                ACCESS_LOCAL_NETWORK_PERMISSION
            ) == PackageManager.PERMISSION_GRANTED
        if (hasLocalNetworkPermission) {
            permanentlyDenied = false
        }
    }

    private fun requiresLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT >= 37 && isLocalNetworkUrl(defaultServiceUrl())
}

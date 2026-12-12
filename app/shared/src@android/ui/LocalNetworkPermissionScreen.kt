package co.ke.xently.expense.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import co.ke.xently.expense.tracker.resources.Res
import co.ke.xently.expense.tracker.resources.continue_anyway
import co.ke.xently.expense.tracker.resources.grant_permission
import co.ke.xently.expense.tracker.resources.local_network_permission_body
import co.ke.xently.expense.tracker.resources.local_network_permission_title
import co.ke.xently.expense.tracker.resources.open_app_settings
import co.ke.xently.expense.tracker.theme.ExpenseTrackerTheme
import org.jetbrains.compose.resources.stringResource

@Composable
fun LocalNetworkPermissionScreen(
    serviceUrl: String,
    permanentlyDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onContinueAnyway: () -> Unit,
) {
    ExpenseTrackerTheme {
        Scaffold { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = stringResource(Res.string.local_network_permission_title),
                    style = MaterialTheme.typography.headlineMedium
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(Res.string.local_network_permission_body, serviceUrl),
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(Modifier.height(24.dp))
                Button(
                    onClick = if (permanentlyDenied) onOpenSettings else onRequestPermission,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        stringResource(
                            if (permanentlyDenied) Res.string.open_app_settings
                            else Res.string.grant_permission
                        )
                    )
                }
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onContinueAnyway,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(Res.string.continue_anyway))
                }
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun LocalNetworkPermissionScreenPreview() {
    LocalNetworkPermissionScreen(
        serviceUrl = "http://192.168.100.13:8081",
        permanentlyDenied = false,
        onRequestPermission = {},
        onOpenSettings = {},
        onContinueAnyway = {}
    )
}

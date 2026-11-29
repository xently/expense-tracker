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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewDynamicColors
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewScreenSizes
import androidx.compose.ui.unit.dp
import co.ke.xently.expense.tracker.resources.Res
import co.ke.xently.expense.tracker.resources.app_name
import co.ke.xently.expense.tracker.resources.oauth_sign_in_notice
import co.ke.xently.expense.tracker.resources.sign_in_oauth
import co.ke.xently.expense.tracker.resources.signing_in
import co.ke.xently.expense.tracker.theme.ExpenseTrackerTheme
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceEvent
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceState
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun CredentialsScreen() {
    val state = LocalWorkspaceState.current
    val onEvent = LocalWorkspaceEventHandler.current
    Column(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(stringResource(Res.string.app_name), style = MaterialTheme.typography.headlineMedium)
        Text(
            stringResource(Res.string.oauth_sign_in_notice),
            modifier = Modifier.padding(vertical = 12.dp)
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                onEvent(ProjectWorkspaceEvent.SignInWithOAuth)
            },
            enabled = !state.isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(if (state.isLoading) Res.string.signing_in else Res.string.sign_in_oauth))
        }
    }
}

@PreviewLightDark
@PreviewDynamicColors
@PreviewScreenSizes
@Composable
private fun CredentialsScreenPreview() {
    ExpenseTrackerTheme {
        ProvideWorkspaceLocals { CredentialsScreen() }
    }
}

@Preview(name = "Connecting")
@PreviewLightDark
@Composable
private fun ConnectingCredentialsScreenPreview() {
    ExpenseTrackerTheme {
        ProvideWorkspaceLocals(ProjectWorkspaceState(isLoading = true)) { CredentialsScreen() }
    }
}
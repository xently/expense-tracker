package co.ke.xently.expense.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewDynamicColors
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewScreenSizes
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import co.ke.xently.expense.tracker.resources.Res
import co.ke.xently.expense.tracker.resources.app_name
import co.ke.xently.expense.tracker.resources.app_tagline
import co.ke.xently.expense.tracker.resources.oauth_sign_in_notice
import co.ke.xently.expense.tracker.resources.sign_in_oauth
import co.ke.xently.expense.tracker.resources.signing_in
import co.ke.xently.expense.tracker.theme.ExpenseTrackerTheme
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceEvent
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceState
import co.ke.xently.expense.tracker.viewmodel.WorkspaceIssue
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun CredentialsBackdrop() {
    Column(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            stringResource(Res.string.app_name),
            style = MaterialTheme.typography.headlineMedium
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(Res.string.app_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CredentialsModal(
    presentation: EntryFormPresentation = LocalEntryFormPresentation.current
) {
    val state = LocalWorkspaceState.current
    val onEvent = LocalWorkspaceEventHandler.current
    val errorText = state.error?.let { issueLabel(it) }
    val signInAction = { onEvent(ProjectWorkspaceEvent.SignInWithOAuth) }

    if (presentation == EntryFormPresentation.MODAL_BOTTOM_SHEET) {
        ModalBottomSheet(
            onDismissRequest = {},
            dragHandle = null,
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Expanded,
                enabledValues = setOf(SheetValue.Expanded)
            ),
            properties = ModalBottomSheetProperties(
                shouldDismissOnBackPress = false,
                shouldDismissOnClickOutside = false
            )
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(Res.string.app_name),
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    stringResource(Res.string.oauth_sign_in_notice),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (errorText != null) {
                    CredentialsErrorBanner(errorText)
                }
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = signInAction,
                    enabled = !state.isLoading,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(if (state.isLoading) Res.string.signing_in else Res.string.sign_in_oauth))
                }
            }
        }
    } else {
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false
            ),
            title = { Text(stringResource(Res.string.app_name)) },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        stringResource(Res.string.oauth_sign_in_notice),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (errorText != null) {
                        CredentialsErrorBanner(errorText)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = signInAction,
                    enabled = !state.isLoading,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(if (state.isLoading) Res.string.signing_in else Res.string.sign_in_oauth))
                }
            }
        )
    }
}

@Composable
private fun CredentialsErrorBanner(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@PreviewLightDark
@PreviewDynamicColors
@PreviewScreenSizes
@Composable
private fun CredentialsModalSheetPreview() {
    ExpenseTrackerTheme {
        ProvideWorkspaceLocals(
            entryFormPresentation = EntryFormPresentation.MODAL_BOTTOM_SHEET
        ) {
            CredentialsBackdrop()
            CredentialsModal()
        }
    }
}

@Preview(name = "Dialog · Expired Session")
@PreviewLightDark
@Composable
private fun CredentialsModalDialogExpiredPreview() {
    ExpenseTrackerTheme {
        ProvideWorkspaceLocals(
            state = ProjectWorkspaceState(error = WorkspaceIssue.CredentialsRequired),
            entryFormPresentation = EntryFormPresentation.DIALOG
        ) {
            CredentialsBackdrop()
            CredentialsModal()
        }
    }
}

@Preview(name = "Connecting")
@PreviewLightDark
@Composable
private fun ConnectingCredentialsModalPreview() {
    ExpenseTrackerTheme {
        ProvideWorkspaceLocals(
            state = ProjectWorkspaceState(isLoading = true),
            entryFormPresentation = EntryFormPresentation.MODAL_BOTTOM_SHEET
        ) {
            CredentialsBackdrop()
            CredentialsModal()
        }
    }
}
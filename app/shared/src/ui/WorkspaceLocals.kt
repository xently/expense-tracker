package co.ke.xently.expense.tracker.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceEvent
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceState

internal val LocalWorkspaceState = compositionLocalOf { ProjectWorkspaceState() }

internal val LocalWorkspaceEventHandler = staticCompositionLocalOf<(ProjectWorkspaceEvent) -> Unit> { {} }

internal val LocalEntryFormPresentation = staticCompositionLocalOf { EntryFormPresentation.DIALOG }

@Composable
internal fun ProvideWorkspaceLocals(
    state: ProjectWorkspaceState = ProjectWorkspaceState(),
    entryFormPresentation: EntryFormPresentation = EntryFormPresentation.DIALOG,
    onEvent: (ProjectWorkspaceEvent) -> Unit = {},
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalWorkspaceState provides state,
        LocalWorkspaceEventHandler provides onEvent,
        LocalEntryFormPresentation provides entryFormPresentation,
        content = content
    )
}

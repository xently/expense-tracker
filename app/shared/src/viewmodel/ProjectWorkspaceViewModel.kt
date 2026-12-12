package co.ke.xently.expense.tracker.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.ke.xently.expense.tracker.auth.OAuthClient
import co.ke.xently.expense.tracker.auth.OAuthSessionState
import co.ke.xently.expense.tracker.calculator.LedgerCalculator
import co.ke.xently.expense.tracker.calculator.RevenueSplitCalculator
import co.ke.xently.expense.tracker.data.ApiException
import co.ke.xently.expense.tracker.data.AuthTokenStore
import co.ke.xently.expense.tracker.data.CachedProjectMember
import co.ke.xently.expense.tracker.data.CachedProjectSnapshot
import co.ke.xently.expense.tracker.data.CreateExpensePayload
import co.ke.xently.expense.tracker.data.CreateTranchePayload
import co.ke.xently.expense.tracker.data.InMemoryAuthTokenStore
import co.ke.xently.expense.tracker.data.InMemorySelectedProjectStore
import co.ke.xently.expense.tracker.data.InMemoryWorkspaceCache
import co.ke.xently.expense.tracker.data.ProjectApi
import co.ke.xently.expense.tracker.data.RevenueSplitPayload
import co.ke.xently.expense.tracker.data.SavedThemePreference
import co.ke.xently.expense.tracker.data.SelectedProjectStore
import co.ke.xently.expense.tracker.data.ThemePreferenceStore
import co.ke.xently.expense.tracker.data.WorkspaceCache
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.ExpenseCategory
import co.ke.xently.expense.tracker.model.Partner
import co.ke.xently.expense.tracker.model.PartnerLedgerSummary
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.ProjectInvitation
import co.ke.xently.expense.tracker.model.ProjectMemberRole
import co.ke.xently.expense.tracker.model.ProjectMembership
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.model.SeasonRevenueCalculation
import co.ke.xently.expense.tracker.model.ServerEvent
import co.ke.xently.expense.tracker.model.TranchePayment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

enum class WorkspacePhase {
    CREDENTIALS,
    REGISTRATION,
    PROJECTS,
    PROJECT
}

enum class ThemePreference {
    SYSTEM,
    LIGHT,
    DARK
}

enum class NavigationTab {
    DASHBOARD,
    EXPENSES,
    PARTNERS,
    REVENUE_SPLIT,
    NOTIFICATIONS,
    INVITATIONS
}

enum class WorkspaceForm {
    EXPENSE,
    TRANCHE
}

enum class WorkspaceMessage {
    PROJECT_CREATED,
    INVITATION_SENT,
    EXPENSE_SAVED,
    TRANCHE_SAVED
}

sealed interface WorkspaceIssue {
    data object CredentialsRequired : WorkspaceIssue
    data class SignInFailed(val reason: String?) : WorkspaceIssue
    data object ProjectRequired : WorkspaceIssue
    data object ProfileRequired : WorkspaceIssue
    data object PayoutValuesRequired : WorkspaceIssue
    data class RequestFailed(val statusCode: Int?, val message: String? = null) : WorkspaceIssue
}

data class ProjectWorkspaceState(
    val phase: WorkspacePhase = WorkspacePhase.CREDENTIALS,
    val accessToken: String = "",
    val profile: ProjectUser? = null,
    val defaultUsername: String = "",
    val defaultDisplayName: String = "",
    val projects: List<Project> = emptyList(),
    val selectedProjectId: Uuid? = null,
    val memberships: List<Pair<ProjectMembership, ProjectUser>> = emptyList(),
    val invitations: List<ProjectInvitation> = emptyList(),
    val expenses: List<Expense> = emptyList(),
    val tranches: List<TranchePayment> = emptyList(),
    val selectedTab: NavigationTab = NavigationTab.DASHBOARD,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val error: WorkspaceIssue? = null,
    val message: WorkspaceMessage? = null,
    val activeForm: WorkspaceForm? = null,
    val grossPayout: String = "",
    val harvestCosts: String = "",
    val revenueCalculation: SeasonRevenueCalculation? = null
) {
    val selectedProject: Project? get() = projects.firstOrNull { it.id == selectedProjectId }
    val isProjectOwner: Boolean
        get() = memberships.any {
            it.first.userId == profile?.id && it.first.role == ProjectMemberRole.OWNER
        }
    val partners: List<Partner>
        get() = memberships.map { [_, user] ->
            Partner(id = user.id, name = user.displayName, email = user.email)
        }
    val partnerSummaries: List<PartnerLedgerSummary>
        get() = LedgerCalculator.computePartnerSummaries(
            expenses = expenses,
            tranches = tranches,
            partners = partners,
            asOfDate = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        )
    val revenueSplit
        get() = grossPayout.toDoubleOrNull()?.let { gross ->
            val costs = harvestCosts.toDoubleOrNull() ?: return@let null
            RevenueSplitCalculator.calculate(gross, costs, partnerSummaries)
        }
}

sealed interface ProjectWorkspaceEvent {
    data class Connect(val accessToken: String) : ProjectWorkspaceEvent
    data object SignInWithOAuth : ProjectWorkspaceEvent
    data object RestoreOAuthSession : ProjectWorkspaceEvent
    data class Register(val username: String, val displayName: String) : ProjectWorkspaceEvent
    data class CreateProject(
        val name: String,
        val description: String,
        val expenseCategories: List<String> = emptyList()
    ) : ProjectWorkspaceEvent

    data class SelectProject(val projectId: Uuid) : ProjectWorkspaceEvent
    data object BackToProjects : ProjectWorkspaceEvent
    data object ReturnToProject : ProjectWorkspaceEvent
    data class InvitePartner(val username: String) : ProjectWorkspaceEvent
    data class RespondToInvitation(val invitationId: Uuid, val accept: Boolean) :
        ProjectWorkspaceEvent

    data class CreateExpense(
        val title: String,
        val category: ExpenseCategory,
        val amount: Double,
        val date: LocalDate,
        val payingPartnerId: Uuid,
        val notes: String,
        val categoryName: String? = null
    ) : ProjectWorkspaceEvent

    data class DeleteExpense(val expenseId: Uuid) : ProjectWorkspaceEvent
    data class CreateTranche(
        val amount: Double,
        val date: LocalDate,
        val referenceNumber: String,
        val notes: String
    ) : ProjectWorkspaceEvent

    data class SelectTab(val tab: NavigationTab) : ProjectWorkspaceEvent
    data object OpenExpenseForm : ProjectWorkspaceEvent
    data object OpenTrancheForm : ProjectWorkspaceEvent
    data object DismissForm : ProjectWorkspaceEvent
    data class SetTheme(val preference: ThemePreference) : ProjectWorkspaceEvent
    data class UpdateRevenue(val grossPayout: String, val harvestCosts: String) :
        ProjectWorkspaceEvent

    data object CalculateRevenueSplit : ProjectWorkspaceEvent
    data object Refresh : ProjectWorkspaceEvent
    data object DismissMessage : ProjectWorkspaceEvent
    data object Disconnect : ProjectWorkspaceEvent
}

class ProjectWorkspaceViewModel(
    private val api: ProjectApi,
    private val cache: WorkspaceCache = InMemoryWorkspaceCache(),
    private val themePreferenceStore: ThemePreferenceStore? = null,
    private val oauthClient: OAuthClient? = null,
    private val tokenStore: AuthTokenStore = InMemoryAuthTokenStore(),
    private val selectedProjectStore: SelectedProjectStore = InMemorySelectedProjectStore()
) : ViewModel() {
    val state: StateFlow<ProjectWorkspaceState>
        field = MutableStateFlow(ProjectWorkspaceState())

    private var snapshotObservationJob: Job? = null
    private var sseSubscriptionJob: Job? = null

    init {
        themePreferenceStore?.let { store ->
            viewModelScope.launch {
                store.preference.collect { saved ->
                    state.update { it.copy(themePreference = saved.toThemePreference()) }
                }
            }
        }
    }

    fun onEvent(event: ProjectWorkspaceEvent) {
        when (event) {
            is ProjectWorkspaceEvent.Connect -> connect(accessToken = event.accessToken)

            ProjectWorkspaceEvent.SignInWithOAuth -> signInWithOAuth()
            ProjectWorkspaceEvent.RestoreOAuthSession -> restoreOAuthSession()

            is ProjectWorkspaceEvent.Register -> register(
                username = event.username,
                displayName = event.displayName
            )
            is ProjectWorkspaceEvent.CreateProject -> createProject(
                name = event.name,
                description = event.description,
                expenseCategories = event.expenseCategories
            )

            is ProjectWorkspaceEvent.SelectProject -> selectProject(projectId = event.projectId)
            ProjectWorkspaceEvent.BackToProjects -> state.update {
                it.copy(phase = WorkspacePhase.PROJECTS, activeForm = null)
            }

            ProjectWorkspaceEvent.ReturnToProject -> state.update {
                if (it.phase == WorkspacePhase.PROJECTS && it.selectedProjectId != null) {
                    it.copy(phase = WorkspacePhase.PROJECT, activeForm = null)
                } else it
            }

            is ProjectWorkspaceEvent.InvitePartner -> invitePartner(event.username)
            is ProjectWorkspaceEvent.RespondToInvitation -> respondToInvitation(
                invitationId = event.invitationId,
                accept = event.accept
            )

            is ProjectWorkspaceEvent.CreateExpense -> createExpense(event)
            is ProjectWorkspaceEvent.DeleteExpense -> deleteExpense(event.expenseId)
            is ProjectWorkspaceEvent.CreateTranche -> createTranche(event)
            is ProjectWorkspaceEvent.SelectTab -> state.update { it.copy(selectedTab = event.tab) }
            ProjectWorkspaceEvent.OpenExpenseForm -> state.update {
                if (it.phase == WorkspacePhase.PROJECT) it.copy(activeForm = WorkspaceForm.EXPENSE) else it
            }

            ProjectWorkspaceEvent.OpenTrancheForm -> state.update {
                if (it.phase == WorkspacePhase.PROJECT) it.copy(activeForm = WorkspaceForm.TRANCHE) else it
            }

            ProjectWorkspaceEvent.DismissForm -> state.update { it.copy(activeForm = null) }
            is ProjectWorkspaceEvent.SetTheme -> {
                state.update { it.copy(themePreference = event.preference) }
                themePreferenceStore?.let { store ->
                    viewModelScope.launch { store.save(event.preference.toSavedThemePreference()) }
                }
            }

            is ProjectWorkspaceEvent.UpdateRevenue -> state.update {
                it.copy(
                    grossPayout = event.grossPayout,
                    harvestCosts = event.harvestCosts,
                    revenueCalculation = null
                )
            }

            ProjectWorkspaceEvent.CalculateRevenueSplit -> calculateRevenueSplit()
            ProjectWorkspaceEvent.Refresh -> refresh()
            ProjectWorkspaceEvent.DismissMessage -> state.update {
                it.copy(
                    message = null,
                    error = null
                )
            }

            ProjectWorkspaceEvent.Disconnect -> {
                stopProjectRealtimeSync()
                val userId = state.value.profile?.id
                viewModelScope.launch {
                    tokenStore.clear()
                    api.clearAuthCache()
                    runCatching { cache.clearAll() }
                    runCatching { selectedProjectStore.clear(userId) }
                    oauthClient?.signOut()
                }
                state.value =
                    ProjectWorkspaceState(themePreference = state.value.themePreference)
            }
        }
    }

    private fun signInWithOAuth() {
        val client = oauthClient ?: run {
            state.update { it.copy(error = WorkspaceIssue.CredentialsRequired) }
            return
        }
        launchRequest {
            val token = client.signIn().getOrElse { error ->
                state.update { it.copy(error = WorkspaceIssue.SignInFailed(error.message)) }
                return@launchRequest
            }
            val normalizedToken = token.trim()
            if (normalizedToken.isBlank()) {
                state.update { it.copy(error = WorkspaceIssue.CredentialsRequired) }
                return@launchRequest
            }
            connectInternal(token = normalizedToken)
        }
    }

    private fun restoreOAuthSession() {
        val client = oauthClient ?: return
        viewModelScope.launch {
            val token = client.restoreSession()
            if (token != null) {
                connect(accessToken = token)
            } else {
                val errorState = client.sessionState.value as? OAuthSessionState.Error
                if (errorState != null) {
                    state.update { it.copy(error = WorkspaceIssue.SignInFailed(errorState.message)) }
                }
            }
        }
    }

    private fun connect(accessToken: String) {
        val token = accessToken.trim()
        if (token.isBlank()) {
            state.update { it.copy(error = WorkspaceIssue.CredentialsRequired) }
            return
        }
        launchRequest {
            connectInternal(token = token)
        }
    }

    private suspend fun connectInternal(token: String) {
        state.update { it.copy(accessToken = token, error = null) }
        tokenStore.save(token)
        api.clearAuthCache()
        try {
            val profile = api.getProfile()
            state.update { it.copy(profile = profile) }
            loadWorkspace()
        } catch (failure: ApiException) {
            if (failure.statusCode == 404) {
                val oidcProfile = oauthClient?.currentUserProfile()
                val defaultUsername = oidcProfile?.username?.trim()?.lowercase().orEmpty()
                val defaultDisplayName = oidcProfile?.displayName?.trim().orEmpty()
                if (defaultUsername.isNotBlank() && defaultDisplayName.isNotBlank()) {
                    val autoRegistered = try {
                        api.register(defaultUsername, defaultDisplayName)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: ApiException) {
                        null
                    }
                    if (autoRegistered != null) {
                        state.update { it.copy(profile = autoRegistered) }
                        loadWorkspace()
                        return
                    }
                }
                state.update {
                    it.copy(
                        phase = WorkspacePhase.REGISTRATION,
                        defaultUsername = defaultUsername,
                        defaultDisplayName = defaultDisplayName
                    )
                }
            } else {
                throw failure
            }
        }
    }

    private fun register(username: String, displayName: String) = launchRequest {
        val profile = api.register(
            username.trim(),
            displayName.trim()
        )
        state.update { it.copy(profile = profile) }
        loadWorkspace()
    }

    private suspend fun loadWorkspace(preferredProjectId: Uuid? = state.value.selectedProjectId) {
        val projects = api.getProjects().projects
        val invitations = api.getInvitations()
        val userId = state.value.profile?.id
        val persistedProjectId = if (preferredProjectId != null || userId == null) null else {
            try {
                selectedProjectStore.read(userId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
        }
        val candidateProjectId = preferredProjectId ?: persistedProjectId
        val automaticProjectId = projects.singleOrNull()?.id
        val selectedId =
            candidateProjectId?.takeIf { id -> projects.any { it.id == id } }
                ?: automaticProjectId
        if (userId != null) {
            try {
                if (selectedId != null) {
                    selectedProjectStore.save(userId, selectedId)
                } else if (persistedProjectId != null) {
                    selectedProjectStore.clear(userId)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Best-effort persistence; do not fail workspace load.
            }
        }
        state.update {
            it.copy(
                projects = projects,
                invitations = invitations,
                selectedProjectId = selectedId,
                memberships = if (selectedId == it.selectedProjectId) it.memberships else emptyList(),
                expenses = if (selectedId == it.selectedProjectId) it.expenses else emptyList(),
                tranches = if (selectedId == it.selectedProjectId) it.tranches else emptyList(),
                phase = if (selectedId == null) WorkspacePhase.PROJECTS else WorkspacePhase.PROJECT
            )
        }
        if (selectedId != null) loadProjectData(selectedId)
    }

    private fun createProject(name: String, description: String, expenseCategories: List<String>) =
        launchRequest {
            val project = api.createProject(
                name.trim(),
                description.trim(),
                expenseCategories.map(String::trim)
            )
            state.update { it.copy(message = WorkspaceMessage.PROJECT_CREATED) }
            loadWorkspace(preferredProjectId = project.id)
        }

    private fun selectProject(projectId: Uuid) {
        if (state.value.projects.none { it.id == projectId }) return
        state.value.profile?.id?.let { userId ->
            viewModelScope.launch {
                try {
                    selectedProjectStore.save(userId, projectId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // Best-effort persistence; do not fail project selection.
                }
            }
        }
        state.update {
            it.copy(
                selectedProjectId = projectId,
                memberships = emptyList(),
                expenses = emptyList(),
                tranches = emptyList(),
                phase = WorkspacePhase.PROJECT,
                activeForm = null
            )
        }
        startProjectRealtimeSync(projectId)
        launchRequest { loadProjectData(projectId) }
    }

    private fun startProjectRealtimeSync(projectId: Uuid) {
        snapshotObservationJob?.cancel()
        snapshotObservationJob = viewModelScope.launch {
            cache.observe(projectId).collect { snapshot ->
                if (snapshot == null) return@collect
                state.update { current ->
                    if (current.selectedProjectId != projectId) current else current.copy(
                        memberships = snapshot.members.map { it.membership to it.user },
                        expenses = snapshot.expenses.sortedByDescending(Expense::transactionDate),
                        tranches = snapshot.tranches,
                        phase = WorkspacePhase.PROJECT
                    )
                }
            }
        }
        sseSubscriptionJob?.cancel()
        sseSubscriptionJob = viewModelScope.launch {
            while (isActive) {
                try {
                    api.observeProjectEvents(projectId).collect { event ->
                        applyServerEventToCache(projectId = projectId, event = event)
                    }
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    if (failure is ApiException && failure.statusCode in listOf(401, 403, 404)) {
                        break
                    }
                    delay(3.seconds)
                }
            }
        }
    }

    private fun stopProjectRealtimeSync() {
        snapshotObservationJob?.cancel()
        snapshotObservationJob = null
        sseSubscriptionJob?.cancel()
        sseSubscriptionJob = null
    }

    private suspend fun applyServerEventToCache(projectId: Uuid, event: ServerEvent) {
        val currentState = state.value
        val existing = try {
            cache.read(projectId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        } ?: currentState.selectedProject?.takeIf { it.id == projectId }?.let { project ->
            CachedProjectSnapshot(
                project = project,
                members = currentState.memberships.map { [membership, user] ->
                    CachedProjectMember(membership = membership, user = user)
                },
                expenses = currentState.expenses,
                tranches = currentState.tranches
            )
        } ?: return

        val updated = when (event) {
            is ServerEvent.ExpenseCreated -> {
                val mergedExpenses = (existing.expenses.filterNot { it.id == event.expense.id } + event.expense)
                    .sortedByDescending(Expense::transactionDate)
                existing.copy(expenses = mergedExpenses)
            }

            is ServerEvent.ExpenseDeleted -> {
                existing.copy(expenses = existing.expenses.filterNot { it.id == event.expenseId })
            }

            is ServerEvent.TranchePaymentRecorded -> {
                val mergedTranches = listOf(event.payment) +
                    existing.tranches.filterNot { it.id == event.payment.id }
                existing.copy(tranches = mergedTranches)
            }

            is ServerEvent.NotificationDispatched -> existing
        }

        try {
            cache.write(updated)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Ignore transient local DB write errors for background SSE events.
        }
    }

    private suspend fun loadProjectData(projectId: Uuid) {
        if (snapshotObservationJob == null || state.value.selectedProjectId == projectId) {
            if (snapshotObservationJob?.isActive != true) {
                startProjectRealtimeSync(projectId)
            }
        }
        val cached = try {
            cache.read(projectId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        if (cached != null) {
            state.update {
                if (it.selectedProjectId != projectId) it else it.copy(
                    memberships = cached.members.map { member -> member.membership to member.user },
                    expenses = cached.expenses.sortedByDescending(Expense::transactionDate),
                    tranches = cached.tranches,
                    phase = WorkspacePhase.PROJECT
                )
            }
        }
        val members = api.getMembers(projectId = projectId)
        val expenses = api.getExpenses(projectId = projectId)
        val tranches = api.getTranches(projectId = projectId)
        val project = state.value.projects.firstOrNull { it.id == projectId } ?: cached?.project
        if (project != null) {
            val snapshot = CachedProjectSnapshot(
                project = project,
                members = members.map { member ->
                    CachedProjectMember(membership = member.membership, user = member.user)
                },
                expenses = expenses.sortedByDescending(Expense::transactionDate),
                tranches = tranches
            )
            try {
                cache.write(snapshot)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Fall back to direct state update below if cache write fails.
            }
        }
        state.update {
            if (it.selectedProjectId != projectId) it else it.copy(
                memberships = members.map { member -> member.membership to member.user },
                expenses = expenses.sortedByDescending(Expense::transactionDate),
                tranches = tranches,
                phase = WorkspacePhase.PROJECT,
            )
        }
    }

    private fun invitePartner(username: String) {
        if (state.value.selectedProjectId == null) {
            state.update { it.copy(error = WorkspaceIssue.ProjectRequired) }
            return
        }
        launchRequest {
            val current = state.value
            val projectId = current.selectedProjectId ?: return@launchRequest
            api.invite(
                projectId = projectId,
                username = username.trim(),
            )
            state.update { it.copy(message = WorkspaceMessage.INVITATION_SENT) }
        }
    }

    private fun respondToInvitation(invitationId: Uuid, accept: Boolean) = launchRequest {
        api.respondToInvitation(
            invitationId = invitationId,
            accept = accept,
        )
        loadWorkspace()
    }

    private fun createExpense(event: ProjectWorkspaceEvent.CreateExpense) {
        if (state.value.selectedProjectId == null) {
            state.update { it.copy(error = WorkspaceIssue.ProjectRequired) }
            return
        }
        launchRequest {
            val current = state.value
            val projectId = current.selectedProjectId ?: return@launchRequest
            val saved = api.createExpense(
                projectId = projectId,
                payload = CreateExpensePayload(
                    title = event.title.trim(),
                    category = event.category.name,
                    categoryName = event.categoryName?.trim()?.takeIf(String::isNotEmpty),
                    totalAmount = event.amount,
                    transactionDate = event.date.toString(),
                    payingPartnerId = event.payingPartnerId,
                    notes = event.notes.trim(),
                ),
            )
            state.update {
                it.copy(
                    expenses = (it.expenses + saved).sortedByDescending(Expense::transactionDate),
                    message = WorkspaceMessage.EXPENSE_SAVED
                )
            }
            saveSnapshot(projectId)
        }
    }

    private fun deleteExpense(expenseId: Uuid) {
        if (state.value.selectedProjectId == null) {
            state.update { it.copy(error = WorkspaceIssue.ProjectRequired) }
            return
        }
        launchRequest {
            val current = state.value
            val projectId = current.selectedProjectId ?: return@launchRequest
            api.deleteExpense(
                projectId = projectId,
                expenseId = expenseId,
            )
            state.update { it.copy(expenses = it.expenses.filterNot { expense -> expense.id == expenseId }) }
            saveSnapshot(projectId)
        }
    }

    private fun createTranche(event: ProjectWorkspaceEvent.CreateTranche) {
        if (state.value.selectedProjectId == null) {
            state.update { it.copy(error = WorkspaceIssue.ProjectRequired) }
            return
        }
        if (state.value.profile == null) {
            state.update { it.copy(error = WorkspaceIssue.ProfileRequired) }
            return
        }
        launchRequest {
            val current = state.value
            val projectId = current.selectedProjectId ?: return@launchRequest
            val userId = current.profile?.id ?: return@launchRequest
            val saved = api.createTranche(
                projectId = projectId,
                payload = CreateTranchePayload(
                    partnerId = userId,
                    amount = event.amount,
                    paymentDate = event.date.toString(),
                    referenceNumber = event.referenceNumber.trim(),
                    notes = event.notes.trim(),
                ),
            )
            state.update {
                it.copy(
                    tranches = listOf(saved) + it.tranches,
                    message = WorkspaceMessage.TRANCHE_SAVED
                )
            }
            saveSnapshot(projectId = projectId)
        }
    }

    private suspend fun saveSnapshot(projectId: Uuid) {
        val current = state.value
        val project = current.selectedProject?.takeIf { it.id == projectId } ?: return
        try {
            cache.write(
                CachedProjectSnapshot(
                    project = project,
                    members = current.memberships.map { [membership, user] ->
                        CachedProjectMember(membership = membership, user = user)
                    },
                    expenses = current.expenses,
                    tranches = current.tranches
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // A cache write must not turn a successful server write into a reported failure.
        }
    }

    private fun refresh() {
        val current = state.value
        if (current.profile == null || current.isRefreshing) return
        launchRequest(isRefreshing = true) {
            try {
                cache.clearAll()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Continue refresh even if local cache clearance fails.
            }
            loadWorkspace()
        }
    }

    private fun calculateRevenueSplit() {
        val current = state.value
        val projectId = current.selectedProjectId
        if (projectId == null) {
            state.update { it.copy(error = WorkspaceIssue.ProjectRequired) }
            return
        }
        val grossPayout = current.grossPayout.toDoubleOrNull()
        val harvestCosts = current.harvestCosts.toDoubleOrNull()
        if (grossPayout == null || harvestCosts == null || !grossPayout.isFinite() || !harvestCosts.isFinite() ||
            grossPayout < 0 || harvestCosts < 0
        ) {
            state.update { it.copy(error = WorkspaceIssue.PayoutValuesRequired) }
            return
        }
        launchRequest {
            val calculation = api.calculateRevenueSplit(
                projectId = projectId,
                payload = RevenueSplitPayload(
                    grossFactoryPayout = grossPayout,
                    harvestOperationsExpenses = harvestCosts,
                ),
            )
            state.update { it.copy(revenueCalculation = calculation) }
        }
    }

    private fun launchRequest(isRefreshing: Boolean = false, block: suspend () -> Unit) {
        viewModelScope.launch {
            state.update {
                it.copy(
                    isLoading = true,
                    isRefreshing = it.isRefreshing || isRefreshing,
                    error = null,
                    message = null
                )
            }
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (failure is ApiException && failure.statusCode == 401) {
                    stopProjectRealtimeSync()
                    tokenStore.clear()
                    api.clearAuthCache()
                    state.update {
                        ProjectWorkspaceState(
                            phase = WorkspacePhase.CREDENTIALS,
                            themePreference = it.themePreference,
                            error = WorkspaceIssue.CredentialsRequired
                        )
                    }
                } else {
                    val issue = WorkspaceIssue.RequestFailed(
                        statusCode = (failure as? ApiException)?.statusCode,
                        message = (failure as? ApiException)?.message ?: failure.message
                    )
                    state.update { it.copy(error = issue) }
                }
            } finally {
                state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = !isRefreshing && it.isRefreshing
                    )
                }
            }
        }
    }

}

private fun SavedThemePreference.toThemePreference(): ThemePreference = when (this) {
    SavedThemePreference.SYSTEM -> ThemePreference.SYSTEM
    SavedThemePreference.LIGHT -> ThemePreference.LIGHT
    SavedThemePreference.DARK -> ThemePreference.DARK
}

private fun ThemePreference.toSavedThemePreference(): SavedThemePreference = when (this) {
    ThemePreference.SYSTEM -> SavedThemePreference.SYSTEM
    ThemePreference.LIGHT -> SavedThemePreference.LIGHT
    ThemePreference.DARK -> SavedThemePreference.DARK
}
package co.ke.xently.expense.tracker

import androidx.lifecycle.ViewModelStore
import co.ke.xently.expense.tracker.auth.OAuthClient
import co.ke.xently.expense.tracker.auth.OAuthSessionState
import co.ke.xently.expense.tracker.auth.OidcUserProfile
import co.ke.xently.expense.tracker.auth.parseOidcUserProfileFromIdToken
import co.ke.xently.expense.tracker.data.ApiException
import co.ke.xently.expense.tracker.data.CachedProjectMember
import co.ke.xently.expense.tracker.data.CachedProjectSnapshot
import co.ke.xently.expense.tracker.data.CreateExpensePayload
import co.ke.xently.expense.tracker.data.CreateTranchePayload
import co.ke.xently.expense.tracker.data.InMemoryAuthTokenStore
import co.ke.xently.expense.tracker.data.InMemorySelectedProjectStore
import co.ke.xently.expense.tracker.data.InMemoryWorkspaceCache
import co.ke.xently.expense.tracker.data.ProjectApi
import co.ke.xently.expense.tracker.data.ProjectMemberResponse
import co.ke.xently.expense.tracker.data.RevenueSplitPayload
import co.ke.xently.expense.tracker.data.StoredAuthTokens
import co.ke.xently.expense.tracker.data.WorkspaceCache
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.ExpenseCategory
import co.ke.xently.expense.tracker.model.MyProjectsResponse
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.ProjectInvitation
import co.ke.xently.expense.tracker.model.ProjectInvitationStatus
import co.ke.xently.expense.tracker.model.ProjectMemberRole
import co.ke.xently.expense.tracker.model.ProjectMembership
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.model.SeasonRevenueCalculation
import co.ke.xently.expense.tracker.model.ServerEvent
import co.ke.xently.expense.tracker.model.TranchePayment
import co.ke.xently.expense.tracker.viewmodel.NavigationTab
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceEvent
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceViewModel
import co.ke.xently.expense.tracker.viewmodel.WorkspaceForm
import co.ke.xently.expense.tracker.viewmodel.WorkspaceIssue
import co.ke.xently.expense.tracker.viewmodel.WorkspacePhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalCoroutinesApi::class)
class ProjectWorkspaceViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun oauthSignInRestoreAndDisconnectManageWorkspaceSession() {
        val projectId = Uuid.generateV7()
        val api = FakeProjectApi().apply { projects += project(projectId) }
        val oauth = FakeOAuthClient(
            restoredToken = null,
            signInResult = Result.success("oauth-access-token")
        )
        val viewModel = ProjectWorkspaceViewModel(api, oauthClient = oauth)

        viewModel.onEvent(ProjectWorkspaceEvent.RestoreOAuthSession)
        assertEquals(WorkspacePhase.CREDENTIALS, viewModel.state.value.phase)

        viewModel.onEvent(ProjectWorkspaceEvent.SignInWithOAuth)
        assertEquals(WorkspacePhase.PROJECT, viewModel.state.value.phase)
        assertEquals("oauth-access-token", viewModel.state.value.accessToken)
        assertEquals(projectId, viewModel.state.value.selectedProjectId)

        viewModel.onEvent(ProjectWorkspaceEvent.Disconnect)
        assertTrue(oauth.signedOutCalled)
        assertEquals(WorkspacePhase.CREDENTIALS, viewModel.state.value.phase)
        assertEquals("", viewModel.state.value.accessToken)
    }

    @Test
    fun oauthSessionRestoreConnectsAutomaticallyAndFailureReportsCredentialsError() {
        val projectId = Uuid.generateV7()
        val api = FakeProjectApi().apply { projects += project(projectId) }
        val restoredClient = FakeOAuthClient(restoredToken = "restored-jwt")
        val restoredViewModel = ProjectWorkspaceViewModel(api, oauthClient = restoredClient)
        restoredViewModel.onEvent(ProjectWorkspaceEvent.RestoreOAuthSession)
        assertEquals(WorkspacePhase.PROJECT, restoredViewModel.state.value.phase)
        assertEquals("restored-jwt", restoredViewModel.state.value.accessToken)

        val failingClient = FakeOAuthClient(
            signInResult = Result.failure(IllegalStateException("Cancelled"))
        )
        val failingViewModel = ProjectWorkspaceViewModel(api, oauthClient = failingClient)
        failingViewModel.onEvent(ProjectWorkspaceEvent.SignInWithOAuth)
        assertEquals(WorkspacePhase.CREDENTIALS, failingViewModel.state.value.phase)
        assertEquals(WorkspaceIssue.SignInFailed("Cancelled"), failingViewModel.state.value.error)
    }

    @Test
    fun unauthorizedRequestClearsStoredTokensAndPromptsUserToLogIn() {
        val projectId = Uuid.generateV7()
        val api = FakeProjectApi().apply { projects += project(projectId) }
        val tokenStore = InMemoryAuthTokenStore(
            StoredAuthTokens(accessToken = TOKEN, refreshToken = "refresh-token")
        )
        val viewModel = ProjectWorkspaceViewModel(api, tokenStore = tokenStore)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        assertEquals(WorkspacePhase.PROJECT, viewModel.state.value.phase)

        api.failWithUnauthorized = true
        viewModel.onEvent(ProjectWorkspaceEvent.Refresh)

        assertEquals(WorkspacePhase.CREDENTIALS, viewModel.state.value.phase)
        assertEquals("", viewModel.state.value.accessToken)
        assertNull(viewModel.state.value.profile)
        assertNull(viewModel.state.value.selectedProjectId)
        assertEquals(WorkspaceIssue.CredentialsRequired, viewModel.state.value.error)
    }

    @Test
    fun formEventsOpenAndDismissTheSharedExpenseAndPaymentForms() {
        val api = FakeProjectApi().apply { projects += project(Uuid.generateV7()) }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))

        viewModel.onEvent(ProjectWorkspaceEvent.OpenExpenseForm)
        assertEquals(WorkspaceForm.EXPENSE, viewModel.state.value.activeForm)

        viewModel.onEvent(ProjectWorkspaceEvent.OpenTrancheForm)
        assertEquals(WorkspaceForm.TRANCHE, viewModel.state.value.activeForm)

        viewModel.onEvent(ProjectWorkspaceEvent.DismissForm)
        assertNull(viewModel.state.value.activeForm)

        viewModel.onEvent(ProjectWorkspaceEvent.OpenExpenseForm)
        viewModel.onEvent(ProjectWorkspaceEvent.BackToProjects)
        assertNull(viewModel.state.value.activeForm)
    }

    @Test
    fun refreshHasSeparateProgressAndIgnoresDuplicateRefreshes() {
        val api = FakeProjectApi().apply { projects += project(Uuid.generateV7()) }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        assertFalse(viewModel.state.value.isRefreshing)

        val refreshGate = CompletableDeferred<Unit>()
        api.getProjectsGate = refreshGate
        viewModel.onEvent(ProjectWorkspaceEvent.Refresh)

        assertTrue(viewModel.state.value.isRefreshing)
        assertEquals(2, api.getProjectsCalls)
        viewModel.onEvent(ProjectWorkspaceEvent.Refresh)
        assertEquals(2, api.getProjectsCalls)

        refreshGate.complete(Unit)

        assertFalse(viewModel.state.value.isRefreshing)
    }

    @Test
    fun requestErrorsCanBeDismissedAndReportedAgain() {
        val api = FakeProjectApi().apply {
            projects += project(Uuid.generateV7())
            failMemberLoad = true
        }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        assertEquals(WorkspaceIssue.RequestFailed(503, "Unavailable"), viewModel.state.value.error)

        viewModel.onEvent(ProjectWorkspaceEvent.DismissMessage)
        assertNull(viewModel.state.value.error)

        viewModel.onEvent(ProjectWorkspaceEvent.Refresh)

        assertEquals(WorkspaceIssue.RequestFailed(503, "Unavailable"), viewModel.state.value.error)
        assertFalse(viewModel.state.value.isRefreshing)
    }

    @Test
    fun clearingViewModelCancelsSuspendedRequestWithoutShowingAnError() {
        val api = FakeProjectApi().apply { getProfileGate = CompletableDeferred() }
        val viewModel = ProjectWorkspaceViewModel(api)
        val viewModelStore = ViewModelStore()
        viewModelStore.put("workspace", viewModel)

        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        assertTrue(viewModel.state.value.isLoading)

        viewModelStore.clear()

        assertTrue(api.profileRequestCancelled)
        assertNull(viewModel.state.value.error)
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun cancellationDuringCacheReadIsNotReportedAsARequestFailure() {
        val api = FakeProjectApi().apply { projects += project(Uuid.generateV7()) }
        val cache = object : WorkspaceCache {
            override fun observe(projectId: Uuid): Flow<CachedProjectSnapshot?> = emptyFlow()

            override suspend fun read(projectId: Uuid): CachedProjectSnapshot? {
                throw CancellationException("cache read cancelled")
            }

            override suspend fun write(snapshot: CachedProjectSnapshot) = Unit

            override suspend fun clear(projectId: Uuid) = Unit

            override suspend fun clearAll() = Unit
        }
        val viewModel = ProjectWorkspaceViewModel(api, cache)

        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))

        assertNull(viewModel.state.value.error)
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun cancellationDuringCacheWriteIsNotReportedAsARequestFailure() {
        val api = FakeProjectApi().apply { projects += project(Uuid.generateV7()) }
        val cache = object : WorkspaceCache {
            override fun observe(projectId: Uuid): Flow<CachedProjectSnapshot?> = emptyFlow()

            override suspend fun read(projectId: Uuid): CachedProjectSnapshot? = null

            override suspend fun write(snapshot: CachedProjectSnapshot) {
                throw CancellationException("cache write cancelled")
            }

            override suspend fun clear(projectId: Uuid) = Unit

            override suspend fun clearAll() = Unit
        }
        val viewModel = ProjectWorkspaceViewModel(api, cache)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))

        viewModel.onEvent(
            ProjectWorkspaceEvent.CreateExpense(
                title = "Seed delivery",
                category = ExpenseCategory.SEEDLINGS,
                amount = 100.0,
                date = LocalDate(2026, 5, 1),
                payingPartnerId = USER.id,
                notes = ""
            )
        )

        assertEquals(EXPENSE_ID, viewModel.state.value.expenses.single().id)
        assertNull(viewModel.state.value.error)
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun singleProjectIsSelectedAutomatically() {
        val projectOnlyId = Uuid.generateV7()
        val api = FakeProjectApi().apply { projects += project(projectOnlyId) }
        val viewModel = ProjectWorkspaceViewModel(api)

        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))

        assertEquals(WorkspacePhase.PROJECT, viewModel.state.value.phase)
        assertEquals(projectOnlyId, viewModel.state.value.selectedProjectId)
        assertEquals(listOf(projectOnlyId), api.loadedProjectIds)
    }

    @Test
    fun noProjectsShowsProjectCreationAndInvitationState() {
        val viewModel = ProjectWorkspaceViewModel(FakeProjectApi())

        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))

        assertEquals(WorkspacePhase.PROJECTS, viewModel.state.value.phase)
        assertNull(viewModel.state.value.selectedProjectId)
        assertEquals(emptyList(), viewModel.state.value.projects)
    }

    @Test
    fun multipleProjectsRequireExplicitSelectionAndLoadOnlyChosenProject() {
        val projectOneId = Uuid.generateV7()
        val projectTwoId = Uuid.generateV7()
        val expenseOneId = Uuid.generateV7()
        val expenseTwoId = Uuid.generateV7()
        val api = FakeProjectApi().apply {
            projects += project(projectOneId)
            projects += project(projectTwoId)
            expensesByProject[projectOneId] = listOf(expense(expenseOneId))
            expensesByProject[projectTwoId] = listOf(expense(expenseTwoId))
        }
        val viewModel = ProjectWorkspaceViewModel(api)

        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        assertEquals(WorkspacePhase.PROJECTS, viewModel.state.value.phase)
        assertNull(viewModel.state.value.selectedProjectId)

        viewModel.onEvent(ProjectWorkspaceEvent.SelectProject(projectTwoId))

        assertEquals(projectTwoId, viewModel.state.value.selectedProjectId)
        assertEquals(listOf(expenseTwoId), viewModel.state.value.expenses.map { it.id })
        assertEquals(listOf(projectTwoId), api.loadedProjectIds)
    }

    @Test
    fun returningFromProjectSwitcherRestoresTheSameProjectAndTab() {
        val projectOneId = Uuid.generateV7()
        val projectTwoId = Uuid.generateV7()
        val api = FakeProjectApi().apply {
            projects += project(projectOneId)
            projects += project(projectTwoId)
        }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        viewModel.onEvent(ProjectWorkspaceEvent.SelectProject(projectOneId))
        viewModel.onEvent(ProjectWorkspaceEvent.SelectTab(NavigationTab.PARTNERS))
        viewModel.onEvent(ProjectWorkspaceEvent.BackToProjects)

        assertEquals(WorkspacePhase.PROJECTS, viewModel.state.value.phase)
        assertEquals(projectOneId, viewModel.state.value.selectedProjectId)

        viewModel.onEvent(ProjectWorkspaceEvent.ReturnToProject)

        assertEquals(WorkspacePhase.PROJECT, viewModel.state.value.phase)
        assertEquals(projectOneId, viewModel.state.value.selectedProjectId)
        assertEquals(NavigationTab.PARTNERS, viewModel.state.value.selectedTab)
    }

    @Test
    fun returningWithoutAnActiveProjectKeepsTheProjectSelectionScreen() {
        val viewModel = ProjectWorkspaceViewModel(FakeProjectApi())
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))

        viewModel.onEvent(ProjectWorkspaceEvent.ReturnToProject)

        assertEquals(WorkspacePhase.PROJECTS, viewModel.state.value.phase)
        assertNull(viewModel.state.value.selectedProjectId)
    }

    @Test
    fun creatingProjectFromSwitcherOpensTheNewProject() {
        val api = FakeProjectApi().apply { projects += project(Uuid.generateV7()) }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        viewModel.onEvent(ProjectWorkspaceEvent.BackToProjects)

        viewModel.onEvent(ProjectWorkspaceEvent.CreateProject("New project", "", listOf("Tools")))

        assertEquals(WorkspacePhase.PROJECT, viewModel.state.value.phase)
        assertEquals(CREATED_PROJECT_ID, viewModel.state.value.selectedProjectId)
        assertEquals(listOf("Tools"), viewModel.state.value.selectedProject?.expenseCategories)
    }

    @Test
    fun projectCategoriesAreSentAndUsedForNewExpenses() {
        val api = FakeProjectApi()
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        viewModel.onEvent(
            ProjectWorkspaceEvent.CreateProject(
                name = "Orchard",
                description = "",
                expenseCategories = listOf("Soil testing", "Seedlings")
            )
        )

        assertEquals(listOf("Soil testing", "Seedlings"), api.lastProjectCategories)
        assertEquals(
            listOf("Soil testing", "Seedlings"),
            viewModel.state.value.selectedProject?.expenseCategories
        )

        viewModel.onEvent(
            ProjectWorkspaceEvent.CreateExpense(
                title = "Soil sample",
                category = ExpenseCategory.MISCELLANEOUS,
                amount = 100.0,
                date = LocalDate(2026, 5, 1),
                payingPartnerId = USER.id,
                notes = "",
                categoryName = "Soil testing"
            )
        )

        assertEquals("Soil testing", api.lastExpensePayload?.categoryName)
        assertEquals("Soil testing", viewModel.state.value.expenses.single().categoryName)
    }

    @Test
    fun switchingProjectsNeverShowsPreviousProjectRecordsOnLoadFailure() {
        val projectOneId = Uuid.generateV7()
        val projectTwoId = Uuid.generateV7()
        val expenseOneId = Uuid.generateV7()
        val api = FakeProjectApi().apply {
            projects += project(projectOneId)
            projects += project(projectTwoId)
            expensesByProject[projectOneId] = listOf(expense(expenseOneId))
        }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        viewModel.onEvent(ProjectWorkspaceEvent.SelectProject(projectOneId))
        assertEquals(listOf(expenseOneId), viewModel.state.value.expenses.map { it.id })

        api.failMemberProjects += projectTwoId
        viewModel.onEvent(ProjectWorkspaceEvent.SelectProject(projectTwoId))

        assertEquals(projectTwoId, viewModel.state.value.selectedProjectId)
        assertEquals(emptyList(), viewModel.state.value.expenses)
        assertEquals(emptyList(), viewModel.state.value.memberships)
    }

    @Test
    fun acceptingInvitationLoadsNewSingleProject() {
        val api = FakeProjectApi().apply {
            invitations += invitation()
        }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))

        viewModel.onEvent(ProjectWorkspaceEvent.RespondToInvitation(INVITE_ID, accept = true))

        assertEquals(WorkspacePhase.PROJECT, viewModel.state.value.phase)
        assertEquals(PROJECT_ID, viewModel.state.value.selectedProjectId)
        assertEquals(
            ProjectInvitationStatus.ACCEPTED,
            viewModel.state.value.invitations.single().status
        )
    }

    @Test
    fun profileNotFoundOpensRegistrationBeforeLoadingProjects() {
        val api = FakeProjectApi().apply { profileNotFound = true }
        val viewModel = ProjectWorkspaceViewModel(api)

        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        assertEquals(WorkspacePhase.REGISTRATION, viewModel.state.value.phase)

        viewModel.onEvent(ProjectWorkspaceEvent.Register("new_partner", "New Partner"))

        assertEquals("new_partner", viewModel.state.value.profile?.username)
        assertEquals(WorkspacePhase.PROJECTS, viewModel.state.value.phase)
    }

    @Test
    fun cachedProjectSnapshotRemainsVisibleWhenRefreshFails() {
        val project = project(Uuid.generateV7())
        val cachedExpense = expense(Uuid.generateV7())
        val cache = InMemoryWorkspaceCache(
            listOf(
                CachedProjectSnapshot(
                    project = project,
                    members = listOf(
                        CachedProjectMember(
                            ProjectMembership(
                                project.id,
                                USER.id,
                                ProjectMemberRole.OWNER,
                                0
                            ), USER
                        )
                    ),
                    expenses = listOf(cachedExpense),
                    tranches = emptyList()
                )
            )
        )
        val api = FakeProjectApi().apply {
            projects += project
            failMemberLoad = true
        }
        val viewModel = ProjectWorkspaceViewModel(api, cache)

        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))

        assertEquals(listOf(cachedExpense.id), viewModel.state.value.expenses.map { it.id })
        assertEquals(WorkspaceIssue.RequestFailed(503, "Unavailable"), viewModel.state.value.error)
    }

    @Test
    fun financeWritesUseTheSelectedProjectAndAuthenticatedPartner() {
        val projectOneId = Uuid.generateV7()
        val projectTwoId = Uuid.generateV7()
        val api = FakeProjectApi().apply {
            projects += project(projectOneId)
            projects += project(projectTwoId)
        }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        viewModel.onEvent(ProjectWorkspaceEvent.SelectProject(projectTwoId))

        viewModel.onEvent(
            ProjectWorkspaceEvent.CreateExpense(
                title = "Seed delivery",
                category = ExpenseCategory.SEEDLINGS,
                amount = 1200.0,
                date = LocalDate(2026, 5, 1),
                payingPartnerId = USER.id,
                notes = ""
            )
        )
        viewModel.onEvent(
            ProjectWorkspaceEvent.CreateTranche(
                amount = 500.0,
                date = LocalDate(2026, 5, 2),
                referenceNumber = "receipt-1",
                notes = ""
            )
        )

        assertEquals(projectTwoId, api.lastExpenseProjectId)
        assertEquals(projectTwoId, api.lastTrancheProjectId)
        assertEquals(USER.id, api.lastTranchePayload?.partnerId)
        assertEquals(EXPENSE_ID, viewModel.state.value.expenses.single().id)
        assertEquals(TRANCHE_ID, viewModel.state.value.tranches.single().id)

        viewModel.onEvent(ProjectWorkspaceEvent.UpdateRevenue("10000", "2000"))
        viewModel.onEvent(ProjectWorkspaceEvent.CalculateRevenueSplit)

        assertEquals(projectTwoId, api.lastRevenueProjectId)
        assertEquals(10_000.0, api.lastRevenuePayload?.grossFactoryPayout)
        assertEquals(8_000.0, viewModel.state.value.revenueCalculation?.netFactoryPayout)
    }

    @Test
    fun invalidRevenueValuesAreRejectedBeforeCallingTheServer() {
        val api = FakeProjectApi().apply { projects += project(Uuid.generateV7()) }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        viewModel.onEvent(ProjectWorkspaceEvent.UpdateRevenue("-1", "10"))

        viewModel.onEvent(ProjectWorkspaceEvent.CalculateRevenueSplit)

        assertNull(api.lastRevenueProjectId)
        assertEquals(WorkspaceIssue.PayoutValuesRequired, viewModel.state.value.error)
    }

    @Test
    fun failedExpenseWriteDoesNotOptimisticallyAddRecord() {
        val api = FakeProjectApi().apply {
            projects += project(Uuid.generateV7())
            failExpenseCreation = true
        }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        viewModel.onEvent(
            ProjectWorkspaceEvent.CreateExpense(
                title = "Unauthorized write",
                category = ExpenseCategory.WEEDING,
                amount = 10.0,
                date = LocalDate(2026, 5, 1),
                payingPartnerId = USER.id,
                notes = ""
            )
        )

        assertEquals(emptyList(), viewModel.state.value.expenses)
        assertNotNull(viewModel.state.value.error)
    }

    @Test
    fun parseOidcUserProfileExtractsPreferredUsernameAndFullName() {
        // {"preferred_username":"creator","name":"Creator User","email":"creator@example.com"}
        val payload = "eyJwcmVmZXJyZWRfdXNlcm5hbWUiOiJjcmVhdG9yIiwibmFtZSI6IkNyZWF0b3IgVXNlciIsImVtYWlsIjoiY3JlYXRvckBleGFtcGxlLmNvbSJ9"
        val profile = parseOidcUserProfileFromIdToken("header.$payload.sig")
        assertEquals(
            OidcUserProfile(
                username = "creator",
                displayName = "Creator User",
                email = "creator@example.com"
            ),
            profile
        )
        assertNull(parseOidcUserProfileFromIdToken("not-a-jwt"))
        assertNull(parseOidcUserProfileFromIdToken(null))
    }

    @Test
    fun profileNotFoundAutoRegistersFromOidcUserInfoAndPrefillsOnConflict() {
        val projectId = Uuid.generateV7()
        val oidcProfile = OidcUserProfile(
            username = "Creator",
            displayName = "Creator User",
            email = "creator@example.com"
        )
        val autoApi = FakeProjectApi().apply {
            profileNotFound = true
            projects += project(projectId)
        }
        val oauth = FakeOAuthClient(userProfile = oidcProfile)
        val autoViewModel = ProjectWorkspaceViewModel(autoApi, oauthClient = oauth)
        autoViewModel.onEvent(ProjectWorkspaceEvent.SignInWithOAuth)

        assertEquals(WorkspacePhase.PROJECT, autoViewModel.state.value.phase)
        assertEquals("creator", autoViewModel.state.value.profile?.username)
        assertEquals("Creator User", autoViewModel.state.value.profile?.displayName)

        val conflictApi = FakeProjectApi().apply {
            profileNotFound = true
            failRegisterWithConflict = true
        }
        val fallbackViewModel = ProjectWorkspaceViewModel(conflictApi, oauthClient = oauth)
        fallbackViewModel.onEvent(ProjectWorkspaceEvent.SignInWithOAuth)

        assertEquals(WorkspacePhase.REGISTRATION, fallbackViewModel.state.value.phase)
        assertEquals("creator", fallbackViewModel.state.value.defaultUsername)
        assertEquals("Creator User", fallbackViewModel.state.value.defaultDisplayName)
    }

    @Test
    fun tabAndThemeEventsUpdateWorkspaceState() {
        val viewModel = ProjectWorkspaceViewModel(FakeProjectApi())

        viewModel.onEvent(ProjectWorkspaceEvent.SelectTab(NavigationTab.EXPENSES))
        viewModel.onEvent(ProjectWorkspaceEvent.SetTheme(co.ke.xently.expense.tracker.viewmodel.ThemePreference.DARK))

        assertEquals(NavigationTab.EXPENSES, viewModel.state.value.selectedTab)
        assertEquals(
            co.ke.xently.expense.tracker.viewmodel.ThemePreference.DARK,
            viewModel.state.value.themePreference
        )
    }

    @Test
    fun sseEventUpdatesLocalCacheAndUiAutomatically() = runTest {
        val projectId = PROJECT_ID
        val project = project(projectId, "Planting Season")
        val api = FakeProjectApi().apply {
            projects += project
        }
        val cache = InMemoryWorkspaceCache()
        val viewModel = ProjectWorkspaceViewModel(api, cache)

        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        assertEquals(0, viewModel.state.value.expenses.size)

        val pushedExpense = Expense(
            id = EXPENSE_ID,
            title = "Top Dressing",
            category = ExpenseCategory.FERTILIZER,
            totalAmount = 6_000.0,
            transactionDate = LocalDate(2026, 5, 20),
            payingPartnerId = USER.id
        )
        api.projectEventsFlow.emit(
            ServerEvent.ExpenseCreated(expense = pushedExpense, projectId = projectId)
        )

        assertEquals(listOf(pushedExpense), cache.read(projectId)?.expenses)
        assertEquals(listOf(pushedExpense), viewModel.state.value.expenses)
    }

    @Test
    fun refreshClearsLocalCacheBeforeRepopulatingFromBackend() = runTest {
        val projectId = PROJECT_ID
        val project = project(projectId, "Planting Season")
        val staleExpense = Expense(
            id = EXPENSE_ID,
            title = "Stale Cached Expense",
            category = ExpenseCategory.SEEDLINGS,
            totalAmount = 1_500.0,
            transactionDate = LocalDate(2026, 5, 1),
            payingPartnerId = USER.id
        )
        val freshExpense = Expense(
            id = Uuid.parse("01a20044-7326-74a6-80a9-3afe68aa4bff"),
            title = "Fresh Server Expense",
            category = ExpenseCategory.WEEDING,
            totalAmount = 2_500.0,
            transactionDate = LocalDate(2026, 5, 15),
            payingPartnerId = USER.id
        )
        val api = FakeProjectApi().apply {
            projects += project
            expensesByProject[projectId] = listOf(freshExpense)
        }
        val cache = InMemoryWorkspaceCache(
            listOf(
                CachedProjectSnapshot(
                    project = project,
                    members = listOf(
                        CachedProjectMember(
                            ProjectMembership(projectId, USER.id, ProjectMemberRole.OWNER, 0),
                            USER
                        )
                    ),
                    expenses = listOf(staleExpense),
                    tranches = emptyList()
                )
            )
        )
        val viewModel = ProjectWorkspaceViewModel(api, cache)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        assertEquals(listOf(freshExpense), viewModel.state.value.expenses)

        val replacementExpense = freshExpense.copy(title = "Updated After Refresh")
        api.expensesByProject[projectId] = listOf(replacementExpense)
        viewModel.onEvent(ProjectWorkspaceEvent.Refresh)

        assertEquals(listOf(replacementExpense), cache.read(projectId)?.expenses)
        assertEquals(listOf(replacementExpense), viewModel.state.value.expenses)
    }

    @Test
    fun oauthSessionRestoreErrorSurfacesSignInFailed() = runTest {
        val api = FakeProjectApi()
        val oauth = FakeOAuthClient(
            restoredToken = null,
            restoreError = "Authorization state mismatch or expired login session"
        )
        val viewModel = ProjectWorkspaceViewModel(api, oauthClient = oauth)

        viewModel.onEvent(ProjectWorkspaceEvent.RestoreOAuthSession)

        assertEquals(WorkspacePhase.CREDENTIALS, viewModel.state.value.phase)
        assertEquals(
            WorkspaceIssue.SignInFailed("Authorization state mismatch or expired login session"),
            viewModel.state.value.error
        )
    }

    @Test
    fun backendErrorMessageIsPreservedInRequestFailedIssue() = runTest {
        val api = FakeProjectApi().apply {
            failRegisterWithMessage = "Username is already registered"
            profileNotFound = true
        }
        val viewModel = ProjectWorkspaceViewModel(api)
        viewModel.onEvent(ProjectWorkspaceEvent.Connect(TOKEN))
        viewModel.onEvent(ProjectWorkspaceEvent.Register("taken.user", "Taken User"))

        assertEquals(
            WorkspaceIssue.RequestFailed(409, "Username is already registered"),
            viewModel.state.value.error
        )
    }

    @Test
    fun multipleProjectsRestorePersistedSelectionDirectlyAndChangeViaMenu() = runTest {
        val firstId = Uuid.generateV7()
        val secondId = Uuid.generateV7()
        val api = FakeProjectApi().apply {
            projects += project(firstId, "First")
            projects += project(secondId, "Second")
        }
        val selectedProjectStore = InMemorySelectedProjectStore()

        val initialViewModel = ProjectWorkspaceViewModel(
            api = api,
            oauthClient = FakeOAuthClient(restoredToken = TOKEN),
            selectedProjectStore = selectedProjectStore
        )
        initialViewModel.onEvent(ProjectWorkspaceEvent.RestoreOAuthSession)
        assertEquals(WorkspacePhase.PROJECTS, initialViewModel.state.value.phase)
        assertNull(initialViewModel.state.value.selectedProjectId)

        initialViewModel.onEvent(ProjectWorkspaceEvent.SelectProject(secondId))
        assertEquals(WorkspacePhase.PROJECT, initialViewModel.state.value.phase)
        assertEquals(secondId, initialViewModel.state.value.selectedProjectId)
        assertEquals(secondId, selectedProjectStore.read(USER.id))

        val restartedViewModel = ProjectWorkspaceViewModel(
            api = api,
            oauthClient = FakeOAuthClient(restoredToken = TOKEN),
            selectedProjectStore = selectedProjectStore
        )
        restartedViewModel.onEvent(ProjectWorkspaceEvent.RestoreOAuthSession)
        assertEquals(WorkspacePhase.PROJECT, restartedViewModel.state.value.phase)
        assertEquals(secondId, restartedViewModel.state.value.selectedProjectId)

        restartedViewModel.onEvent(ProjectWorkspaceEvent.BackToProjects)
        assertEquals(WorkspacePhase.PROJECTS, restartedViewModel.state.value.phase)
        restartedViewModel.onEvent(ProjectWorkspaceEvent.SelectProject(firstId))
        assertEquals(WorkspacePhase.PROJECT, restartedViewModel.state.value.phase)
        assertEquals(firstId, restartedViewModel.state.value.selectedProjectId)
        assertEquals(firstId, selectedProjectStore.read(USER.id))

        restartedViewModel.onEvent(ProjectWorkspaceEvent.Disconnect)
        assertNull(selectedProjectStore.read(USER.id))
    }

    @Test
    fun stalePersistedProjectFallsBackToProjectSelectionAndClearsStore() = runTest {
        val firstId = Uuid.generateV7()
        val secondId = Uuid.generateV7()
        val deletedProjectId = Uuid.generateV7()
        val api = FakeProjectApi().apply {
            projects += project(firstId, "First")
            projects += project(secondId, "Second")
        }
        val selectedProjectStore = InMemorySelectedProjectStore(mapOf(USER.id to deletedProjectId))
        val viewModel = ProjectWorkspaceViewModel(
            api = api,
            oauthClient = FakeOAuthClient(restoredToken = TOKEN),
            selectedProjectStore = selectedProjectStore
        )

        viewModel.onEvent(ProjectWorkspaceEvent.RestoreOAuthSession)
        assertEquals(WorkspacePhase.PROJECTS, viewModel.state.value.phase)
        assertNull(viewModel.state.value.selectedProjectId)
        assertNull(selectedProjectStore.read(USER.id))
    }

    @Test
    fun persistedProjectIsScopedPerAccount() = runTest {
        val firstId = Uuid.generateV7()
        val secondId = Uuid.generateV7()
        val otherUserId = Uuid.generateV7()
        val api = FakeProjectApi().apply {
            projects += project(firstId, "First")
            projects += project(secondId, "Second")
        }
        val selectedProjectStore = InMemorySelectedProjectStore(mapOf(otherUserId to secondId))
        val viewModel = ProjectWorkspaceViewModel(
            api = api,
            oauthClient = FakeOAuthClient(restoredToken = TOKEN),
            selectedProjectStore = selectedProjectStore
        )

        viewModel.onEvent(ProjectWorkspaceEvent.RestoreOAuthSession)
        assertEquals(WorkspacePhase.PROJECTS, viewModel.state.value.phase)
        assertNull(viewModel.state.value.selectedProjectId)
        assertEquals(secondId, selectedProjectStore.read(otherUserId))
    }

    private class FakeOAuthClient(
        private val restoredToken: String? = null,
        private val restoreError: String? = null,
        private val signInResult: Result<String> = Result.success(TOKEN),
        private val userProfile: OidcUserProfile? = null
    ) : OAuthClient {
        override val sessionState: StateFlow<OAuthSessionState>
            field = MutableStateFlow<OAuthSessionState>(OAuthSessionState.SignedOut)
        var signedOutCalled = false

        override suspend fun restoreSession(): String? {
            if (restoredToken == null && restoreError != null) {
                sessionState.value = OAuthSessionState.Error(restoreError)
            }
            return restoredToken
        }

        override suspend fun signIn(): Result<String> = signInResult

        override suspend fun getFreshAccessToken(): String? = restoredToken

        override suspend fun currentUserProfile(): OidcUserProfile? = userProfile

        override suspend fun signOut() {
            signedOutCalled = true
            sessionState.value = OAuthSessionState.SignedOut
        }
    }

    private class FakeProjectApi : ProjectApi {
        val projects = mutableListOf<Project>()
        val invitations = mutableListOf<ProjectInvitation>()
        val expensesByProject = mutableMapOf<Uuid, List<Expense>>()
        val tranchesByProject = mutableMapOf<Uuid, List<TranchePayment>>()
        val loadedProjectIds = mutableListOf<Uuid>()
        val failMemberProjects = mutableSetOf<Uuid>()
        var failExpenseCreation = false
        var failMemberLoad = false
        var failWithUnauthorized = false
        var profileNotFound = false
        var failRegisterWithConflict = false
        var failRegisterWithMessage: String? = null
        val projectEventsFlow = MutableSharedFlow<ServerEvent>()
        var lastExpenseProjectId: Uuid? = null
        var lastExpensePayload: CreateExpensePayload? = null
        var lastProjectCategories: List<String> = emptyList()
        var lastTrancheProjectId: Uuid? = null
        var lastTranchePayload: CreateTranchePayload? = null
        var lastRevenueProjectId: Uuid? = null
        var lastRevenuePayload: RevenueSplitPayload? = null
        var getProjectsGate: CompletableDeferred<Unit>? = null
        var getProjectsCalls: Int = 0
        var getProfileGate: CompletableDeferred<Unit>? = null
        var profileRequestCancelled: Boolean = false

        override suspend fun getProfile(): ProjectUser {
            if (failWithUnauthorized) throw ApiException(401, "Unauthorized")
            if (profileNotFound) throw ApiException(404, "Profile not registered")
            try {
                getProfileGate?.await()
            } catch (cancelled: CancellationException) {
                profileRequestCancelled = true
                throw cancelled
            }
            return USER
        }

        override suspend fun register(
            username: String,
            displayName: String
        ): ProjectUser {
            failRegisterWithMessage?.let { throw ApiException(409, it) }
            if (failRegisterWithConflict) throw ApiException(409, "Username taken")
            return USER.copy(username = username, displayName = displayName)
        }

        override fun observeProjectEvents(projectId: Uuid): Flow<ServerEvent> = projectEventsFlow

        override suspend fun getProjects(): MyProjectsResponse {
            if (failWithUnauthorized) throw ApiException(401, "Unauthorized")
            getProjectsCalls++
            getProjectsGate?.await()
            return MyProjectsResponse(
                projects = projects.toList(),
                defaultProjectId = projects.singleOrNull()?.id
            )
        }

        override suspend fun getInvitations() = invitations.toList()

        override suspend fun createProject(
            name: String,
            description: String,
            expenseCategories: List<String>
        ): Project {
            lastProjectCategories = expenseCategories
            return project(
                CREATED_PROJECT_ID,
                name,
                description
            ).copy(expenseCategories = expenseCategories)
                .also(projects::add)
        }

        override suspend fun invite(
            projectId: Uuid,
            username: String
        ): ProjectInvitation = invitation().also(invitations::add)

        override suspend fun respondToInvitation(
            invitationId: Uuid,
            accept: Boolean
        ): ProjectInvitation {
            val old = invitations.first { it.id == invitationId }
            val updated =
                old.copy(status = if (accept) ProjectInvitationStatus.ACCEPTED else ProjectInvitationStatus.DECLINED)
            invitations[invitations.indexOf(old)] = updated
            if (accept) projects += project(old.projectId, old.projectName)
            return updated
        }

        override suspend fun getMembers(
            projectId: Uuid
        ): List<ProjectMemberResponse> {
            loadedProjectIds += projectId
            if (failMemberLoad || projectId in failMemberProjects) throw ApiException(
                503,
                "Unavailable"
            )
            return listOf(
                ProjectMemberResponse(
                    USER,
                    ProjectMembership(projectId, USER.id, ProjectMemberRole.OWNER, 0)
                )
            )
        }

        override suspend fun getExpenses(projectId: Uuid) =
            expensesByProject[projectId].orEmpty()

        override suspend fun createExpense(
            projectId: Uuid,
            payload: CreateExpensePayload
        ): Expense {
            if (failExpenseCreation) throw ApiException(403, "Forbidden")
            lastExpenseProjectId = projectId
            lastExpensePayload = payload
            return Expense(
                id = EXPENSE_ID,
                title = payload.title,
                category = ExpenseCategory.fromString(payload.category),
                totalAmount = payload.totalAmount,
                transactionDate = LocalDate.parse(payload.transactionDate),
                payingPartnerId = payload.payingPartnerId,
                notes = payload.notes,
                categoryName = payload.categoryName
            ).also { expensesByProject[projectId] = expensesByProject[projectId].orEmpty() + it }
        }

        override suspend fun deleteExpense(
            projectId: Uuid,
            expenseId: Uuid
        ) {
            expensesByProject[projectId] =
                expensesByProject[projectId].orEmpty().filterNot { it.id == expenseId }
        }

        override suspend fun getTranches(projectId: Uuid) =
            tranchesByProject[projectId].orEmpty()

        override suspend fun createTranche(
            projectId: Uuid,
            payload: CreateTranchePayload
        ): TranchePayment {
            lastTrancheProjectId = projectId
            lastTranchePayload = payload
            return TranchePayment(
                TRANCHE_ID,
                payload.partnerId,
                payload.amount,
                LocalDate.parse(payload.paymentDate)
            ).also {
                tranchesByProject[projectId] =
                    listOf(it) + tranchesByProject[projectId].orEmpty()
            }
        }

        override suspend fun calculateRevenueSplit(
            projectId: Uuid,
            payload: RevenueSplitPayload
        ): SeasonRevenueCalculation {
            lastRevenueProjectId = projectId
            lastRevenuePayload = payload
            return SeasonRevenueCalculation(
                grossFactoryPayout = payload.grossFactoryPayout,
                harvestOperationsExpenses = payload.harvestOperationsExpenses,
                netFactoryPayout = payload.grossFactoryPayout - payload.harvestOperationsExpenses,
                totalProjectInvestment = 0.0,
                partnerSettlements = emptyList()
            )
        }
    }

    companion object {
        private const val TOKEN = "session-token"
        private val PROJECT_ID = Uuid.generateV7()
        private val CREATED_PROJECT_ID = Uuid.generateV7()
        private val INVITE_ID = Uuid.generateV7()
        private val TRANCHE_ID = Uuid.generateV7()
        private val EXPENSE_ID = Uuid.generateV7()
        private val USER =
            ProjectUser(Uuid.generateV7(), "partner_one", "Partner One", "partner@example.test")

        private fun project(id: Uuid, name: String = id.toString(), description: String = "") =
            Project(
                id = id,
                name = name,
                description = description,
                ownerUserId = USER.id,
                createdAtEpochMs = 0
            )

        private fun expense(id: Uuid) = Expense(
            id = id,
            title = id.toString(),
            category = ExpenseCategory.MISCELLANEOUS,
            totalAmount = 100.0,
            transactionDate = LocalDate(2026, 4, 1),
            payingPartnerId = USER.id
        )

        private fun invitation() = ProjectInvitation(
            id = INVITE_ID,
            projectId = PROJECT_ID,
            projectName = "Invited project",
            inviterUserId = Uuid.generateV7(),
            inviterUsername = "owner_name",
            inviteeUserId = USER.id,
            inviteeUsername = USER.username,
            status = ProjectInvitationStatus.PENDING,
            createdAtEpochMs = 0
        )
    }
}
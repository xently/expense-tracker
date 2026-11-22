package co.ke.xently.expense.tracker.ui

import androidx.compose.ui.tooling.preview.Preview
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.ExpenseCategory
import co.ke.xently.expense.tracker.model.ExpenseSplit
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.ProjectInvitation
import co.ke.xently.expense.tracker.model.ProjectInvitationStatus
import co.ke.xently.expense.tracker.model.ProjectMemberRole
import co.ke.xently.expense.tracker.model.ProjectMembership
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.model.TranchePayment
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceState
import co.ke.xently.expense.tracker.viewmodel.WorkspacePhase
import kotlinx.datetime.LocalDate
import kotlin.uuid.Uuid

@Preview(name = "Default font", fontScale = 1f)
@Preview(name = "Large font", fontScale = 1.5f)
annotation class PreviewFontScale

private val harrisonId = Uuid.generateV7()
private val hermanId = Uuid.generateV7()
private val vinId = Uuid.generateV7()
private val selectedProjectId = Uuid.generateV7()
private val projectOrchardId = Uuid.generateV7()
private val expenseSeedlingsId = Uuid.generateV7()
private val expenseLandPrepId = Uuid.generateV7()
private val tranchePaymentDemoId = Uuid.generateV7()
internal val previewWorkspaceState = ProjectWorkspaceState(
    phase = WorkspacePhase.PROJECT,
    profile = ProjectUser(harrisonId, "harrison", "Harrison", "harrison@example.com"),
    projects = listOf(
        Project(selectedProjectId, "Planting Season", "2026 crop", harrisonId, 0L),
        Project(projectOrchardId, "Community Orchard", "Another sample", hermanId, 0L)
    ),
    selectedProjectId = selectedProjectId,
    memberships = listOf(
        ProjectMembership(selectedProjectId, harrisonId, ProjectMemberRole.OWNER, 0L) to
                ProjectUser(harrisonId, "harrison", "Harrison", "harrison@example.com"),
        ProjectMembership(selectedProjectId, hermanId, ProjectMemberRole.PARTNER, 0L) to
                ProjectUser(hermanId, "herman", "Herman", "herman@example.com"),
        ProjectMembership(selectedProjectId, vinId, ProjectMemberRole.PARTNER, 0L) to
                ProjectUser(vinId, "vin", "Vin", "vin@example.com")
    ),
    invitations = listOf(
        ProjectInvitation(
            id = Uuid.generateV7(),
            projectId = projectOrchardId,
            projectName = "Community Orchard",
            inviterUserId = hermanId,
            inviterUsername = "herman",
            inviteeUserId = harrisonId,
            inviteeUsername = "harrison",
            status = ProjectInvitationStatus.PENDING,
            createdAtEpochMs = 0L
        )
    ),
    expenses = listOf(
        Expense(
            id = expenseLandPrepId,
            title = "Land preparation",
            category = ExpenseCategory.LAND_PREP,
            totalAmount = 30000.0,
            transactionDate = LocalDate(2026, 1, 15),
            payingPartnerId = harrisonId,
            splits = listOf(
                ExpenseSplit(harrisonId, 10000.0, LocalDate(2026, 2, 10)),
                ExpenseSplit(hermanId, 10000.0, LocalDate(2026, 2, 10)),
                ExpenseSplit(vinId, 10000.0, LocalDate(2026, 2, 10))
            )
        ),
        Expense(
            id = expenseSeedlingsId,
            title = "Seedlings",
            category = ExpenseCategory.SEEDLINGS,
            totalAmount = 18000.0,
            transactionDate = LocalDate(2026, 2, 3),
            payingPartnerId = Uuid.generateV7()
        )
    ),
    tranches = listOf(
        TranchePayment(
            id = tranchePaymentDemoId,
            partnerId = hermanId,
            amount = 10000.0,
            paymentDate = LocalDate(2026, 2, 1),
            referenceNumber = "TRX-001"
        )
    ),
    grossPayout = "450000",
    harvestCosts = "25000"
)

internal val previewEmptyWorkspaceState = ProjectWorkspaceState(
    phase = WorkspacePhase.PROJECT,
    profile = previewWorkspaceState.profile,
    projects = previewWorkspaceState.projects,
    selectedProjectId = previewWorkspaceState.selectedProjectId,
    memberships = previewWorkspaceState.memberships
)
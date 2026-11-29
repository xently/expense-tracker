package co.ke.xently.expense.tracker.model

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

@Serializable
data class ProjectUser(
    val id: Uuid,
    val username: String,
    val displayName: String,
    val email: String
)

@Serializable
data class Project(
    val id: Uuid,
    val name: String,
    val description: String,
    val ownerUserId: Uuid,
    val createdAtEpochMs: Long,
    val expenseCategories: List<String> = emptyList()
)

@Serializable
enum class ProjectMemberRole {
    OWNER,
    PARTNER
}

@Serializable
data class ProjectMembership(
    val projectId: Uuid,
    val userId: Uuid,
    val role: ProjectMemberRole,
    val joinedAtEpochMs: Long
)

@Serializable
enum class ProjectInvitationStatus {
    PENDING,
    ACCEPTED,
    DECLINED
}

@Serializable
data class ProjectInvitation(
    val id: Uuid,
    val projectId: Uuid,
    val projectName: String,
    val inviterUserId: Uuid,
    val inviterUsername: String,
    val inviteeUserId: Uuid,
    val inviteeUsername: String,
    val status: ProjectInvitationStatus,
    val createdAtEpochMs: Long
)

@Serializable
data class MyProjectsResponse(
    val projects: List<Project>,
    val defaultProjectId: Uuid?
)

@Serializable
data class RegistrationRequest(
    val username: String,
    val displayName: String
)

@Serializable
data class CreateProjectRequest(
    val name: String,
    val description: String = "",
    val expenseCategories: List<String> = emptyList()
)

@Serializable
data class InviteProjectPartnerRequest(
    val username: String
)

@Serializable
data class RespondToInvitationRequest(
    val accept: Boolean
)

@Serializable
enum class PartnerId(val displayName: String, val email: String) {
    HARRISON("Harrison", "harrison@farm.co.ke"),
    HERMAN("Herman", "herman@farm.co.ke"),
    VIN("Vin", "vin@farm.co.ke");
}

@Serializable
data class Partner(
    val id: Uuid,
    val name: String,
    val email: String,
    val phone: String = "",
    val fcmToken: String? = null
)

@Serializable
enum class ExpenseCategory(val displayName: String) {
    LAND_PREP("Land Prep"),
    SEEDLINGS("Seedlings"),
    WEEDING("Weeding"),
    FERTILIZER("Fertilizer"),
    CHOPPING("Chopping"),
    TRANSPORT("Transport"),
    HARVEST_OPERATIONS("Harvest Operations"),
    MISCELLANEOUS("Miscellaneous");

    companion object {
        fun fromString(value: String): ExpenseCategory {
            return entries.firstOrNull {
                it.name.equals(value, ignoreCase = true) ||
                        it.displayName.equals(value, ignoreCase = true)
            } ?: MISCELLANEOUS
        }
    }
}

@Serializable
data class ExpenseSplit(
    val partnerId: Uuid,
    val shareAmount: Double,
    val dueDate: LocalDate
)

@Serializable
data class Expense(
    val id: Uuid,
    val title: String,
    val category: ExpenseCategory,
    val totalAmount: Double,
    val currency: String = "KES",
    val transactionDate: LocalDate,
    val payingPartnerId: Uuid,
    val notes: String = "",
    val splits: List<ExpenseSplit> = emptyList(),
    val createdAtEpochMs: Long = 0L,
    val categoryName: String? = null
)

@Serializable
data class TranchePayment(
    val id: Uuid,
    val partnerId: Uuid,
    val amount: Double,
    val paymentDate: LocalDate,
    val notes: String = "",
    val referenceNumber: String = "",
    val createdAtEpochMs: Long = 0L
)

@Serializable
enum class ComplianceStatus(val displayName: String) {
    PAID_IN_FULL("Paid in Full"),
    PARTIAL("Partial"),
    OVERDUE("Overdue")
}

@Serializable
data class PartnerLedgerSummary(
    val partnerId: Uuid,
    val partnerName: String,
    val directOutOfPocket: Double,
    val cashTranches: Double,
    val totalContributed: Double,
    val totalObligated: Double,
    val netBalance: Double, // totalContributed - totalObligated (positive = surplus/credit, negative = owes)
    val overdueAmount: Double,
    val complianceStatus: ComplianceStatus,
    val investmentSharePercentage: Double
)

@Serializable
data class PartnerSettlement(
    val partnerId: Uuid,
    val partnerName: String,
    val actualInvestment: Double,
    val investmentSharePercentage: Double,
    val grossPayoutShare: Double,
    val netPayoutShare: Double,
    val directOutOfPocketRecovery: Double,
    val finalTotalPayout: Double,
    val netProfit: Double,
    val returnOnInvestmentPercentage: Double
)

@Serializable
data class SeasonRevenueCalculation(
    val grossFactoryPayout: Double,
    val harvestOperationsExpenses: Double,
    val netFactoryPayout: Double,
    val totalProjectInvestment: Double,
    val partnerSettlements: List<PartnerSettlement>
)

@Serializable
data class AppNotification(
    val id: Uuid,
    val partnerId: Uuid,
    val partnerName: String,
    val title: String,
    val message: String,
    val amountOverdue: Double,
    val monthYear: String,
    val timestampEpochMs: Long,
    val isSent: Boolean = true,
    val fcmMessageId: String? = null
)

@Serializable
data class DashboardSummary(
    val totalExpenses: Double,
    val totalContributions: Double,
    val totalOutstandingObligations: Double,
    val totalOverdueAmount: Double,
    val partnerSummaries: List<PartnerLedgerSummary>,
    val categoryBreakdowns: Map<ExpenseCategory, Double>,
    val recentExpenses: List<Expense>,
    val recentTranches: List<TranchePayment>,
    val notifications: List<AppNotification>,
    val categoryBreakdownsByName: Map<String, Double> = emptyMap()
)

@Serializable
sealed class ServerEvent {
    abstract val projectId: Uuid?

    @Serializable
    data class ExpenseCreated(
        val expense: Expense,
        override val projectId: Uuid? = null
    ) : ServerEvent()

    @Serializable
    data class ExpenseDeleted(
        val expenseId: Uuid,
        override val projectId: Uuid? = null
    ) : ServerEvent()

    @Serializable
    data class TranchePaymentRecorded(
        val payment: TranchePayment,
        override val projectId: Uuid? = null
    ) : ServerEvent()

    @Serializable
    data class NotificationDispatched(
        val notification: AppNotification,
        override val projectId: Uuid? = null
    ) : ServerEvent()

}

package co.ke.xently.expense.tracker.ui

import co.ke.xently.expense.tracker.model.ComplianceStatus
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.ExpenseCategory
import co.ke.xently.expense.tracker.model.PartnerLedgerSummary
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class FinancialDisplayTest {
    @Test
    fun overviewTotalsSeparateOutstandingFromOverdue() {
        val expenses = listOf(
            expense(Uuid.generateV7(), ExpenseCategory.LAND_PREP, 30_000.0),
            expense(Uuid.generateV7(), ExpenseCategory.SEEDLINGS, 10_000.0)
        )

        val totals = financialOverviewTotals(
            expenses,
            listOf(
                partnerSummary(
                    Uuid.generateV7(),
                    contributed = 1_000.0,
                    obligated = 2_500.0,
                    overdue = 400.0
                ),
                partnerSummary(
                    Uuid.generateV7(),
                    contributed = 2_000.0,
                    obligated = 1_800.0,
                    overdue = 0.0
                )
            )
        )

        assertEquals(FinancialOverviewTotals(40_000.0, 3_000.0, 1_500.0, 400.0), totals)
    }

    @Test
    fun emptyOverviewAndZeroExpenseProgressAreSafe() {
        assertEquals(FinancialOverviewTotals(0.0, 0.0, 0.0, 0.0), financialOverviewTotals(emptyList(), emptyList()))
        assertEquals(0f, categorySpendProgress(categoryTotal = 25.0, totalExpenses = 0.0))
    }

    @Test
    fun categoryFilterKeepsAllExpensesOrOnlySelectedCategory() {
        val prepExpenseId = Uuid.generateV7()
        val seedlingsExpenseId = Uuid.generateV7()
        val morePrepId = Uuid.generateV7()
        val expenses = listOf(
            expense(prepExpenseId, ExpenseCategory.LAND_PREP, 30_000.0),
            expense(seedlingsExpenseId, ExpenseCategory.SEEDLINGS, 10_000.0),
            expense(morePrepId, ExpenseCategory.LAND_PREP, 5_000.0)
        )

        assertEquals(expenses, filterExpensesByCategory(expenses, null))
        assertEquals(
            listOf(prepExpenseId, morePrepId),
            filterExpensesByCategory(expenses, ExpenseCategory.LAND_PREP).map { it.id }
        )
    }

    @Test
    fun customCategoryNamesRemainDistinctInExpenseFiltering() {
        val soilExpenseId = Uuid.generateV7()
        val toolsExpenseId = Uuid.generateV7()
        val expenses = listOf(
            expense(
                soilExpenseId,
                ExpenseCategory.MISCELLANEOUS,
                1200.0
            ).copy(categoryName = "Soil testing"),
            expense(
                toolsExpenseId,
                ExpenseCategory.MISCELLANEOUS,
                800.0
            ).copy(categoryName = "Tools")
        )

        assertEquals(
            listOf(soilExpenseId),
            filterExpensesByCategoryName(expenses, "Soil testing").map { it.id })
        assertEquals(
            listOf(toolsExpenseId),
            filterExpensesByCategoryName(expenses, "Tools").map { it.id })
    }

    @Test
    fun historicalAndCustomCategoriesRemainDistinctAndSelectable() {
        val oldExpenseId = Uuid.generateV7()
        val newExpenseId = Uuid.generateV7()
        val archivedExpenseId = Uuid.generateV7()
        val expenses = listOf(
            expense(oldExpenseId, ExpenseCategory.MISCELLANEOUS, 100.0),
            expense(
                newExpenseId,
                ExpenseCategory.MISCELLANEOUS,
                200.0
            ).copy(categoryName = "MISCELLANEOUS"),
            expense(
                archivedExpenseId,
                ExpenseCategory.MISCELLANEOUS,
                300.0
            ).copy(categoryName = "Old custom")
        )
        val options = expenseCategoryOptions(listOf("MISCELLANEOUS"), expenses)

        assertEquals(3, options.size)
        assertEquals(
            listOf(oldExpenseId),
            filterExpensesByCategoryKey(
                expenses,
                DisplayCategory.Legacy(ExpenseCategory.MISCELLANEOUS)
            ).map { it.id })
        assertEquals(
            listOf(newExpenseId),
            filterExpensesByCategoryKey(
                expenses,
                DisplayCategory.Project("MISCELLANEOUS")
            ).map { it.id })
        assertEquals(
            listOf(archivedExpenseId),
            filterExpensesByCategoryKey(
                expenses,
                DisplayCategory.Project("Old custom")
            ).map { it.id })
    }

    @Test
    fun categoryProgressIsBoundedToAValidFraction() {
        assertEquals(0.25f, categorySpendProgress(categoryTotal = 25.0, totalExpenses = 100.0))
        assertEquals(1f, categorySpendProgress(categoryTotal = 120.0, totalExpenses = 100.0))
        assertEquals(0f, categorySpendProgress(categoryTotal = 0.0, totalExpenses = 100.0))
    }

    private fun expense(id: Uuid, category: ExpenseCategory, amount: Double) = Expense(
        id = id,
        title = id.toString(),
        category = category,
        totalAmount = amount,
        transactionDate = LocalDate(2026, 1, 15),
        payingPartnerId = Uuid.generateV7()
    )

    private fun partnerSummary(
        id: Uuid,
        contributed: Double,
        obligated: Double,
        overdue: Double
    ) = PartnerLedgerSummary(
        partnerId = id,
        partnerName = id.toString(),
        directOutOfPocket = 0.0,
        cashTranches = 0.0,
        totalContributed = contributed,
        totalObligated = obligated,
        netBalance = contributed - obligated,
        overdueAmount = overdue,
        complianceStatus = if (overdue > 0) ComplianceStatus.OVERDUE else ComplianceStatus.PARTIAL,
        investmentSharePercentage = 0.0
    )
}
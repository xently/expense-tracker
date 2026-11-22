package co.ke.xently.expense.tracker

import co.ke.xently.expense.tracker.calculator.ExpenseCalculator
import co.ke.xently.expense.tracker.calculator.ExpenseCalculator.partnerHarrisonId
import co.ke.xently.expense.tracker.calculator.ExpenseCalculator.partnerHermanId
import co.ke.xently.expense.tracker.calculator.ExpenseCalculator.partnerVinId
import co.ke.xently.expense.tracker.calculator.LedgerCalculator
import co.ke.xently.expense.tracker.calculator.RevenueSplitCalculator
import co.ke.xently.expense.tracker.model.ComplianceStatus
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.ExpenseCategory
import co.ke.xently.expense.tracker.model.PartnerLedgerSummary
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.TranchePayment
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class CalculatorTest {

    @Test
    fun legacyProjectAndExpenseRecordsDeserializeWithoutCategoryFields() {
        val project = Json.decodeFromString<Project>(
            // language=JSON
            """{"id":"01a1fe62-fdb9-753b-857c-72a5fec8cdd8","name":"Old","description":"","ownerUserId":"01a1fe63-3f48-7063-9d01-ba902932599b","createdAtEpochMs":1}"""
        )
        val expense = Json.decodeFromString<Expense>(
            // language=JSON
            """{"id":"01a1fe63-1b4f-74d7-b759-5a9d4a5e136d","title":"Seeds","category":"SEEDLINGS","totalAmount":100.0,"transactionDate":"2026-05-01","payingPartnerId":"01a1fe63-6cea-707e-836a-f890b76134bc"}"""
        )

        assertEquals(emptyList(), project.expenseCategories)
        assertEquals(null, expense.categoryName)
        assertEquals(ExpenseCategory.SEEDLINGS, expense.category)
    }

    @Test
    fun testDueDateCalculation() {
        val dateMay = LocalDate(2026, 5, 15)
        val dueDateMay = ExpenseCalculator.calculateDueDate(dateMay)
        assertEquals(LocalDate(2026, 6, 10), dueDateMay)

        val dateDec = LocalDate(2026, 12, 4)
        val dueDateDec = ExpenseCalculator.calculateDueDate(dateDec)
        assertEquals(LocalDate(2027, 1, 10), dueDateDec)
    }

    @Test
    fun testEqualSplitsCalculation() {
        val total = 30000.0
        val date = LocalDate(2026, 5, 1)
        val splits = ExpenseCalculator.calculateSplits(total, date)

        assertEquals(3, splits.size)
        assertEquals(10000.0, splits[0].shareAmount)
        assertEquals(10000.0, splits[1].shareAmount)
        assertEquals(10000.0, splits[2].shareAmount)
        assertEquals(LocalDate(2026, 6, 10), splits[0].dueDate)
        assertEquals(30000.0, splits.sumOf { it.shareAmount })
    }

    @Test
    fun testLedgerBalancesAndComplianceStatus() {
        val date1 = LocalDate(2026, 5, 1)
        val exp1 = Expense(
            id = Uuid.generateV7(),
            title = "Fertilizer purchase",
            category = ExpenseCategory.FERTILIZER,
            totalAmount = 90000.0,
            transactionDate = date1,
            payingPartnerId = partnerHarrisonId,
            splits = ExpenseCalculator.calculateSplits(90000.0, date1)
        )

        // Harrison paid 90,000 out of pocket. Obligation = 30,000 each.
        // Herman pays a tranche of 30,000.
        // Vin pays nothing.
        val trancheHerman = TranchePayment(
            id = Uuid.generateV7(),
            partnerId = partnerHermanId,
            amount = 30000.0,
            paymentDate = LocalDate(2026, 5, 15)
        )

        val asOfDate = LocalDate(2026, 6, 15) // Past June 10 due date
        val summaries = LedgerCalculator.computePartnerSummaries(
            expenses = listOf(exp1),
            tranches = listOf(trancheHerman),
            asOfDate = asOfDate
        )

        val harrison = summaries.first { it.partnerId == partnerHarrisonId }
        val herman = summaries.first { it.partnerId == partnerHermanId }
        val vin = summaries.first { it.partnerId == partnerVinId }

        // Harrison: contributed 90000, obligated 30000, netBalance = +60000, Paid in Full
        assertEquals(90000.0, harrison.totalContributed)
        assertEquals(30000.0, harrison.totalObligated)
        assertEquals(60000.0, harrison.netBalance)
        assertEquals(ComplianceStatus.PAID_IN_FULL, harrison.complianceStatus)

        // Herman: contributed 30000, obligated 30000, netBalance = 0, Paid in Full
        assertEquals(30000.0, herman.totalContributed)
        assertEquals(30000.0, herman.totalObligated)
        assertEquals(0.0, herman.netBalance)
        assertEquals(ComplianceStatus.PAID_IN_FULL, herman.complianceStatus)

        // Vin: contributed 0, obligated 30000, netBalance = -30000, Overdue (since asOfDate > June 10)
        assertEquals(0.0, vin.totalContributed)
        assertEquals(30000.0, vin.totalObligated)
        assertEquals(-30000.0, vin.netBalance)
        assertEquals(30000.0, vin.overdueAmount)
        assertEquals(ComplianceStatus.OVERDUE, vin.complianceStatus)
    }

    @Test
    fun dashboardCategoryBreakdownPreservesCustomCategoryNames() {
        val harrisonId = Uuid.generateV7()
        val expense = Expense(
            id = Uuid.generateV7(),
            title = "Soil sample",
            category = ExpenseCategory.MISCELLANEOUS,
            categoryName = "Soil testing",
            totalAmount = 1250.0,
            transactionDate = LocalDate(2026, 5, 1),
            payingPartnerId = harrisonId
        )

        val summary = LedgerCalculator.computeDashboardSummary(
            expenses = listOf(expense),
            tranches = emptyList(),
            notifications = emptyList(),
            asOfDate = LocalDate(2026, 5, 2)
        )

        assertEquals(1250.0, summary.categoryBreakdownsByName["Soil testing"])
        assertEquals(null, summary.categoryBreakdownsByName["Miscellaneous"])
    }

    @Test
    fun testRevenueSplitCalculation() {
        val harrisonId = Uuid.generateV7()
        val hermanId = Uuid.generateV7()
        val vinId = Uuid.generateV7()
        val summaries = listOf(
            PartnerLedgerSummary(
                partnerId = harrisonId,
                partnerName = "Harrison",
                directOutOfPocket = 60000.0,
                cashTranches = 0.0,
                totalContributed = 60000.0,
                totalObligated = 40000.0,
                netBalance = 20000.0,
                overdueAmount = 0.0,
                complianceStatus = ComplianceStatus.PAID_IN_FULL,
                investmentSharePercentage = 50.0
            ),
            PartnerLedgerSummary(
                partnerId = hermanId,
                partnerName = "Herman",
                directOutOfPocket = 0.0,
                cashTranches = 36000.0,
                totalContributed = 36000.0,
                totalObligated = 40000.0,
                netBalance = -4000.0,
                overdueAmount = 0.0,
                complianceStatus = ComplianceStatus.PARTIAL,
                investmentSharePercentage = 30.0
            ),
            PartnerLedgerSummary(
                partnerId = vinId,
                partnerName = "Vin",
                directOutOfPocket = 0.0,
                cashTranches = 24000.0,
                totalContributed = 24000.0,
                totalObligated = 40000.0,
                netBalance = -16000.0,
                overdueAmount = 0.0,
                complianceStatus = ComplianceStatus.PARTIAL,
                investmentSharePercentage = 20.0
            )
        )

        val grossPayout = 300000.0
        val harvestCosts = 50000.0 // Net = 250,000.0

        val calc = RevenueSplitCalculator.calculate(grossPayout, harvestCosts, summaries)
        assertEquals(250000.0, calc.netFactoryPayout)
        assertEquals(120000.0, calc.totalProjectInvestment)

        val harrison = calc.partnerSettlements.first { it.partnerId == harrisonId }
        val herman = calc.partnerSettlements.first { it.partnerId == hermanId }
        val vin = calc.partnerSettlements.first { it.partnerId == vinId }

        assertEquals(50.0, harrison.investmentSharePercentage)
        assertEquals(125000.0, harrison.netPayoutShare)
        assertEquals(65000.0, harrison.netProfit)

        assertEquals(30.0, herman.investmentSharePercentage)
        assertEquals(75000.0, herman.netPayoutShare)
        assertEquals(39000.0, herman.netProfit)

        assertEquals(20.0, vin.investmentSharePercentage)
        assertEquals(50000.0, vin.netPayoutShare)
        assertEquals(26000.0, vin.netProfit)
    }
}

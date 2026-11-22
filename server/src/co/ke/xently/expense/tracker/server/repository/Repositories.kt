package co.ke.xently.expense.tracker.server.repository

import co.ke.xently.expense.tracker.model.AppNotification
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.Partner
import co.ke.xently.expense.tracker.model.TranchePayment
import kotlin.uuid.Uuid

interface ExpenseRepository {
    suspend fun getAll(): List<Expense>
    suspend fun getById(id: Uuid): Expense?
    suspend fun create(expense: Expense): Expense
    suspend fun update(expense: Expense): Expense?
    suspend fun delete(id: Uuid): Boolean
}

interface TranchePaymentRepository {
    suspend fun getAll(): List<TranchePayment>
    suspend fun getById(id: Uuid): TranchePayment?
    suspend fun create(payment: TranchePayment): TranchePayment
    suspend fun getByPartnerId(partnerId: Uuid): List<TranchePayment>
    suspend fun delete(id: Uuid): Boolean
}

interface PartnerRepository {
    suspend fun getAll(): List<Partner>
    suspend fun getById(id: Uuid): Partner?
    suspend fun save(partner: Partner): Partner
}

interface NotificationRepository {
    suspend fun getAll(): List<AppNotification>
    suspend fun create(notification: AppNotification): AppNotification
    suspend fun getByPartnerId(partnerId: Uuid): List<AppNotification>
}

interface RepositoryProvider {
    val projectRepository: ProjectRepository
    val expenseRepository: ExpenseRepository
    val trancheRepository: TranchePaymentRepository
    val partnerRepository: PartnerRepository
    val notificationRepository: NotificationRepository
}

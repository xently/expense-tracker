package co.ke.xently.expense.tracker.server.repository

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.UuidTable
import org.jetbrains.exposed.v1.datetime.CurrentTimestamp
import org.jetbrains.exposed.v1.datetime.date
import org.jetbrains.exposed.v1.datetime.timestamp

internal object ProjectUsersTable : UuidTable("project_users", uuidVersion = UuidVersion.V7) {
    val username = varchar("username", 255).uniqueIndex()
    val displayName = varchar("display_name", 255)
    val email = varchar("email", 320)
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}

internal object ProjectsTable : UuidTable("projects", uuidVersion = UuidVersion.V7) {
    val name = varchar("name", 255)
    val description = text("description")
    val ownerUserId = uuid("owner_user_id").references(ProjectUsersTable.id)
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}

internal object ProjectMembershipsTable : Table("project_memberships") {
    val projectId = reference("project_id", ProjectsTable, onDelete = ReferenceOption.CASCADE)
    val userId = uuid("user_id").references(ProjectUsersTable.id)
    val role = varchar("role", 16)
    val joinedAt = timestamp("joined_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)

    override val primaryKey = PrimaryKey(projectId, userId)
}

internal object ProjectExpenseCategoriesTable : Table("project_expense_categories") {
    val projectId = reference("project_id", ProjectsTable, onDelete = ReferenceOption.CASCADE)
    val position = integer("position")
    val categoryName = varchar("category_name", 255)
    val normalizedName = varchar("normalized_name", 255)
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)

    init {
        uniqueIndex("uq_project_expense_category_name", projectId, normalizedName)
    }

    override val primaryKey = PrimaryKey(projectId, position)
}

internal object ProjectInvitationsTable :
    UuidTable("project_invitations", uuidVersion = UuidVersion.V7) {
    val projectId = reference("project_id", ProjectsTable, onDelete = ReferenceOption.CASCADE)
    val projectName = varchar("project_name", 255)
    val inviterUserId = uuid("inviter_user_id").references(ProjectUsersTable.id)
    val inviterUsername = varchar("inviter_username", 255)
    val inviteeUserId = uuid("invitee_user_id").references(ProjectUsersTable.id)
    val inviteeUsername = varchar("invitee_username", 255)
    val status = varchar("status", 16)
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}

internal object ProjectExpensesTable : UuidTable("project_expenses", uuidVersion = UuidVersion.V7) {
    val projectId = reference("project_id", ProjectsTable, onDelete = ReferenceOption.CASCADE)
    val title = varchar("title", 255)
    val category = varchar("category", 64)
    val categoryName = varchar("category_name", 255).nullable()
    val totalAmount = decimal("total_amount", 19, 4)
    val currency = varchar("currency", 8)
    val transactionDate = date("transaction_date")
    val payingPartnerId = uuid("paying_partner_id").references(ProjectUsersTable.id)
    val notes = text("notes")
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}

internal object ProjectExpenseSplitsTable : Table("project_expense_splits") {
    val expenseId =
        reference("expense_id", ProjectExpensesTable, onDelete = ReferenceOption.CASCADE)
    val partnerId = uuid("partner_id").references(ProjectUsersTable.id)
    val shareAmount = decimal("share_amount", 19, 4)
    val dueDate = date("due_date")
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)

    override val primaryKey = PrimaryKey(expenseId, partnerId)
}

internal object ProjectTranchesTable : UuidTable("project_tranches", uuidVersion = UuidVersion.V7) {
    val projectId = reference("project_id", ProjectsTable, onDelete = ReferenceOption.CASCADE)
    val partnerId = uuid("partner_id").references(ProjectUsersTable.id)
    val amount = decimal("amount", 19, 4)
    val paymentDate = date("payment_date")
    val notes = text("notes")
    val referenceNumber = varchar("reference_number", 255)
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}

internal object LegacyPartnersTable : UuidTable("legacy_partners", uuidVersion = UuidVersion.V7) {
    val name = varchar("name", 255)
    val email = varchar("email", 320)
    val phone = varchar("phone", 64)
    val fcmToken = text("fcm_token").nullable()
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}

internal object LegacyExpensesTable : UuidTable("legacy_expenses", uuidVersion = UuidVersion.V7) {
    val payload = text("payload")
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}

internal object LegacyTranchesTable : UuidTable("legacy_tranches", uuidVersion = UuidVersion.V7) {
    val partnerId = uuid("partner_id")
    val paymentDate = date("payment_date")
    val payload = text("payload")
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}

internal object LegacyNotificationsTable :
    UuidTable("legacy_notifications", uuidVersion = UuidVersion.V7) {
    val partnerId = uuid("partner_id")
    val timestamp = timestamp("timestamp")
    val payload = text("payload")
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").defaultExpression(CurrentTimestamp)
}
package co.ke.xently.expense.tracker.server.repository

import co.ke.xently.expense.tracker.calculator.ExpenseCalculator
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.ExpenseCategory
import co.ke.xently.expense.tracker.model.ExpenseSplit
import co.ke.xently.expense.tracker.model.Partner
import co.ke.xently.expense.tracker.model.Project
import co.ke.xently.expense.tracker.model.ProjectInvitation
import co.ke.xently.expense.tracker.model.ProjectInvitationStatus
import co.ke.xently.expense.tracker.model.ProjectMemberRole
import co.ke.xently.expense.tracker.model.ProjectMembership
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.model.TranchePayment
import io.r2dbc.spi.R2dbcException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.insertAndGetId
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import java.sql.SQLException
import java.util.Locale
import kotlin.time.Clock
import kotlin.uuid.Uuid

class PostgresProjectRepository(private val database: R2dbcDatabase) : ProjectRepository {
    override suspend fun registerUser(user: ProjectUser): RegistrationResult {
        val normalized = user.copy(username = normalizeUsername(user.username))
        return try {
            database.withTransaction {
                ProjectUsersTable.selectAll().where { ProjectUsersTable.id eq normalized.id }
                    .singleOrNull()?.let { row ->
                        return@withTransaction RegistrationResult(
                            RegistrationStatus.ALREADY_REGISTERED,
                            row.toProjectUser()
                        )
                    }
                val now = Clock.System.now()
                ProjectUsersTable.insert { row ->
                    row[ProjectUsersTable.id] = normalized.id
                    row[ProjectUsersTable.username] = normalized.username
                    row[ProjectUsersTable.displayName] = normalized.displayName
                    row[ProjectUsersTable.email] = normalized.email
                    row[ProjectUsersTable.createdAt] = now
                    row[ProjectUsersTable.updatedAt] = now
                }
                RegistrationResult(RegistrationStatus.CREATED, normalized)
            }
        } catch (cause: Exception) {
            if (!cause.isUniqueViolation()) throw cause
            val registered = getUserById(normalized.id)
            if (registered != null) {
                RegistrationResult(RegistrationStatus.ALREADY_REGISTERED, registered)
            } else {
                RegistrationResult(RegistrationStatus.USERNAME_TAKEN, null)
            }
        }
    }

    override suspend fun getUserById(userId: Uuid): ProjectUser? = database.withTransaction {
        ProjectUsersTable.selectAll().where { ProjectUsersTable.id eq userId }
            .singleOrNull()?.toProjectUser()
    }

    override suspend fun getUserByUsername(username: String): ProjectUser? =
        database.withTransaction {
            ProjectUsersTable.selectAll()
                .where { ProjectUsersTable.username eq normalizeUsername(username) }
                .singleOrNull()?.toProjectUser()
        }

    override suspend fun createProject(
        ownerUserId: Uuid,
        name: String,
        description: String,
        expenseCategories: List<String>
    ): Project? {
        val categories = normalizeExpenseCategories(expenseCategories) ?: return null
        if (categories.any { it.length > MAX_CATEGORY_LENGTH }) return null
        return database.withTransaction {
            if (ProjectUsersTable.selectAll().where { ProjectUsersTable.id eq ownerUserId }
                    .singleOrNull() == null) {
                return@withTransaction null
            }
            val now = Clock.System.now()
            val trimmedName = name.trim()
            val trimmedDescription = description.trim()
            val projectId = ProjectsTable.insertAndGetId { row ->
                row[ProjectsTable.name] = trimmedName
                row[ProjectsTable.description] = trimmedDescription
                row[ProjectsTable.ownerUserId] = ownerUserId
                row[ProjectsTable.createdAt] = now
                row[ProjectsTable.updatedAt] = now
            }
            ProjectMembershipsTable.insert { row ->
                row[ProjectMembershipsTable.projectId] = projectId
                row[ProjectMembershipsTable.userId] = ownerUserId
                row[ProjectMembershipsTable.role] = ProjectMemberRole.OWNER.name
                row[ProjectMembershipsTable.joinedAt] = now
                row[ProjectMembershipsTable.updatedAt] = now
            }
            categories.forEachIndexed { index, category ->
                ProjectExpenseCategoriesTable.insert { row ->
                    row[ProjectExpenseCategoriesTable.projectId] = projectId
                    row[ProjectExpenseCategoriesTable.position] = index
                    row[ProjectExpenseCategoriesTable.categoryName] = category
                    row[ProjectExpenseCategoriesTable.normalizedName] = normalizeCategory(category)
                    row[ProjectExpenseCategoriesTable.createdAt] = now
                    row[ProjectExpenseCategoriesTable.updatedAt] = now
                }
            }
            Project(
                id = projectId.value,
                name = trimmedName,
                description = trimmedDescription,
                ownerUserId = ownerUserId,
                createdAtEpochMs = now.toEpochMilliseconds(),
                expenseCategories = categories
            )
        }
    }

    override suspend fun getProjectsForUser(userId: Uuid): List<Project> =
        database.withTransaction {
            ProjectMembershipsTable.selectAll()
                .where { ProjectMembershipsTable.userId eq userId }
                .toList()
                .mapNotNull { membership ->
                    ProjectsTable.selectAll()
                        .where { ProjectsTable.id eq membership[ProjectMembershipsTable.projectId] }
                        .singleOrNull()?.let { toProject(it) }
                }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
        }

    override suspend fun getProjectForMember(projectId: Uuid, userId: Uuid): Project? =
        database.withTransaction {
            val projectEntityId = EntityID(projectId, ProjectsTable)
            if (!isMember(projectEntityId, userId)) return@withTransaction null
            ProjectsTable.selectAll().where { ProjectsTable.id eq projectEntityId }
                .singleOrNull()?.let { toProject(it) }
        }

    override suspend fun getMemberships(
        projectId: Uuid,
        userId: Uuid
    ): List<Pair<ProjectMembership, ProjectUser>>? = database.withTransaction {
        val projectEntityId = EntityID(projectId, ProjectsTable)
        if (!isMember(projectEntityId, userId)) return@withTransaction null
        ProjectMembershipsTable.selectAll()
            .where { ProjectMembershipsTable.projectId eq projectEntityId }
            .orderBy(ProjectMembershipsTable.userId to SortOrder.ASC)
            .toList()
            .mapNotNull { membership ->
                val member = ProjectUsersTable.selectAll()
                    .where { ProjectUsersTable.id eq membership[ProjectMembershipsTable.userId] }
                    .singleOrNull()?.toProjectUser() ?: return@mapNotNull null
                membership.toProjectMembership() to member
            }
    }

    override suspend fun invitePartner(
        projectId: Uuid,
        inviterUserId: Uuid,
        username: String
    ): InviteResult {
        val projectEntityId = EntityID(projectId, ProjectsTable)
        val result = try {
            database.withTransaction {
                val project =
                    ProjectsTable.selectAll().where { ProjectsTable.id eq projectEntityId }
                        .forUpdate()
                        .singleOrNull()?.let { toProject(it) }
                        ?: return@withTransaction InviteResult(InviteStatus.PROJECT_NOT_FOUND)
                if (project.ownerUserId != inviterUserId) {
                    return@withTransaction InviteResult(InviteStatus.NOT_OWNER)
                }
                val inviter = ProjectUsersTable.selectAll()
                    .where { ProjectUsersTable.id eq inviterUserId }
                    .singleOrNull()?.toProjectUser()
                    ?: return@withTransaction InviteResult(InviteStatus.NOT_OWNER)
                val invitee = ProjectUsersTable.selectAll()
                    .where { ProjectUsersTable.username eq normalizeUsername(username) }
                    .singleOrNull()?.toProjectUser()
                    ?: return@withTransaction InviteResult(InviteStatus.USER_NOT_FOUND)
                if (invitee.id == inviterUserId) return@withTransaction InviteResult(InviteStatus.SELF_INVITE)
                if (isMember(projectEntityId, invitee.id)) {
                    return@withTransaction InviteResult(InviteStatus.ALREADY_MEMBER)
                }
                if (ProjectInvitationsTable.selectAll().where {
                        (ProjectInvitationsTable.projectId eq projectEntityId) and
                                (ProjectInvitationsTable.inviteeUserId eq invitee.id) and
                                (ProjectInvitationsTable.status eq ProjectInvitationStatus.PENDING.name)
                    }.count() > 0
                ) {
                    return@withTransaction InviteResult(InviteStatus.DUPLICATE_PENDING)
                }
                val now = Clock.System.now()
                val invitationId = ProjectInvitationsTable.insertAndGetId { row ->
                    row[ProjectInvitationsTable.projectId] = projectEntityId
                    row[ProjectInvitationsTable.projectName] = project.name
                    row[ProjectInvitationsTable.inviterUserId] = inviterUserId
                    row[ProjectInvitationsTable.inviterUsername] = inviter.username
                    row[ProjectInvitationsTable.inviteeUserId] = invitee.id
                    row[ProjectInvitationsTable.inviteeUsername] = invitee.username
                    row[ProjectInvitationsTable.status] = ProjectInvitationStatus.PENDING.name
                    row[ProjectInvitationsTable.createdAt] = now
                    row[ProjectInvitationsTable.updatedAt] = now
                }
                val invitation = ProjectInvitation(
                    id = invitationId.value,
                    projectId = project.id,
                    projectName = project.name,
                    inviterUserId = inviterUserId,
                    inviterUsername = inviter.username,
                    inviteeUserId = invitee.id,
                    inviteeUsername = invitee.username,
                    status = ProjectInvitationStatus.PENDING,
                    createdAtEpochMs = now.toEpochMilliseconds()
                )
                InviteResult(InviteStatus.CREATED, invitation)
            }
        } catch (cause: Exception) {
            if (!cause.isUniqueViolation()) throw cause
            InviteResult(InviteStatus.DUPLICATE_PENDING)
        }
        return result
    }

    override suspend fun getInvitationsForUser(userId: Uuid): List<ProjectInvitation> =
        database.withTransaction {
            ProjectInvitationsTable.selectAll()
                .where { ProjectInvitationsTable.inviteeUserId eq userId }
                .orderBy(ProjectInvitationsTable.createdAt to SortOrder.DESC)
                .map { it.toProjectInvitation() }
                .toList()
        }

    override suspend fun respondToInvitation(
        invitationId: Uuid,
        userId: Uuid,
        accept: Boolean
    ): InvitationResponseResult = database.withTransaction {
        val invitationEntityId = EntityID(invitationId, ProjectInvitationsTable)
        val invitation = ProjectInvitationsTable.selectAll()
            .where { ProjectInvitationsTable.id eq invitationEntityId }
            .singleOrNull()?.toProjectInvitation()
            ?: return@withTransaction InvitationResponseResult(InvitationResponseStatus.NOT_FOUND)
        if (invitation.inviteeUserId != userId) {
            return@withTransaction InvitationResponseResult(InvitationResponseStatus.NOT_INVITEE)
        }
        if (invitation.status != ProjectInvitationStatus.PENDING) {
            return@withTransaction InvitationResponseResult(
                InvitationResponseStatus.ALREADY_RESPONDED,
                invitation
            )
        }
        val projectEntityId = EntityID(invitation.projectId, ProjectsTable)
        val projectExists = ProjectsTable.selectAll()
            .where { ProjectsTable.id eq projectEntityId }
            .forUpdate()
            .singleOrNull() != null
        if (!projectExists) {
            return@withTransaction InvitationResponseResult(InvitationResponseStatus.NOT_FOUND)
        }

        val now = Clock.System.now()
        val updatedStatus =
            if (accept) ProjectInvitationStatus.ACCEPTED else ProjectInvitationStatus.DECLINED
        val updatedCount = ProjectInvitationsTable.update({
            (ProjectInvitationsTable.id eq invitationEntityId) and
                    (ProjectInvitationsTable.inviteeUserId eq userId) and
                    (ProjectInvitationsTable.status eq ProjectInvitationStatus.PENDING.name)
        }) { row ->
            row[status] = updatedStatus.name
            row[updatedAt] = now
        }
        if (updatedCount == 0) {
            val current = ProjectInvitationsTable.selectAll()
                .where { ProjectInvitationsTable.id eq invitationEntityId }
                .singleOrNull()?.toProjectInvitation()
            return@withTransaction InvitationResponseResult(
                InvitationResponseStatus.ALREADY_RESPONDED,
                current
            )
        }
        if (accept && !isMember(projectEntityId, userId)) {
            ProjectMembershipsTable.insert { row ->
                row[ProjectMembershipsTable.projectId] = projectEntityId
                row[ProjectMembershipsTable.userId] = userId
                row[ProjectMembershipsTable.role] = ProjectMemberRole.PARTNER.name
                row[ProjectMembershipsTable.joinedAt] = now
                row[ProjectMembershipsTable.updatedAt] = now
            }
        }
        InvitationResponseResult(
            InvitationResponseStatus.UPDATED,
            invitation.copy(status = updatedStatus)
        )
    }

    override suspend fun getExpenses(projectId: Uuid, userId: Uuid): List<Expense>? =
        database.withTransaction {
            val projectEntityId = EntityID(projectId, ProjectsTable)
            if (!isMember(projectEntityId, userId)) return@withTransaction null
            ProjectExpensesTable.selectAll()
                .where { ProjectExpensesTable.projectId eq projectEntityId }
                .orderBy(ProjectExpensesTable.transactionDate to SortOrder.DESC)
                .toList()
                .map { toProjectExpense(it) }
        }

    override suspend fun createExpense(projectId: Uuid, userId: Uuid, expense: Expense): Expense? =
        database.withTransaction {
            val projectEntityId = EntityID(projectId, ProjectsTable)
            if (!isMember(projectEntityId, userId) || !isMember(
                    projectEntityId,
                    expense.payingPartnerId
                )
            ) {
                return@withTransaction null
            }
            val project = ProjectsTable.selectAll().where { ProjectsTable.id eq projectEntityId }
                .forUpdate()
                .singleOrNull()?.let { toProject(it) } ?: return@withTransaction null
            val canonicalCategory = if (project.expenseCategories.isEmpty()) {
                if (expense.categoryName != null) return@withTransaction null
                null
            } else {
                val requested = expense.categoryName?.trim() ?: return@withTransaction null
                project.expenseCategories.firstOrNull { it.equals(requested, ignoreCase = true) }
                    ?: return@withTransaction null
            }
            val partners = ProjectMembershipsTable.selectAll()
                .where { ProjectMembershipsTable.projectId eq projectEntityId }
                .orderBy(ProjectMembershipsTable.userId to SortOrder.ASC)
                .toList()
                .mapNotNull { membership ->
                    ProjectUsersTable.selectAll()
                        .where { ProjectUsersTable.id eq membership[ProjectMembershipsTable.userId] }
                        .singleOrNull()?.toProjectUser()
                        ?.let { user -> Partner(user.id, user.displayName, user.email) }
                }
            val now = Clock.System.now()
            val splits = ExpenseCalculator.calculateSplits(
                expense.totalAmount,
                expense.transactionDate,
                partners
            )
            val insertedId = ProjectExpensesTable.insertAndGetId { row ->
                row[ProjectExpensesTable.id] = EntityID(expense.id, ProjectExpensesTable)
                row[ProjectExpensesTable.projectId] = projectEntityId
                row[ProjectExpensesTable.title] = expense.title
                row[ProjectExpensesTable.category] = expense.category.name
                row[ProjectExpensesTable.categoryName] = canonicalCategory
                row[ProjectExpensesTable.totalAmount] = expense.totalAmount.toBigDecimal()
                row[ProjectExpensesTable.currency] = expense.currency
                row[ProjectExpensesTable.transactionDate] = expense.transactionDate
                row[ProjectExpensesTable.payingPartnerId] = expense.payingPartnerId
                row[ProjectExpensesTable.notes] = expense.notes
                row[ProjectExpensesTable.createdAt] = now
                row[ProjectExpensesTable.updatedAt] = now
            }
            splits.forEach { split ->
                ProjectExpenseSplitsTable.insert { row ->
                    row[ProjectExpenseSplitsTable.expenseId] = insertedId
                    row[ProjectExpenseSplitsTable.partnerId] = split.partnerId
                    row[ProjectExpenseSplitsTable.shareAmount] = split.shareAmount.toBigDecimal()
                    row[ProjectExpenseSplitsTable.dueDate] = split.dueDate
                    row[ProjectExpenseSplitsTable.createdAt] = now
                    row[ProjectExpenseSplitsTable.updatedAt] = now
                }
            }
            expense.copy(
                id = insertedId.value,
                categoryName = canonicalCategory,
                splits = splits,
                createdAtEpochMs = now.toEpochMilliseconds()
            )
        }

    override suspend fun deleteExpense(projectId: Uuid, userId: Uuid, expenseId: Uuid): Boolean? =
        database.withTransaction {
            val projectEntityId = EntityID(projectId, ProjectsTable)
            if (!isMember(projectEntityId, userId)) return@withTransaction null
            val expenseEntityId = EntityID(expenseId, ProjectExpensesTable)
            ProjectExpensesTable.deleteWhere {
                (ProjectExpensesTable.id eq expenseEntityId) and (ProjectExpensesTable.projectId eq projectEntityId)
            } > 0
        }

    override suspend fun getTranches(projectId: Uuid, userId: Uuid): List<TranchePayment>? =
        database.withTransaction {
            val projectEntityId = EntityID(projectId, ProjectsTable)
            if (!isMember(projectEntityId, userId)) return@withTransaction null
            ProjectTranchesTable.selectAll()
                .where { ProjectTranchesTable.projectId eq projectEntityId }
                .orderBy(ProjectTranchesTable.paymentDate to SortOrder.DESC)
                .map { it.toProjectTranche() }
                .toList()
        }

    override suspend fun createTranche(
        projectId: Uuid,
        userId: Uuid,
        payment: TranchePayment
    ): TranchePayment? = database.withTransaction {
        val projectEntityId = EntityID(projectId, ProjectsTable)
        if (payment.partnerId != userId || !isMember(
                projectEntityId,
                userId
            )
        ) return@withTransaction null
        val now = Clock.System.now()
        val insertedId = ProjectTranchesTable.insertAndGetId { row ->
            row[ProjectTranchesTable.id] = EntityID(payment.id, ProjectTranchesTable)
            row[ProjectTranchesTable.projectId] = projectEntityId
            row[ProjectTranchesTable.partnerId] = payment.partnerId
            row[ProjectTranchesTable.amount] = payment.amount.toBigDecimal()
            row[ProjectTranchesTable.paymentDate] = payment.paymentDate
            row[ProjectTranchesTable.notes] = payment.notes
            row[ProjectTranchesTable.referenceNumber] = payment.referenceNumber
            row[ProjectTranchesTable.createdAt] = now
            row[ProjectTranchesTable.updatedAt] = now
        }
        payment.copy(
            id = insertedId.value,
            createdAtEpochMs = now.toEpochMilliseconds()
        )
    }

    private suspend fun isMember(projectId: EntityID<Uuid>, userId: Uuid): Boolean =
        ProjectMembershipsTable.selectAll().where {
            (ProjectMembershipsTable.projectId eq projectId) and
                    (ProjectMembershipsTable.userId eq userId)
        }.count() > 0

    private suspend fun toProjectExpense(row: ResultRow): Expense {
        val expenseEntityId = row[ProjectExpensesTable.id]
        val splits = ProjectExpenseSplitsTable.selectAll()
            .where { ProjectExpenseSplitsTable.expenseId eq expenseEntityId }
            .orderBy(ProjectExpenseSplitsTable.partnerId to SortOrder.ASC)
            .map { split ->
                ExpenseSplit(
                    partnerId = split[ProjectExpenseSplitsTable.partnerId],
                    shareAmount = split[ProjectExpenseSplitsTable.shareAmount].toDouble(),
                    dueDate = split[ProjectExpenseSplitsTable.dueDate]
                )
            }
            .toList()
        return Expense(
            id = expenseEntityId.value,
            title = row[ProjectExpensesTable.title],
            category = ExpenseCategory.fromString(
                row[ProjectExpensesTable.category]
            ),
            totalAmount = row[ProjectExpensesTable.totalAmount].toDouble(),
            currency = row[ProjectExpensesTable.currency],
            transactionDate = row[ProjectExpensesTable.transactionDate],
            payingPartnerId = row[ProjectExpensesTable.payingPartnerId],
            notes = row[ProjectExpensesTable.notes],
            splits = splits,
            createdAtEpochMs = row[ProjectExpensesTable.createdAt].toEpochMilliseconds(),
            categoryName = row[ProjectExpensesTable.categoryName]
        )
    }

    private suspend fun toProject(row: ResultRow): Project {
        val projectEntityId = row[ProjectsTable.id]
        val categories = ProjectExpenseCategoriesTable.selectAll()
            .where { ProjectExpenseCategoriesTable.projectId eq projectEntityId }
            .orderBy(ProjectExpenseCategoriesTable.position to SortOrder.ASC)
            .map { it[ProjectExpenseCategoriesTable.categoryName] }
            .toList()
        return Project(
            id = projectEntityId.value,
            name = row[ProjectsTable.name],
            description = row[ProjectsTable.description],
            ownerUserId = row[ProjectsTable.ownerUserId],
            createdAtEpochMs = row[ProjectsTable.createdAt].toEpochMilliseconds(),
            expenseCategories = categories
        )
    }

    private fun ResultRow.toProjectUser() = ProjectUser(
        id = this[ProjectUsersTable.id].value,
        username = this[ProjectUsersTable.username],
        displayName = this[ProjectUsersTable.displayName],
        email = this[ProjectUsersTable.email]
    )

    private fun ResultRow.toProjectMembership() = ProjectMembership(
        projectId = this[ProjectMembershipsTable.projectId].value,
        userId = this[ProjectMembershipsTable.userId],
        role = ProjectMemberRole.valueOf(this[ProjectMembershipsTable.role]),
        joinedAtEpochMs = this[ProjectMembershipsTable.joinedAt].toEpochMilliseconds()
    )

    private fun ResultRow.toProjectInvitation() = ProjectInvitation(
        id = this[ProjectInvitationsTable.id].value,
        projectId = this[ProjectInvitationsTable.projectId].value,
        projectName = this[ProjectInvitationsTable.projectName],
        inviterUserId = this[ProjectInvitationsTable.inviterUserId],
        inviterUsername = this[ProjectInvitationsTable.inviterUsername],
        inviteeUserId = this[ProjectInvitationsTable.inviteeUserId],
        inviteeUsername = this[ProjectInvitationsTable.inviteeUsername],
        status = ProjectInvitationStatus.valueOf(this[ProjectInvitationsTable.status]),
        createdAtEpochMs = this[ProjectInvitationsTable.createdAt].toEpochMilliseconds()
    )

    private fun ResultRow.toProjectTranche() = TranchePayment(
        id = this[ProjectTranchesTable.id].value,
        partnerId = this[ProjectTranchesTable.partnerId],
        amount = this[ProjectTranchesTable.amount].toDouble(),
        paymentDate = this[ProjectTranchesTable.paymentDate],
        notes = this[ProjectTranchesTable.notes],
        referenceNumber = this[ProjectTranchesTable.referenceNumber],
        createdAtEpochMs = this[ProjectTranchesTable.createdAt].toEpochMilliseconds()
    )

    private fun normalizeUsername(username: String): String = username.trim().lowercase(Locale.ROOT)

    private fun normalizeCategory(name: String): String = name.trim().lowercase(Locale.ROOT)

    private fun Throwable.isUniqueViolation(): Boolean =
        generateSequence(this) { it.cause }.any { cause ->
            (cause is R2dbcException && cause.sqlState == "23505") ||
                    (cause is SQLException && cause.sqlState == "23505")
        }

    private companion object {
        const val MAX_CATEGORY_LENGTH = 255
    }
}

internal suspend fun <T> R2dbcDatabase.withTransaction(block: suspend R2dbcTransaction.() -> T): T =
    suspendTransaction(db = this) { block() }

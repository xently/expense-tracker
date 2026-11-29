package co.ke.xently.expense.tracker.server.routes

import co.ke.xently.expense.tracker.calculator.LedgerCalculator
import co.ke.xently.expense.tracker.calculator.RevenueSplitCalculator
import co.ke.xently.expense.tracker.model.CreateProjectRequest
import co.ke.xently.expense.tracker.model.Expense
import co.ke.xently.expense.tracker.model.ExpenseCategory
import co.ke.xently.expense.tracker.model.InviteProjectPartnerRequest
import co.ke.xently.expense.tracker.model.MyProjectsResponse
import co.ke.xently.expense.tracker.model.Partner
import co.ke.xently.expense.tracker.model.ProjectMembership
import co.ke.xently.expense.tracker.model.ProjectUser
import co.ke.xently.expense.tracker.model.RegistrationRequest
import co.ke.xently.expense.tracker.model.RespondToInvitationRequest
import co.ke.xently.expense.tracker.model.ServerEvent
import co.ke.xently.expense.tracker.model.TranchePayment
import co.ke.xently.expense.tracker.server.repository.InvitationResponseStatus
import co.ke.xently.expense.tracker.server.repository.InviteStatus
import co.ke.xently.expense.tracker.server.repository.ProjectRepository
import co.ke.xently.expense.tracker.server.repository.RegistrationStatus
import co.ke.xently.expense.tracker.server.repository.normalizeExpenseCategories
import co.ke.xently.expense.tracker.server.sse.EventBroadcaster
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.oidc.OidcToken
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sse.sse
import io.ktor.sse.ServerSentEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.supervisorScope
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.parseOrNull
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.uuid.Uuid

@Serializable
data class ProjectMemberResponse(
    val user: ProjectUser,
    val membership: ProjectMembership
)

@Serializable
data class ProjectRevenueSplitRequest(
    val grossFactoryPayout: Double,
    val harvestOperationsExpenses: Double
)

fun Route.projectRoutes(
    projectRepository: ProjectRepository,
    eventBroadcaster: EventBroadcaster = EventBroadcaster()
) {
    route("/api/v1") {
        post("/me/profile") {
            val authenticatedUser = call.authenticatedUser()
                ?: return@post call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val request = call.receive<RegistrationRequest>()
            val username = request.username.trim().lowercase()
            val displayName = request.displayName.trim()
            if (username.isBlank()) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Username is required")
                )
            }
            if (displayName.isBlank()) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Display name is required")
                )
            }
            val result = projectRepository.registerUser(
                ProjectUser(
                    id = authenticatedUser.id,
                    username = username,
                    displayName = displayName,
                    email = authenticatedUser.email
                )
            )
            when (result.status) {
                RegistrationStatus.CREATED -> call.respond(HttpStatusCode.Created, result.user!!)
                RegistrationStatus.ALREADY_REGISTERED -> call.respond(
                    HttpStatusCode.OK,
                    result.user!!
                )

                RegistrationStatus.USERNAME_TAKEN -> call.respond(
                    HttpStatusCode.Conflict,
                    mapOf("error" to "Username is already registered")
                )
            }
        }

        get("/me/profile") {
            val user = call.authenticatedUser()
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val existing = projectRepository.getUserById(userId = user.id)
            if (existing != null) {
                return@get call.respond(existing)
            }
            val defaultUsername = user.preferredUsername?.trim()?.lowercase()
            val defaultDisplayName = user.displayName?.trim()
            if (
                !defaultUsername.isNullOrBlank() &&
                !defaultDisplayName.isNullOrBlank()
            ) {
                val registration = projectRepository.registerUser(
                    ProjectUser(
                        id = user.id,
                        username = defaultUsername,
                        displayName = defaultDisplayName,
                        email = user.email
                    )
                )
                if (registration.status == RegistrationStatus.CREATED ||
                    registration.status == RegistrationStatus.ALREADY_REGISTERED
                ) {
                    return@get call.respond(registration.user!!)
                }
            }
            call.respond(
                HttpStatusCode.NotFound,
                mapOf("error" to "Profile not registered")
            )
        }

        get("/me/projects") {
            val user = call.authenticatedUser()
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projects = projectRepository.getProjectsForUser(userId = user.id)
            call.respond(
                MyProjectsResponse(
                    projects = projects,
                    defaultProjectId = projects.singleOrNull()?.id
                )
            )
        }

        get("/me/invitations") {
            val user = call.authenticatedUser()
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            call.respond(projectRepository.getInvitationsForUser(user.id))
        }

        post("/projects") {
            val user = call.authenticatedUser()
                ?: return@post call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            if (projectRepository.getUserById(userId = user.id) == null) {
                return@post call.respond(
                    HttpStatusCode.Conflict,
                    mapOf("error" to "Register a username before creating a project")
                )
            }
            val request = call.receive<CreateProjectRequest>()
            if (request.name.isBlank()) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project name is required")
                )
            }
            val expenseCategories =
                normalizeExpenseCategories(categories = request.expenseCategories)
                    ?: return@post call.respond(
                        HttpStatusCode.BadRequest,
                        mapOf("error" to "Expense categories must be non-blank and unique")
                    )
            val project = projectRepository.createProject(
                ownerUserId = user.id,
                name = request.name,
                description = request.description,
                expenseCategories = expenseCategories
            ) ?: return@post call.respond(
                HttpStatusCode.Conflict,
                mapOf("error" to "Project owner profile not found")
            )
            call.respond(HttpStatusCode.Created, project)
        }

        get("/projects/{projectId}") {
            val user = call.authenticatedUser()
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@get call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val project = projectRepository.getProjectForMember(
                projectId = projectId,
                userId = user.id
            ) ?: return@get call.respond(
                HttpStatusCode.NotFound,
                mapOf("error" to "Project not found")
            )
            call.respond(project)
        }

        get("/projects/{projectId}/members") {
            val user = call.authenticatedUser()
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@get call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val members = projectRepository.getMemberships(
                projectId = projectId,
                userId = user.id
            ) ?: return@get call.respond(
                HttpStatusCode.NotFound,
                mapOf("error" to "Project not found")
            )
            call.respond(members.map { (membership, profile) ->
                ProjectMemberResponse(user = profile, membership = membership)
            })
        }

        post("/projects/{projectId}/invitations") {
            val user = call.authenticatedUser()
                ?: return@post call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val request = call.receive<InviteProjectPartnerRequest>()
            if (request.username.isBlank()) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Username is required")
                )
            }
            val result = projectRepository.invitePartner(
                projectId = projectId,
                inviterUserId = user.id,
                username = request.username
            )
            when (result.status) {
                InviteStatus.CREATED -> call.respond(HttpStatusCode.Created, result.invitation!!)
                InviteStatus.NOT_OWNER -> call.respond(
                    HttpStatusCode.Forbidden,
                    mapOf("error" to "Only the project owner can invite partners")
                )

                InviteStatus.PROJECT_NOT_FOUND -> call.respond(
                    HttpStatusCode.NotFound,
                    mapOf("error" to "Project not found")
                )

                InviteStatus.USER_NOT_FOUND -> call.respond(
                    HttpStatusCode.NotFound,
                    mapOf("error" to "Registered username not found")
                )

                InviteStatus.ALREADY_MEMBER -> call.respond(
                    HttpStatusCode.Conflict,
                    mapOf("error" to "User is already a project partner")
                )

                InviteStatus.DUPLICATE_PENDING -> call.respond(
                    HttpStatusCode.Conflict,
                    mapOf("error" to "Invitation is already pending")
                )

                InviteStatus.SELF_INVITE -> call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project owner is already a member")
                )
            }
        }

        post("/invitations/{invitationId}/respond") {
            val user = call.authenticatedUser()
                ?: return@post call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val invitationId = call.parameters["invitationId"]?.let(Uuid::parse)
                ?: return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Invitation id is required")
                )
            val request = call.receive<RespondToInvitationRequest>()
            val result = projectRepository.respondToInvitation(
                invitationId = invitationId,
                userId = user.id,
                accept = request.accept
            )
            when (result.status) {
                InvitationResponseStatus.UPDATED -> call.respond(
                    HttpStatusCode.OK,
                    result.invitation!!
                )

                InvitationResponseStatus.NOT_FOUND -> call.respond(
                    HttpStatusCode.NotFound,
                    mapOf("error" to "Invitation not found")
                )

                InvitationResponseStatus.NOT_INVITEE -> call.respond(
                    HttpStatusCode.Forbidden,
                    mapOf("error" to "Invitation belongs to another user")
                )

                InvitationResponseStatus.ALREADY_RESPONDED -> call.respond(
                    HttpStatusCode.Conflict,
                    result.invitation!!
                )
            }
        }

        get("/projects/{projectId}/expenses") {
            val user = call.authenticatedUser()
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@get call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val expenses = projectRepository.getExpenses(
                projectId = projectId,
                userId = user.id
            ) ?: return@get call.respond(
                HttpStatusCode.NotFound,
                mapOf("error" to "Project not found")
            )
            call.respond(expenses)
        }

        post("/projects/{projectId}/expenses") {
            val user = call.authenticatedUser()
                ?: return@post call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val request = call.receive<CreateExpenseRequest>()
            if (request.title.isBlank() || request.totalAmount <= 0.0 || !request.totalAmount.isFinite()) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Title and a positive finite amount are required")
                )
            }
            val transactionDate = LocalDate.parseOrNull(request.transactionDate)
                ?: return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Transaction date must be YYYY-MM-DD")
                )
            val projectMembers = projectRepository.getMemberships(
                projectId = projectId,
                userId = user.id
            ) ?: return@post call.respond(
                HttpStatusCode.NotFound,
                mapOf("error" to "Project not found")
            )
            val project = projectRepository.getProjectForMember(
                projectId = projectId,
                userId = user.id
            ) ?: return@post call.respond(
                HttpStatusCode.NotFound,
                mapOf("error" to "Project not found")
            )
            if (request.payingPartnerId !in projectMembers.map { it.second.id }) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Paying partner must be a project member")
                )
            }
            val categoryName = if (project.expenseCategories.isEmpty()) {
                if (request.categoryName != null) {
                    return@post call.respond(
                        HttpStatusCode.BadRequest,
                        mapOf("error" to "Custom categories are not configured for this project")
                    )
                }
                null
            } else {
                val requestedCategory = request.categoryName?.trim()
                    ?: return@post call.respond(
                        HttpStatusCode.BadRequest,
                        mapOf("error" to "A project expense category is required")
                    )
                project.expenseCategories.firstOrNull {
                    it.equals(requestedCategory, ignoreCase = true)
                } ?: return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Expense category is not configured for this project")
                )
            }
            val expense = Expense(
                id = Uuid.generateV7(),
                title = request.title.trim(),
                category = ExpenseCategory.fromString(categoryName ?: request.category),
                categoryName = categoryName,
                totalAmount = request.totalAmount,
                currency = request.currency,
                transactionDate = transactionDate,
                payingPartnerId = request.payingPartnerId,
                notes = request.notes,
                createdAtEpochMs = System.currentTimeMillis()
            )
            val saved = projectRepository.createExpense(
                projectId = projectId,
                userId = user.id,
                expense = expense
            ) ?: return@post call.respond(
                HttpStatusCode.Forbidden,
                mapOf("error" to "Project access changed; retry the request")
            )
            eventBroadcaster.broadcast(
                ServerEvent.ExpenseCreated(
                    expense = saved,
                    projectId = projectId,
                )
            )
            call.respond(HttpStatusCode.Created, saved)
        }

        delete("/projects/{projectId}/expenses/{expenseId}") {
            val user = call.authenticatedUser()
                ?: return@delete call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@delete call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val expenseId = call.parameters["expenseId"]?.let(Uuid::parse)
                ?: return@delete call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Expense id is required")
                )
            val deleted = projectRepository.deleteExpense(projectId, user.id, expenseId)
                ?: return@delete call.respond(
                    HttpStatusCode.NotFound,
                    mapOf("error" to "Project not found")
                )
            if (deleted) {
                eventBroadcaster.broadcast(
                    ServerEvent.ExpenseDeleted(
                        expenseId = expenseId,
                        projectId = projectId,
                    )
                )
                call.respond(HttpStatusCode.OK, mapOf("deleted" to true))
            } else {
                call.respond(HttpStatusCode.NotFound, mapOf("error" to "Expense not found"))
            }
        }

        get("/projects/{projectId}/tranches") {
            val user = call.authenticatedUser()
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@get call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val tranches = projectRepository.getTranches(projectId, user.id)
                ?: return@get call.respond(
                    HttpStatusCode.NotFound,
                    mapOf("error" to "Project not found")
                )
            call.respond(tranches)
        }

        post("/projects/{projectId}/tranches") {
            val user = call.authenticatedUser()
                ?: return@post call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val request = call.receive<CreateTrancheRequest>()
            if (request.amount <= 0.0 || !request.amount.isFinite()) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "A positive finite amount is required")
                )
            }
            if (request.partnerId != user.id) {
                return@post call.respond(
                    HttpStatusCode.Forbidden,
                    mapOf("error" to "Partners can only record their own contributions")
                )
            }
            val paymentDate = LocalDate.parseOrNull(request.paymentDate)
                ?: return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Payment date must be YYYY-MM-DD")
                )
            val payment = TranchePayment(
                id = Uuid.generateV7(),
                partnerId = user.id,
                amount = request.amount,
                paymentDate = paymentDate,
                notes = request.notes,
                referenceNumber = request.referenceNumber,
                createdAtEpochMs = System.currentTimeMillis()
            )
            val saved = projectRepository.createTranche(
                projectId = projectId,
                userId = user.id,
                payment = payment
            ) ?: return@post call.respond(
                HttpStatusCode.NotFound,
                mapOf("error" to "Project not found")
            )
            eventBroadcaster.broadcast(
                ServerEvent.TranchePaymentRecorded(
                    payment = saved,
                    projectId = projectId,
                )
            )
            call.respond(HttpStatusCode.Created, saved)
        }

        sse("/projects/{projectId}/events/stream") {
            val user = call.authenticatedUser() ?: return@sse
            val projectId = call.parameters["projectId"]?.let(Uuid::parseOrNull) ?: return@sse
            projectRepository.getProjectForMember(projectId = projectId, userId = user.id)
                ?: return@sse
            val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            try {
                send(ServerSentEvent(data = """{"status":"connected"}""", event = "Connected"))
                eventBroadcaster.events.filter { it.projectId == projectId }.collect { event ->
                    val eventName = event::class.simpleName ?: "ServerEvent"
                    val eventData = json.encodeToString(ServerEvent.serializer(), event)
                    send(ServerSentEvent(data = eventData, event = eventName))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }

        get("/projects/{projectId}/dashboard") {
            val user = call.authenticatedUser()
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@get call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            supervisorScope {
                val members = projectRepository.getMemberships(
                    userId = user.id,
                    projectId = projectId,
                ) ?: return@supervisorScope call.respond(
                    status = HttpStatusCode.NotFound,
                    message = mapOf("error" to "Project not found")
                )
                val expenses = async {
                    projectRepository.getExpenses(
                        projectId = projectId,
                        userId = user.id
                    ).orEmpty()
                }
                val tranches = async {
                    projectRepository.getTranches(
                        projectId = projectId,
                        userId = user.id
                    ).orEmpty()
                }
                val partners = members.map { (_, profile) ->
                    Partner(id = profile.id, name = profile.displayName, email = profile.email)
                }
                val date =
                    call.request.queryParameters["asOfDate"]?.let(LocalDate::parseOrNull)
                        ?: Clock.System.now()
                            .toLocalDateTime(TimeZone.currentSystemDefault()).date
                call.respond(
                    LedgerCalculator.computeDashboardSummary(
                        expenses = expenses.await(),
                        tranches = tranches.await(),
                        notifications = emptyList(),
                        partners = partners,
                        asOfDate = date
                    )
                )
            }
        }

        post("/projects/{projectId}/revenue-split") {
            val user = call.authenticatedUser()
                ?: return@post call.respond(
                    HttpStatusCode.Unauthorized,
                    mapOf("error" to "Unauthorized")
                )
            val projectId = call.parameters["projectId"]?.let(Uuid::parse)
                ?: return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Project id is required")
                )
            val members = projectRepository.getMemberships(projectId = projectId, userId = user.id)
                ?: return@post call.respond(
                    HttpStatusCode.NotFound,
                    mapOf("error" to "Project not found")
                )
            val request = call.receive<ProjectRevenueSplitRequest>()
            if (request.grossFactoryPayout < 0.0 || request.harvestOperationsExpenses < 0.0 ||
                !request.grossFactoryPayout.isFinite() || !request.harvestOperationsExpenses.isFinite()
            ) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Payout values must be finite and non-negative")
                )
            }
            val ledger = supervisorScope {
                val expenses = async {
                    projectRepository.getExpenses(projectId = projectId, userId = user.id)
                        .orEmpty()
                }
                val tranches = async {
                    projectRepository.getTranches(projectId = projectId, userId = user.id)
                        .orEmpty()
                }
                val partners = members.map { (_, profile) ->
                    Partner(id = profile.id, name = profile.displayName, email = profile.email)
                }
                val date = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
                LedgerCalculator.computePartnerSummaries(
                    expenses = expenses.await(),
                    tranches = tranches.await(),
                    partners = partners,
                    asOfDate = date,
                )
            }
            call.respond(
                RevenueSplitCalculator.calculate(
                    grossFactoryPayout = request.grossFactoryPayout,
                    harvestOperationsExpenses = request.harvestOperationsExpenses,
                    partnerLedgerSummaries = ledger,
                )
            )
        }
    }
}

private data class OidcUser(
    val id: Uuid,
    val email: String,
    val preferredUsername: String? = null,
    val displayName: String? = null
)

private fun ApplicationCall.authenticatedUser(): OidcUser? {
    val token = principal<OidcToken.Access>() ?: return null
    val subject = token.claims.subject?.takeIf { it.isNotBlank() } ?: return null
    val userId = Uuid.parseOrNull(subject)
        ?: deterministicUuidFromSubject(subject)
    val userInfo = token.userInfo
    val email = userInfo?.email?.takeIf { it.isNotBlank() }.orEmpty()
    val preferredUsername = userInfo?.preferredUsername?.takeIf { it.isNotBlank() }
        ?: email.substringBefore('@').takeIf { it.isNotBlank() }
    val displayName = userInfo?.name?.takeIf { it.isNotBlank() }
        ?: listOfNotNull(
            userInfo?.givenName?.takeIf { it.isNotBlank() },
            userInfo?.familyName?.takeIf { it.isNotBlank() }
        ).joinToString(" ").takeIf { it.isNotBlank() }
        ?: preferredUsername
    return OidcUser(
        id = userId,
        email = email,
        preferredUsername = preferredUsername,
        displayName = displayName
    )
}

private fun deterministicUuidFromSubject(subject: String): Uuid {
    val digest = MessageDigest.getInstance("SHA-256").digest("oidc:$subject".toByteArray())
    val bytes = digest.copyOf(16)
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x50).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    return Uuid.fromByteArray(bytes)
}
package co.ke.xently.expense.tracker.server

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable

abstract class ApiError(
    val statusCode: HttpStatusCode,
    val errorCode: String,
    override val message: String
) : RuntimeException(message) {
    fun toResponse(): Response {
        return Response(code = errorCode, error = message)
    }

    @Serializable
    data class Response(val code: String, val error: String)
}

class NotFoundException(message: String? = null) : ApiError(
    statusCode = HttpStatusCode.NotFound,
    errorCode = "NOT_FOUND",
    message = message ?: "Resource not found"
)

class MissingProjectIdException(message: String? = null) : ApiError(
    statusCode = HttpStatusCode.BadRequest,
    errorCode = "MISSING_PROJECT_ID",
    message = message ?: "Project id is required"
)

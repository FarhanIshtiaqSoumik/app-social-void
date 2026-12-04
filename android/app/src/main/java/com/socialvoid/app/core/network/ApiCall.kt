package com.socialvoid.app.core.network

import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.common.toAppError
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import retrofit2.HttpException

/**
 * Unwraps the standard response envelope and converts every failure (HTTP status, error envelope,
 * network or parsing problem) into an [AppError] with the server's code, message and Retry-After.
 */
suspend fun <T> apiCall(block: suspend () -> ApiEnvelope<T>): T {
    try {
        val envelope = block()
        if (envelope.success) {
            @Suppress("UNCHECKED_CAST")
            return envelope.data as T
        }
        throw envelope.error.toAppError(status = null, retryAfter = null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpException) {
        throw httpError(e)
    } catch (e: AppError) {
        throw e
    } catch (e: Throwable) {
        throw e.toAppError()
    }
}

private fun httpError(e: HttpException): AppError {
    val status = e.code()
    val retryAfter = e.response()?.headers()?.get("Retry-After")?.trim()?.toLongOrNull()
    val raw = try { e.response()?.errorBody()?.string() } catch (_: Exception) { null }
    val parsed = raw?.let {
        try { NetworkJson.json.decodeFromString(ApiEnvelope.serializer(kotlinx.serialization.json.JsonObject.serializer()), it).error } catch (_: Exception) { null }
    }
    if (parsed != null) return parsed.toAppError(status, retryAfter)
    val code = when {
        status == 401 -> ErrorCode.AUTH_INVALID
        status == 403 -> ErrorCode.PERMISSION_DENIED
        status == 404 -> ErrorCode.RESOURCE_NOT_FOUND
        status == 409 -> ErrorCode.RESOURCE_CONFLICT
        status == 413 -> ErrorCode.MEDIA_TOO_LARGE
        status == 415 -> ErrorCode.MEDIA_UNSUPPORTED
        status == 429 -> ErrorCode.RATE_LIMITED
        status >= 500 -> ErrorCode.SERVER_UNAVAILABLE
        else -> ErrorCode.UNKNOWN_ERROR
    }
    return AppError(code, AppError.defaultMessage(code), retryable = status >= 500 || status == 429, retryAfterSeconds = retryAfter, httpStatus = status)
}

fun ApiErrorBody?.toAppError(status: Int?, retryAfter: Long?): AppError {
    if (this == null) return AppError.of(ErrorCode.UNKNOWN_ERROR, retryable = true)
    val code = ErrorCode.parse(code)
    return AppError(
        code = code,
        message = message.ifBlank { AppError.defaultMessage(code) },
        retryable = retryable,
        retryAfterSeconds = retryAfter ?: (details?.get("retry_after_seconds") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull(),
        httpStatus = status,
        details = details,
    )
}

object NetworkJson {
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
        encodeDefaults = true
        isLenient = true
        namingStrategy = kotlinx.serialization.json.JsonNamingStrategy.SnakeCase
    }
}

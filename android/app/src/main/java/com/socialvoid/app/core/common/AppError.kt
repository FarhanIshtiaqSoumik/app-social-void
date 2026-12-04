package com.socialvoid.app.core.common

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Error codes shared with the backend (PRD §17.1) plus a few backend-specific additions. */
enum class ErrorCode {
    NETWORK_ERROR, NETWORK_TIMEOUT, SERVER_UNAVAILABLE, DATABASE_UNAVAILABLE,
    AUTH_INVALID, AUTH_EXPIRED, AUTH_REQUIRED, AUTH_PROVIDER_ERROR, AUTH_RECENT_LOGIN_REQUIRED,
    SESSION_REVOKED, EMAIL_NOT_VERIFIED, REGISTRATION_REQUIRED, ACCOUNT_SUSPENDED, ACCOUNT_DISABLED,
    VALIDATION_ERROR, PERMISSION_DENIED, RESOURCE_NOT_FOUND, RESOURCE_CONFLICT, RATE_LIMITED,
    USERNAME_TAKEN, DUPLICATE_CONTENT, ALREADY_REPORTED,
    UPLOAD_FAILED, DOWNLOAD_FAILED, MEDIA_UNSUPPORTED, MEDIA_TOO_LARGE,
    MESSAGE_FAILED, MESSAGE_DUPLICATE, WEBSOCKET_DISCONNECTED, SYNC_FAILED, METHOD_NOT_ALLOWED,
    UNKNOWN_ERROR;

    companion object {
        fun parse(value: String?): ErrorCode = entries.firstOrNull { it.name == value } ?: UNKNOWN_ERROR
    }
}

/** What the UI should offer the user to recover from an error. */
enum class RecoveryAction { RETRY, WAIT, SIGN_IN_AGAIN, VERIFY_EMAIL, COMPLETE_REGISTRATION, EDIT_INPUT, GO_BACK, NONE }

/**
 * Normalised application error. Every failure in the app is converted into this type so that
 * screens can show a consistent message, retry button and recovery action.
 */
class AppError(
    val code: ErrorCode,
    override val message: String,
    val retryable: Boolean = false,
    val retryAfterSeconds: Long? = null,
    val httpStatus: Int? = null,
    val details: JsonObject? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {

    val recovery: RecoveryAction
        get() = when (code) {
            ErrorCode.AUTH_INVALID, ErrorCode.AUTH_EXPIRED, ErrorCode.AUTH_REQUIRED, ErrorCode.SESSION_REVOKED,
            ErrorCode.AUTH_RECENT_LOGIN_REQUIRED -> RecoveryAction.SIGN_IN_AGAIN
            ErrorCode.EMAIL_NOT_VERIFIED -> RecoveryAction.VERIFY_EMAIL
            ErrorCode.REGISTRATION_REQUIRED -> RecoveryAction.COMPLETE_REGISTRATION
            ErrorCode.RATE_LIMITED -> RecoveryAction.WAIT
            ErrorCode.VALIDATION_ERROR, ErrorCode.USERNAME_TAKEN, ErrorCode.DUPLICATE_CONTENT, ErrorCode.MEDIA_TOO_LARGE,
            ErrorCode.MEDIA_UNSUPPORTED -> RecoveryAction.EDIT_INPUT
            ErrorCode.RESOURCE_NOT_FOUND, ErrorCode.PERMISSION_DENIED -> RecoveryAction.GO_BACK
            else -> if (retryable) RecoveryAction.RETRY else RecoveryAction.NONE
        }

    /** Validation messages per field returned by the backend (details.fields). */
    fun fieldErrors(): Map<String, String> {
        val fields = details?.get("fields") as? JsonObject ?: return emptyMap()
        return fields.mapValues { (_, v) ->
            (v as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: ""
        }.filterValues { it.isNotBlank() }
    }

    companion object {
        /** User-facing default message for each code (used when the server sends none). */
        fun defaultMessage(code: ErrorCode): String = when (code) {
            ErrorCode.NETWORK_ERROR -> "You're offline. Check your connection and try again."
            ErrorCode.NETWORK_TIMEOUT -> "The connection timed out. Please try again."
            ErrorCode.SERVER_UNAVAILABLE -> "Social Void is temporarily unavailable. Please try again shortly."
            ErrorCode.DATABASE_UNAVAILABLE -> "The service is waking up. This can take a few seconds — please retry."
            ErrorCode.AUTH_INVALID, ErrorCode.AUTH_EXPIRED -> "Your session has expired. Please sign in again."
            ErrorCode.AUTH_REQUIRED -> "Please sign in to continue."
            ErrorCode.AUTH_PROVIDER_ERROR -> "Sign-in failed with the selected provider. Please try again."
            ErrorCode.AUTH_RECENT_LOGIN_REQUIRED -> "For your security, please sign in again to continue."
            ErrorCode.SESSION_REVOKED -> "This device was signed out. Please sign in again."
            ErrorCode.EMAIL_NOT_VERIFIED -> "Please verify your email address first."
            ErrorCode.REGISTRATION_REQUIRED -> "Finish setting up your profile to continue."
            ErrorCode.ACCOUNT_SUSPENDED -> "This account is suspended."
            ErrorCode.ACCOUNT_DISABLED -> "This account is no longer available."
            ErrorCode.VALIDATION_ERROR -> "Please check the highlighted information."
            ErrorCode.PERMISSION_DENIED -> "You don't have permission to do that."
            ErrorCode.RESOURCE_NOT_FOUND -> "This content is no longer available."
            ErrorCode.RESOURCE_CONFLICT -> "This was changed somewhere else. Refresh and try again."
            ErrorCode.RATE_LIMITED -> "You're doing that too often. Please wait a moment."
            ErrorCode.USERNAME_TAKEN -> "That username is already taken."
            ErrorCode.DUPLICATE_CONTENT -> "You just posted the same thing."
            ErrorCode.ALREADY_REPORTED -> "You've already reported this."
            ErrorCode.UPLOAD_FAILED -> "The upload failed. Please try again."
            ErrorCode.DOWNLOAD_FAILED -> "The download failed. Please try again."
            ErrorCode.MEDIA_UNSUPPORTED -> "This file type isn't supported."
            ErrorCode.MEDIA_TOO_LARGE -> "This file is too large."
            ErrorCode.MESSAGE_FAILED -> "The message couldn't be sent."
            ErrorCode.MESSAGE_DUPLICATE -> "This message was already sent."
            ErrorCode.WEBSOCKET_DISCONNECTED -> "Reconnecting to live updates…"
            ErrorCode.SYNC_FAILED -> "Some changes couldn't sync yet. We'll keep trying."
            ErrorCode.METHOD_NOT_ALLOWED -> "This action isn't supported."
            ErrorCode.UNKNOWN_ERROR -> "Something went wrong. Please try again."
        }

        fun of(code: ErrorCode, message: String? = null, retryable: Boolean = false) =
            AppError(code, message ?: defaultMessage(code), retryable)
    }
}

/** Converts any throwable into an [AppError]. Cancellation is never swallowed. */
fun Throwable.toAppError(): AppError = when (this) {
    is CancellationException -> throw this
    is AppError -> this
    is SocketTimeoutException, is InterruptedIOException -> AppError.of(ErrorCode.NETWORK_TIMEOUT, retryable = true)
    is UnknownHostException -> AppError.of(ErrorCode.NETWORK_ERROR, retryable = true)
    is IOException -> AppError(ErrorCode.NETWORK_ERROR, AppError.defaultMessage(ErrorCode.NETWORK_ERROR), retryable = true, cause = this)
    is SerializationException -> AppError(ErrorCode.UNKNOWN_ERROR, "We received an unexpected response. Please update the app or try again.", cause = this)
    else -> AppError(ErrorCode.UNKNOWN_ERROR, AppError.defaultMessage(ErrorCode.UNKNOWN_ERROR), retryable = true, cause = this)
}

/** Runs [block] and wraps the outcome, mapping failures to [AppError]. */
suspend inline fun <T> appResult(crossinline block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: Throwable) {
    Result.failure(e.toAppError())
}

val Result<*>.appError: AppError? get() = exceptionOrNull() as? AppError

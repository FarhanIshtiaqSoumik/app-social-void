package com.socialvoid.app.core.ui

import com.socialvoid.app.core.common.AppError
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class ToastKind { INFO, SUCCESS, ERROR, WARNING }

data class Toast(
    val message: String,
    val kind: ToastKind = ToastKind.INFO,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    /** Toasts with the same key replace each other instead of stacking (PRD §15.4). */
    val dedupeKey: String? = null,
)

/** Global toast queue shown by the app shell. */
@Singleton
class ToastManager @Inject constructor() {
    private val _toasts = MutableSharedFlow<Toast>(extraBufferCapacity = 16)
    val toasts: SharedFlow<Toast> = _toasts.asSharedFlow()

    fun show(toast: Toast) { _toasts.tryEmit(toast) }
    fun info(message: String) = show(Toast(message, ToastKind.INFO))
    fun success(message: String) = show(Toast(message, ToastKind.SUCCESS))
    fun error(message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) =
        show(Toast(message, ToastKind.ERROR, actionLabel, onAction, dedupeKey = message))
    fun error(error: AppError, onRetry: (() -> Unit)? = null) =
        error(error.message, if (onRetry != null && error.retryable) "Retry" else null, onRetry)
}

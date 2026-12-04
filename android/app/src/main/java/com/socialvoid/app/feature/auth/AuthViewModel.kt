package com.socialvoid.app.feature.auth

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthActionCodeException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.config.AppConfig
import com.socialvoid.app.core.datastore.AppPreferences
import com.socialvoid.app.core.network.RegisterRequest
import com.socialvoid.app.core.network.UpdateProfileRequest
import com.socialvoid.app.core.network.apiCall
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.ToastManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

data class AuthUiState(
    val busy: Boolean = false,
    val error: String? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
    val info: String? = null,
    val resendCooldown: Int = 0,
    val usernameStatus: UsernameStatus = UsernameStatus.Idle,
    val resetDone: Boolean = false,
)

sealed interface UsernameStatus {
    data object Idle : UsernameStatus
    data object Checking : UsernameStatus
    data object Available : UsernameStatus
    data class Unavailable(val reason: String) : UsernameStatus
}

object AuthValidation {
    private val emailRegex = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]{2,}$")
    private val usernameRegex = Regex("^[a-z0-9_.]{3,30}$")
    fun email(value: String): String? = if (emailRegex.matches(value.trim())) null else "Enter a valid email address."
    fun password(value: String): String? = when {
        value.length < 8 -> "Use at least 8 characters."
        value.none { it.isDigit() } || value.none { it.isLetter() } -> "Use letters and at least one number."
        else -> null
    }
    fun username(value: String): String? = when {
        value.length < 3 -> "At least 3 characters."
        value.length > 30 -> "At most 30 characters."
        !usernameRegex.matches(value) -> "Use lowercase letters, numbers, dots and underscores."
        value.startsWith(".") || value.endsWith(".") || value.contains("..") -> "Dots can't be at the start, end or repeated."
        else -> null
    }
    fun normalizeUsername(value: String) = value.trim().removePrefix("@").lowercase()
}

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val sessions: SessionManager,
    private val prefs: AppPreferences,
    private val toasts: ToastManager,
) : ViewModel() {
    private val _state = MutableStateFlow(AuthUiState())
    val state: StateFlow<AuthUiState> = _state.asStateFlow()
    private var usernameJob: Job? = null

    fun clearMessages() = _state.update { it.copy(error = null, info = null, fieldErrors = emptyMap()) }

    private fun run(block: suspend () -> Unit) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, fieldErrors = emptyMap(), info = null) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(error = describe(e)) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun signInWithEmail(email: String, password: String) {
        val errors = buildMap {
            AuthValidation.email(email)?.let { put("email", it) }
            if (password.isEmpty()) put("password", "Enter your password.")
        }
        if (errors.isNotEmpty()) { _state.update { it.copy(fieldErrors = errors) }; return }
        run {
            val key = sessions.newAccountKey()
            sessions.firebaseAuth(key).signInWithEmailAndPassword(email.trim(), password).await()
            sessions.onFirebaseSignedIn(key)
        }
    }

    fun register(email: String, password: String, confirm: String, username: String) {
        val normalized = AuthValidation.normalizeUsername(username)
        val errors = buildMap {
            AuthValidation.email(email)?.let { put("email", it) }
            AuthValidation.password(password)?.let { put("password", it) }
            if (confirm != password) put("confirm", "Passwords don't match.")
            AuthValidation.username(normalized)?.let { put("username", it) }
        }
        if (errors.isNotEmpty()) { _state.update { it.copy(fieldErrors = errors) }; return }
        run {
            val key = sessions.newAccountKey()
            val auth = sessions.firebaseAuth(key)
            val result = auth.createUserWithEmailAndPassword(email.trim(), password).await()
            prefs.setPendingUsername(normalized)
            result.user?.sendEmailVerification()?.await()
            sessions.onFirebaseSignedIn(key)
        }
    }

    fun signInWithGoogle(activity: Activity) {
        if (!AppConfig.isGoogleSignInConfigured) {
            _state.update { it.copy(error = "Google sign-in isn't configured for this build.") }
            return
        }
        run {
            val option = GetGoogleIdOption.Builder()
                .setServerClientId(AppConfig.googleWebClientId)
                .setFilterByAuthorizedAccounts(false)
                .setAutoSelectEnabled(false)
                .build()
            val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
            val credential = try {
                CredentialManager.create(activity).getCredential(activity, request).credential
            } catch (e: GetCredentialCancellationException) {
                return@run
            } catch (e: NoCredentialException) {
                throw AppError.of(ErrorCode.AUTH_PROVIDER_ERROR, "No Google account is available on this device.")
            }
            if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                throw AppError.of(ErrorCode.AUTH_PROVIDER_ERROR)
            }
            val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
            val key = sessions.newAccountKey()
            try {
                sessions.firebaseAuth(key).signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
            } catch (e: Throwable) {
                sessions.abandonPendingQuietly(key)
                throw e
            }
            sessions.onFirebaseSignedIn(key)
        }
    }

    fun signInWithGitHub(activity: Activity) = run {
        val key = sessions.newAccountKey()
        val auth = sessions.firebaseAuth(key)
        val provider = OAuthProvider.newBuilder("github.com").setScopes(listOf("user:email")).build()
        try {
            auth.startActivityForSignInWithProvider(activity, provider).await()
        } catch (e: Throwable) {
            sessions.abandonPendingQuietly(key)
            if (e is FirebaseAuthException && e.errorCode == "ERROR_WEB_CONTEXT_CANCELED") return@run
            throw e
        }
        sessions.onFirebaseSignedIn(key)
    }

    fun sendPasswordReset(email: String) {
        AuthValidation.email(email)?.let { msg -> _state.update { it.copy(fieldErrors = mapOf("email" to msg)) }; return }
        run {
            sessions.firebaseAuth(sessions.newAccountKey()).sendPasswordResetEmail(email.trim()).await()
            _state.update { it.copy(info = "If an account exists for ${email.trim()}, a reset link is on its way. Check your inbox and spam folder.") }
        }
    }

    // ---------------------------------------------------------------- verification

    fun resendVerification(key: String) = run {
        val user = sessions.firebaseAuth(key).currentUser ?: throw AppError.of(ErrorCode.AUTH_REQUIRED)
        user.sendEmailVerification().await()
        _state.update { it.copy(info = "A new verification link was sent to ${user.email}.") }
        startCooldown()
    }

    private fun startCooldown() {
        viewModelScope.launch {
            for (s in 60 downTo 0) {
                _state.update { it.copy(resendCooldown = s) }
                delay(1000)
            }
        }
    }

    fun checkVerified(key: String, silent: Boolean = false) {
        viewModelScope.launch {
            try {
                val user = sessions.firebaseAuth(key).currentUser ?: return@launch
                user.reload().await()
                if (user.isEmailVerified) {
                    user.getIdToken(true).await() // refresh the email_verified claim
                    sessions.activate(key)
                } else if (!silent) {
                    _state.update { it.copy(info = "Your email isn't verified yet. Open the link we sent you, then try again.") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!silent) _state.update { it.copy(error = describe(e)) }
            }
        }
    }

    fun useDifferentEmail(key: String) {
        viewModelScope.launch {
            try { sessions.firebaseAuth(key).currentUser?.delete()?.await() } catch (_: Throwable) {}
            sessions.abandonPending(key)
        }
    }

    // ---------------------------------------------------------------- profile setup

    fun onUsernameChanged(key: String, raw: String) {
        usernameJob?.cancel()
        val username = AuthValidation.normalizeUsername(raw)
        val local = AuthValidation.username(username)
        if (local != null) { _state.update { it.copy(usernameStatus = UsernameStatus.Unavailable(local)) }; return }
        _state.update { it.copy(usernameStatus = UsernameStatus.Checking) }
        usernameJob = viewModelScope.launch {
            delay(400) // debounce
            try {
                val res = apiCall { sessions.api(key).checkUsername(username) }
                _state.update { it.copy(usernameStatus = if (res.available) UsernameStatus.Available else UsernameStatus.Unavailable(res.reason ?: "Not available")) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                _state.update { it.copy(usernameStatus = UsernameStatus.Idle) }
            }
        }
    }

    fun completeProfile(key: String, username: String, displayName: String, bio: String) {
        val normalized = AuthValidation.normalizeUsername(username)
        val errors = buildMap {
            AuthValidation.username(normalized)?.let { put("username", it) }
            if (displayName.isBlank()) put("display_name", "Enter your name.")
            if (displayName.length > 50) put("display_name", "At most 50 characters.")
            if (bio.length > 300) put("bio", "At most 300 characters.")
        }
        if (errors.isNotEmpty()) { _state.update { it.copy(fieldErrors = errors) }; return }
        run {
            val api = sessions.api(key)
            try {
                apiCall { api.register(RegisterRequest(normalized, displayName.trim())) }
            } catch (e: AppError) {
                val fields = e.fieldErrors()
                if (fields.isNotEmpty() || e.code == ErrorCode.USERNAME_TAKEN) {
                    _state.update { it.copy(fieldErrors = fields.ifEmpty { mapOf("username" to e.message) }) }
                    return@run
                }
                throw e
            }
            if (bio.isNotBlank()) {
                try { apiCall { api.updateProfile(UpdateProfileRequest(bio = bio.trim())) } } catch (_: Throwable) {}
            }
            sessions.activate(key)
            toasts.success("Welcome to Social Void!")
        }
    }

    fun cancelPending(key: String) { viewModelScope.launch { sessions.abandonPending(key) } }

    // ---------------------------------------------------------------- email action links

    fun applyEmailAction(mode: String, code: String, newPassword: String? = null) = run {
        val auth = sessions.firebaseAuth(sessions.newAccountKey())
        when (mode) {
            "verifyEmail" -> {
                auth.applyActionCode(code).await()
                _state.update { it.copy(info = "Your email is verified. Return to the verification screen or sign in.", resetDone = true) }
            }
            "resetPassword" -> {
                val pw = newPassword ?: ""
                AuthValidation.password(pw)?.let { msg -> _state.update { it.copy(fieldErrors = mapOf("password" to msg)) }; return@run }
                auth.confirmPasswordReset(code, pw).await()
                _state.update { it.copy(info = "Your password was changed. You can sign in now.", resetDone = true) }
            }
        }
    }

    /** Maps Firebase and API failures to clear, user-facing messages (PRD §17). */
    private fun describe(e: Throwable): String = when (e) {
        is FirebaseAuthWeakPasswordException -> "Choose a stronger password (at least 8 characters with a number)."
        is FirebaseAuthInvalidCredentialsException ->
            if (e.errorCode == "ERROR_INVALID_EMAIL") "That email address isn't valid." else "Incorrect email or password."
        is FirebaseAuthInvalidUserException -> when (e.errorCode) {
            "ERROR_USER_DISABLED" -> "This account has been disabled."
            else -> "No account found with these details."
        }
        is FirebaseAuthUserCollisionException -> when (e.errorCode) {
            "ERROR_EMAIL_ALREADY_IN_USE" -> "An account already uses this email. Sign in instead."
            "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL" ->
                "An account with this email already exists. Sign in with your original method, then link this provider in Settings › Account."
            else -> "This sign-in method is already linked to another account."
        }
        is FirebaseAuthActionCodeException -> "This link has expired or was already used. Request a new one."
        is FirebaseTooManyRequestsException -> "Too many attempts. Please wait a few minutes and try again."
        is FirebaseNetworkException -> "You're offline. Check your connection and try again."
        is FirebaseAuthException -> "Sign-in failed (${e.errorCode.lowercase().removePrefix("error_").replace('_', ' ')})."
        else -> e.toAppError().message
    }
}

/** Abandons a half-finished sign-in attempt without changing the visible state. */
suspend fun SessionManager.abandonPendingQuietly(key: String) {
    try { firebaseAuth(key).signOut() } catch (_: Throwable) {}
}

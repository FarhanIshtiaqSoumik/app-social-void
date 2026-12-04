package com.socialvoid.app.feature.auth

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.datastore.SavedAccount
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors

private enum class AuthPage { WELCOME, SIGN_IN, REGISTER, FORGOT }

@Composable
private fun AuthScaffold(title: String?, onBack: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.offset(x = (-12).dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            } else Spacer(Modifier.height(48.dp))
            if (title != null) {
                Text(title, style = MaterialTheme.typography.headlineLarge)
                Spacer(Modifier.height(24.dp))
            }
            content()
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun Messages(error: String?, info: String?) {
    if (error != null) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(12.dp)).background(SvColors.Red.copy(alpha = 0.1f)).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.ErrorOutline, null, tint = SvColors.Red, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(error, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (info != null) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(12.dp)).background(SvColors.Success.copy(alpha = 0.12f)).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.MarkEmailRead, null, tint = SvColors.Success, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(info, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: String, error: String?, ime: ImeAction, onDone: () -> Unit = {}) {
    var visible by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    SvTextField(
        value = value, onValueChange = onChange, label = label, error = error,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ime),
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }, onDone = { focus.clearFocus(); onDone() }),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (visible) "Hide password" else "Show password")
            }
        },
    )
}

/** Entry point for signed-out users (and for adding another account). */
@Composable
fun SignedOutFlow(
    savedAccounts: List<SavedAccount>,
    addingAccount: Boolean,
    onCancelAdd: () -> Unit,
    onRemoveSaved: (String) -> Unit,
    onOpenLegal: (String) -> Unit,
    vm: AuthViewModel = hiltViewModel(),
) {
    var page by rememberSaveable { mutableStateOf(AuthPage.WELCOME) }
    val state by vm.state.collectAsStateWithLifecycle()
    val back: () -> Unit = { vm.clearMessages(); page = AuthPage.WELCOME }
    androidx.activity.compose.BackHandler(enabled = page != AuthPage.WELCOME, onBack = back)
    when (page) {
        AuthPage.WELCOME -> WelcomeScreen(
            state, savedAccounts, addingAccount, onCancelAdd, onRemoveSaved,
            onEmail = { vm.clearMessages(); page = AuthPage.SIGN_IN },
            onRegister = { vm.clearMessages(); page = AuthPage.REGISTER },
            onOpenLegal = onOpenLegal,
            vm = vm,
        )
        AuthPage.SIGN_IN -> SignInScreen(state, vm, back, onForgot = { vm.clearMessages(); page = AuthPage.FORGOT }, onRegister = { vm.clearMessages(); page = AuthPage.REGISTER })
        AuthPage.REGISTER -> RegisterScreen(state, vm, back, onSignIn = { vm.clearMessages(); page = AuthPage.SIGN_IN })
        AuthPage.FORGOT -> ForgotPasswordScreen(state, vm) { vm.clearMessages(); page = AuthPage.SIGN_IN }
    }
}

@Composable
private fun WelcomeScreen(
    state: AuthUiState,
    saved: List<SavedAccount>,
    addingAccount: Boolean,
    onCancelAdd: () -> Unit,
    onRemoveSaved: (String) -> Unit,
    onEmail: () -> Unit,
    onRegister: () -> Unit,
    onOpenLegal: (String) -> Unit,
    vm: AuthViewModel,
) {
    val activity = LocalContext.current as Activity
    AuthScaffold(null, if (addingAccount) onCancelAdd else null) {
        Box(Modifier.size(72.dp).clip(RoundedCornerShape(20.dp)).background(SvColors.Red), contentAlignment = Alignment.Center) {
            Text("SV", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(24.dp))
        Text(if (addingAccount) "Add an account" else "Welcome to\nSocial Void", style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(10.dp))
        Text(
            "Share posts, follow people you care about and chat in real time.",
            style = MaterialTheme.typography.bodyLarge, color = Sv.colors.secondaryText,
        )
        Spacer(Modifier.height(32.dp))
        Messages(state.error, state.info)
        val reauth = saved.filter { it.needsReauth }
        if (reauth.isNotEmpty()) {
            Text("Sign in again to continue", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            reauth.forEach { acc ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(acc.avatarUrl, acc.displayName ?: acc.username ?: "?", 40.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(acc.displayName ?: acc.username ?: "Account", style = MaterialTheme.typography.bodyLarge)
                        Text(acc.email ?: "@${acc.username}", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                    }
                    TextButton(onClick = { onRemoveSaved(acc.key) }) { Text("Remove", color = SvColors.Red) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        PrimaryButton("Continue with email", onEmail, Modifier.fillMaxWidth(), icon = Icons.Outlined.Email, loading = false, enabled = !state.busy)
        Spacer(Modifier.height(12.dp))
        SecondaryButton("Continue with Google", { vm.signInWithGoogle(activity) }, Modifier.fillMaxWidth(), enabled = !state.busy, icon = Icons.Outlined.AccountCircle)
        Spacer(Modifier.height(12.dp))
        SecondaryButton("Continue with GitHub", { vm.signInWithGitHub(activity) }, Modifier.fillMaxWidth(), enabled = !state.busy, icon = Icons.Outlined.Code)
        if (state.busy) {
            Spacer(Modifier.height(16.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = SvColors.Red)
        }
        Spacer(Modifier.height(28.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Text("New here?", color = Sv.colors.secondaryText)
            TextButton(onClick = onRegister) { Text("Create an account", color = SvColors.Red, fontWeight = FontWeight.SemiBold) }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "By continuing you agree to the Terms of Service and acknowledge the Privacy Policy.",
            style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = { onOpenLegal("terms") }) { Text("Terms of Service", color = SvColors.Red, style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { onOpenLegal("privacy") }) { Text("Privacy Policy", color = SvColors.Red, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun SignInScreen(state: AuthUiState, vm: AuthViewModel, onBack: () -> Unit, onForgot: () -> Unit, onRegister: () -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    AuthScaffold("Sign in", onBack) {
        Messages(state.error, state.info)
        SvTextField(
            email, { email = it }, "Email", error = state.fieldErrors["email"],
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(12.dp))
        PasswordField(password, { password = it }, "Password", state.fieldErrors["password"], ImeAction.Done) { vm.signInWithEmail(email, password) }
        TextButton(onClick = onForgot, modifier = Modifier.align(Alignment.End)) { Text("Forgot password?", color = SvColors.Red) }
        Spacer(Modifier.height(12.dp))
        PrimaryButton("Sign in", { vm.signInWithEmail(email, password) }, Modifier.fillMaxWidth(), loading = state.busy)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Text("Don't have an account?", color = Sv.colors.secondaryText)
            TextButton(onClick = onRegister) { Text("Sign up", color = SvColors.Red) }
        }
    }
}

@Composable
private fun RegisterScreen(state: AuthUiState, vm: AuthViewModel, onBack: () -> Unit, onSignIn: () -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    AuthScaffold("Create account", onBack) {
        Messages(state.error, state.info)
        SvTextField(
            email, { email = it }, "Email", error = state.fieldErrors["email"],
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(12.dp))
        SvTextField(
            username, { username = AuthValidation.normalizeUsername(it).take(30) }, "Username", error = state.fieldErrors["username"],
            supporting = "Lowercase letters, numbers, dots and underscores",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false),
        )
        Spacer(Modifier.height(12.dp))
        PasswordField(password, { password = it }, "Password", state.fieldErrors["password"], ImeAction.Next)
        Spacer(Modifier.height(12.dp))
        PasswordField(confirm, { confirm = it }, "Confirm password", state.fieldErrors["confirm"], ImeAction.Done) { vm.register(email, password, confirm, username) }
        Spacer(Modifier.height(20.dp))
        PrimaryButton("Create account", { vm.register(email, password, confirm, username) }, Modifier.fillMaxWidth(), loading = state.busy)
        Spacer(Modifier.height(12.dp))
        Text(
            "We'll email you a link to verify your address before you can start.",
            style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText,
        )
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Text("Already have an account?", color = Sv.colors.secondaryText)
            TextButton(onClick = onSignIn) { Text("Sign in", color = SvColors.Red) }
        }
    }
}

@Composable
private fun ForgotPasswordScreen(state: AuthUiState, vm: AuthViewModel, onBack: () -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    AuthScaffold("Reset password", onBack) {
        Text("Enter your account email and we'll send you a link to choose a new password.", color = Sv.colors.secondaryText)
        Spacer(Modifier.height(20.dp))
        Messages(state.error, state.info)
        SvTextField(
            email, { email = it }, "Email", error = state.fieldErrors["email"],
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
        )
        Spacer(Modifier.height(20.dp))
        PrimaryButton("Send reset link", { vm.sendPasswordReset(email) }, Modifier.fillMaxWidth(), loading = state.busy)
    }
}

/** Shown after sign-up until the email link is opened (PRD §5.2). */
@Composable
fun VerifyEmailScreen(key: String, email: String, vm: AuthViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Re-check automatically whenever the user returns from their mail app.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.checkVerified(key, silent = true) }
    AuthScaffold(null, null) {
        Box(Modifier.size(80.dp).clip(CircleShape).background(SvColors.Red.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.MarkEmailUnread, null, tint = SvColors.Red, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text("Check your email", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(10.dp))
        Text(
            "We sent a verification link to $email. Open it on this phone, then come back — we'll continue automatically.",
            style = MaterialTheme.typography.bodyLarge, color = Sv.colors.secondaryText,
        )
        Spacer(Modifier.height(24.dp))
        Messages(state.error, state.info)
        PrimaryButton("I've verified my email", { vm.checkVerified(key) }, Modifier.fillMaxWidth(), loading = state.busy)
        Spacer(Modifier.height(12.dp))
        SecondaryButton(
            if (state.resendCooldown > 0) "Resend link (${state.resendCooldown}s)" else "Resend link",
            { vm.resendVerification(key) }, Modifier.fillMaxWidth(), enabled = state.resendCooldown == 0 && !state.busy,
        )
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { vm.useDifferentEmail(key) }, modifier = Modifier.fillMaxWidth()) {
            Text("Use a different email", color = SvColors.Red)
        }
        Spacer(Modifier.height(8.dp))
        Text("Can't find it? Check your spam or promotions folder.", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
    }
}

/** First-time profile setup: creates the backend account with a unique username. */
@Composable
fun ProfileSetupScreen(key: String, suggestedUsername: String?, suggestedName: String?, vm: AuthViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var username by rememberSaveable { mutableStateOf(suggestedUsername.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(suggestedName.orEmpty()) }
    var bio by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { if (username.isNotBlank()) vm.onUsernameChanged(key, username) }
    AuthScaffold("Set up your profile", { vm.cancelPending(key) }) {
        Text("Choose how people will find and recognise you.", color = Sv.colors.secondaryText)
        Spacer(Modifier.height(20.dp))
        Messages(state.error, null)
        val status = state.usernameStatus
        SvTextField(
            username, { username = AuthValidation.normalizeUsername(it).take(30); vm.onUsernameChanged(key, username) }, "Username",
            error = state.fieldErrors["username"] ?: (status as? UsernameStatus.Unavailable)?.reason,
            supporting = when (status) {
                UsernameStatus.Checking -> "Checking availability…"
                UsernameStatus.Available -> "@$username is available"
                else -> "Lowercase letters, numbers, dots and underscores"
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false),
            trailingIcon = {
                when (status) {
                    UsernameStatus.Checking -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    UsernameStatus.Available -> Icon(Icons.Outlined.CheckCircle, "Available", tint = SvColors.Success)
                    else -> {}
                }
            },
        )
        Spacer(Modifier.height(12.dp))
        SvTextField(name, { if (it.length <= 50) name = it }, "Display name", error = state.fieldErrors["display_name"],
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
        Spacer(Modifier.height(12.dp))
        SvTextField(bio, { if (it.length <= 300) bio = it }, "Bio (optional)", singleLine = false, minLines = 3,
            error = state.fieldErrors["bio"], supporting = "${bio.length}/300")
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            "Continue", { vm.completeProfile(key, username, name, bio) }, Modifier.fillMaxWidth(),
            loading = state.busy, enabled = status !is UsernameStatus.Unavailable,
        )
    }
}

@Composable
fun SessionFailedScreen(error: AppError, onRetry: () -> Unit, onSignOut: () -> Unit) {
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.Center) {
            ErrorState(error, onRetry)
            TextButton(onClick = onSignOut, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Sign out", color = SvColors.Red) }
        }
    }
}

@Composable
fun NotConfiguredScreen() {
    Scaffold { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            EmptyState(
                Icons.Outlined.SettingsSuggest, "This build isn't configured",
                "The app was built without its Firebase or server settings. Follow documentation/DEPLOYMENT_GUIDE.md to add the SV_* GitHub variables, then build a new APK.",
            )
        }
    }
}

/** Handles verify-email and reset-password links opened in the app. */
@Composable
fun EmailActionScreen(mode: String, code: String, onDone: () -> Unit, vm: AuthViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var password by remember { mutableStateOf("") }
    LaunchedEffect(mode, code) { if (mode == "verifyEmail") vm.applyEmailAction(mode, code) }
    AuthScaffold(if (mode == "verifyEmail") "Verify email" else "Choose a new password", onDone) {
        Messages(state.error, state.info)
        if (mode == "resetPassword" && !state.resetDone) {
            PasswordField(password, { password = it }, "New password", state.fieldErrors["password"], ImeAction.Done) { vm.applyEmailAction(mode, code, password) }
            Spacer(Modifier.height(20.dp))
            PrimaryButton("Save password", { vm.applyEmailAction(mode, code, password) }, Modifier.fillMaxWidth(), loading = state.busy)
        } else if (state.busy) {
            CircularProgressIndicator(color = SvColors.Red)
        } else {
            PrimaryButton("Continue", onDone, Modifier.fillMaxWidth())
        }
    }
}

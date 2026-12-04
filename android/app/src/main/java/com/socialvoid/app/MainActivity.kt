package com.socialvoid.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.socialvoid.app.core.datastore.AppPreferences
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.session.SessionState
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.core.ui.components.ToastHost
import com.socialvoid.app.core.ui.theme.SocialVoidTheme
import com.socialvoid.app.feature.auth.EmailActionScreen
import com.socialvoid.app.feature.auth.NotConfiguredScreen
import com.socialvoid.app.feature.auth.ProfileSetupScreen
import com.socialvoid.app.feature.auth.SessionFailedScreen
import com.socialvoid.app.feature.auth.SignedOutFlow
import com.socialvoid.app.feature.auth.VerifyEmailScreen
import com.socialvoid.app.feature.legal.LegalScreen
import com.socialvoid.app.feature.shell.AppShell
import com.socialvoid.app.feature.shell.SessionScope
import com.socialvoid.app.navigation.DeepLink
import com.socialvoid.app.navigation.DeepLinkParser
import com.socialvoid.app.navigation.DeepLinkRouter
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var sessions: SessionManager
    @Inject lateinit var prefs: AppPreferences
    @Inject lateinit var toasts: ToastManager
    @Inject lateinit var deepLinks: DeepLinkRouter

    /** Verify-email / reset-password links are handled outside the signed-in navigation graph. */
    private val emailAction = MutableStateFlow<DeepLink.AuthAction?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setKeepOnScreenCondition { sessions.state.value is SessionState.Loading }
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)

        // Theme of the last active account, so the sign-in screen matches before a session is ready.
        val savedTheme = MutableStateFlow("system")
        lifecycleScope.launch {
            prefs.accounts.map { list -> list.firstOrNull { it.key == prefs.activeKeyNow() }?.theme ?: "system" }.collect { savedTheme.value = it }
        }

        setContent {
            val state by sessions.state.collectAsStateWithLifecycle()
            val fallbackTheme by savedTheme.collectAsStateWithLifecycle()
            val action by emailAction.collectAsStateWithLifecycle()
            val ready = state as? SessionState.Ready
            val accountTheme = ready?.session?.account?.collectAsStateWithLifecycle()?.value?.settings?.theme
            val scope = rememberCoroutineScope()
            var legalDoc by rememberSaveable { mutableStateOf<String?>(null) }

            SocialVoidTheme(themePreference = accountTheme ?: fallbackTheme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize()) {
                        val a = action
                        when {
                            a != null -> EmailActionScreen(a.mode, a.oobCode, onDone = { emailAction.value = null })
                            else -> when (val s = state) {
                                SessionState.Loading -> Box(Modifier.fillMaxSize())
                                SessionState.NotConfigured -> NotConfiguredScreen()
                                is SessionState.SignedOut -> {
                                    val doc = legalDoc
                                    if (doc != null) {
                                        BackHandler { legalDoc = null }
                                        LegalScreen(doc) { legalDoc = null }
                                    } else {
                                        SignedOutFlow(
                                            s.accounts, s.addingAccount,
                                            onCancelAdd = { scope.launch { sessions.cancelAddAccount() } },
                                            onRemoveSaved = { key -> scope.launch { sessions.removeSaved(key) } },
                                            onOpenLegal = { legalDoc = it },
                                        )
                                    }
                                }
                                is SessionState.NeedsVerification -> VerifyEmailScreen(s.key, s.email)
                                is SessionState.NeedsProfile -> ProfileSetupScreen(s.key, s.suggestedUsername, s.suggestedName)
                                is SessionState.Failed -> SessionFailedScreen(
                                    s.error, onRetry = { sessions.retry(s.key) },
                                    onSignOut = { scope.launch { sessions.signOut(s.key) } },
                                )
                                is SessionState.Ready -> SessionScope(s.session.key, this@MainActivity) { AppShell() }
                            }
                        }
                        ToastHost(toasts, Modifier.align(Alignment.TopCenter).statusBarsPadding())
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        when (val link = DeepLinkParser.parse(intent.data)) {
            is DeepLink.AuthAction -> emailAction.value = link
            null -> {}
            else -> deepLinks.submit(link)
        }
    }
}

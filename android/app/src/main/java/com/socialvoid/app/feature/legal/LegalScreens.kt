package com.socialvoid.app.feature.legal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.socialvoid.app.R
import com.socialvoid.app.core.config.AppConfig
import com.socialvoid.app.core.ui.components.SectionHeader
import com.socialvoid.app.core.ui.components.SvCard
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.navigation.AppNavigator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DocScaffold(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        topBar = { TopAppBar(title = { Text(title) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp).navigationBarsPadding(), content = content)
    }
}

/** Legal documents. Works signed in or out (reachable from the sign-in screen), hence the plain onBack. */
@Composable
fun LegalScreen(document: String, onBack: () -> Unit) {
    val doc = if (document == "terms") LegalContent.terms else LegalContent.privacy
    DocScaffold(doc.title, onBack) {
        Text("Effective ${doc.effective}", style = MaterialTheme.typography.labelMedium, color = Sv.colors.secondaryText)
        Spacer(Modifier.height(12.dp))
        Text(doc.intro, style = MaterialTheme.typography.bodyLarge)
        doc.sections.forEach { s ->
            Spacer(Modifier.height(22.dp))
            Text(s.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            s.paragraphs.forEach { p ->
                Spacer(Modifier.height(8.dp))
                Text(p, style = MaterialTheme.typography.bodyMedium)
            }
            s.bullets.forEach { b ->
                Spacer(Modifier.height(6.dp))
                Row {
                    Text("•", color = SvColors.Red, modifier = Modifier.width(18.dp), style = MaterialTheme.typography.bodyMedium)
                    Text(b, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
fun LegalRoute(document: String, nav: AppNavigator) = LegalScreen(document, nav::back)

private val TECHNOLOGIES = listOf(
    "Android app" to "Kotlin, Jetpack Compose, Material 3, Navigation Compose, Hilt, Room, DataStore, WorkManager, Retrofit, OkHttp, Kotlin Serialization, Coroutines & Flow, Coil, Media3",
    "Sign-in & push" to "Firebase Authentication (email, Google via Credential Manager, GitHub) and Firebase Cloud Messaging",
    "Backend" to "Cloudflare Workers (TypeScript, Hono), Durable Objects with WebSockets for real-time chat, Cloudflare R2 for media",
    "Database" to "PostgreSQL hosted on Layerbase",
    "Delivery" to "GitHub Actions for continuous integration, APK builds and deployments",
)

@Composable
fun CreditsScreen(onBack: () -> Unit) {
    DocScaffold("Credits", onBack) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(12.dp))
            Icon(painterResource(R.drawable.ic_notification), null, tint = SvColors.Red, modifier = Modifier.size(72.dp))
            Spacer(Modifier.height(12.dp))
            Text("Social Void", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Version ${AppConfig.versionName}", style = MaterialTheme.typography.labelMedium, color = Sv.colors.secondaryText)
        }
        SectionHeader("Creator", Modifier.padding(start = 0.dp))
        SvCard {
            Column(Modifier.padding(16.dp)) {
                Text("Farhan Ishtiaq Soumik", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Created and maintains Social Void, a social app for sharing posts, following people and chatting privately in real time.",
                    style = MaterialTheme.typography.bodyMedium, color = Sv.colors.secondaryText,
                )
            }
        }
        SectionHeader("Built with")
        SvCard {
            Column(Modifier.padding(16.dp)) {
                TECHNOLOGIES.forEachIndexed { i, (k, v) ->
                    if (i > 0) Spacer(Modifier.height(12.dp))
                    Text(k, style = MaterialTheme.typography.titleSmall)
                    Text(v, style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                }
            }
        }
        Text(
            "Social Void uses open-source software. Each library remains the property of its authors and is used under its own licence (mostly Apache 2.0 and MIT).",
            style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        )
    }
}

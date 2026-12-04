package com.socialvoid.app.feature.settings

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.auth.ProviderAuth
import com.socialvoid.app.core.common.TimeFormat
import com.socialvoid.app.core.config.AppConfig
import androidx.core.app.NotificationManagerCompat
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.feature.profile.UserRow
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScaffold(title: String, nav: AppNavigator, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = actions,
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp), content = content)
    }
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) = SvCard(Modifier.padding(horizontal = 16.dp), content = content)

@Composable
private fun ToggleRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    SettingsRow(title, subtitle, onClick = if (enabled) ({ onChange(!checked) }) else null, trailing = { SvSwitch(checked, onChange, enabled) })

@Composable
private fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(value == selected) { onSelect(value); onDismiss() }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(value == selected, null, colors = RadioButtonDefaults.colors(selectedColor = SvColors.Red))
                        Spacer(Modifier.width(12.dp))
                        Text(label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

private val THEMES = listOf("system" to "System default", "light" to "Light", "dark" to "Dark")
private val AUDIENCE = listOf("everyone" to "Everyone", "followers" to "People I follow", "nobody" to "Nobody")
private val AUTO_DOWNLOAD = listOf("always" to "Always", "wifi" to "On Wi-Fi only", "never" to "Never")
private fun label(list: List<Pair<String, String>>, v: String) = list.firstOrNull { it.first == v }?.second ?: v

// ------------------------------------------------------------------------------------------------ hub

@Composable
fun SettingsScreen(nav: AppNavigator, vm: SettingsViewModel = hiltViewModel()) {
    val account by vm.account.collectAsStateWithLifecycle()
    val saved by vm.savedAccounts.collectAsStateWithLifecycle()
    var themeDialog by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    SettingsScaffold("Settings", nav) {
        Spacer(Modifier.height(8.dp))
        Group {
            UserRow(account.summary, subtitle = account.email ?: "@${account.username}", onClick = { nav.go(Route.MyProfile) })
        }
        SectionHeader("Account")
        Group {
            SettingsRow("Account", "Username, sign-in methods, data, deletion", Icons.Outlined.ManageAccounts, { nav.go(Route.AccountSettings) })
            SettingsRow("Privacy & safety", "Private account, messages, mentions, online status", Icons.Outlined.Lock, { nav.go(Route.PrivacySettings) })
            SettingsRow("Notifications", "Push, quiet hours, what you're notified about", Icons.Outlined.Notifications, { nav.go(Route.NotificationSettings) })
            SettingsRow("Devices", "Where you're signed in", Icons.Outlined.Devices, { nav.go(Route.Sessions) })
            SettingsRow("Blocked accounts", null, Icons.Outlined.Block, { nav.go(Route.BlockedUsers) })
        }
        SectionHeader("Display")
        Group {
            SettingsRow("Theme", label(THEMES, account.settings.theme), Icons.Outlined.DarkMode, { themeDialog = true })
        }
        SectionHeader("Switch account")
        Group {
            saved.filter { it.key != vm.currentKey }.forEach { a ->
                SettingsRow(
                    a.displayName?.takeIf { it.isNotBlank() } ?: a.username?.let { "@$it" } ?: a.email ?: "Account",
                    if (a.needsReauth) "Signed out — sign in again" else a.username?.let { "@$it" },
                    Icons.Outlined.AccountCircle,
                    { if (a.needsReauth) vm.removeSaved(a.key) else vm.switchTo(a.key) },
                )
            }
            SettingsRow("Add account", "Sign in to another account on this device", Icons.Outlined.PersonAdd, vm::addAccount)
        }
        SectionHeader("About")
        Group {
            SettingsRow("Privacy Policy", null, Icons.Outlined.PrivacyTip, { nav.go(Route.Legal("privacy")) })
            SettingsRow("Terms of Service", null, Icons.Outlined.Gavel, { nav.go(Route.Legal("terms")) })
            SettingsRow("Credits", null, Icons.Outlined.Info, { nav.go(Route.Credits) })
        }
        Spacer(Modifier.height(20.dp))
        Group {
            SettingsRow("Sign out", "@${account.username}", Icons.AutoMirrored.Outlined.Logout, { confirmSignOut = true }, titleColor = SvColors.Red)
        }
        Text(
            "Social Void ${AppConfig.versionName} (${AppConfig.versionCode})",
            style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText,
            modifier = Modifier.fillMaxWidth().padding(20.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
    if (themeDialog) ChoiceDialog("Theme", THEMES, account.settings.theme, vm::setTheme) { themeDialog = false }
    if (confirmSignOut) ConfirmDialog(
        "Sign out of @${account.username}?", "Messages and data saved on this device for this account will be removed. Your account stays on Social Void.",
        "Sign out", vm::signOut, { confirmSignOut = false },
    )
}

// ------------------------------------------------------------------------------------------------ privacy

@Composable
fun PrivacySettingsScreen(nav: AppNavigator, vm: SettingsViewModel = hiltViewModel()) {
    val account by vm.account.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val s = account.settings
    var dialog by remember { mutableStateOf<String?>(null) }
    SettingsScaffold("Privacy & safety", nav) {
        SectionHeader("Profile")
        Group {
            ToggleRow(
                "Private account", "Only approved followers can see your posts, followers and following.",
                account.profile.isPrivate, enabled = !saving, onChange = vm::setPrivate,
            )
        }
        SectionHeader("Interactions")
        Group {
            SettingsRow("Who can message you", label(AUDIENCE, s.messagePermission), Icons.Outlined.Mail, { dialog = "message" })
            SettingsRow("Who can mention you", label(AUDIENCE, s.mentionPermission), Icons.Outlined.AlternateEmail, { dialog = "mention" })
        }
        SectionHeader("Activity")
        Group {
            ToggleRow("Show online status", "When off, people won't see when you're online or last seen — and you won't see theirs.", s.showOnline, onChange = vm::setShowOnline)
            ToggleRow("Read receipts", "When off, people won't know when you've read their messages, and you won't see theirs.", s.readReceipts, onChange = vm::setReadReceipts)
        }
        SectionHeader("Data usage")
        Group {
            SettingsRow("Auto-download media in chats", label(AUTO_DOWNLOAD, s.mediaAutoDownload), Icons.Outlined.Download, { dialog = "download" })
        }
        Group2Spacer()
        Group {
            SettingsRow("Blocked accounts", null, Icons.Outlined.Block, { nav.go(Route.BlockedUsers) })
        }
    }
    when (dialog) {
        "message" -> ChoiceDialog("Who can message you", AUDIENCE, s.messagePermission, vm::setMessagePermission) { dialog = null }
        "mention" -> ChoiceDialog("Who can mention you", AUDIENCE, s.mentionPermission, vm::setMentionPermission) { dialog = null }
        "download" -> ChoiceDialog("Auto-download media", AUTO_DOWNLOAD, s.mediaAutoDownload, vm::setMediaAutoDownload) { dialog = null }
    }
}

@Composable private fun Group2Spacer() = Spacer(Modifier.height(20.dp))

// ------------------------------------------------------------------------------------------------ notifications

private val EVENT_LABELS = listOf(
    "new_message" to "Messages",
    "new_follower" to "New followers",
    "follow_request" to "Follow requests",
    "follow_accepted" to "Accepted follow requests",
    "post_reaction" to "Reactions to your posts",
    "comment" to "Comments on your posts",
    "reply" to "Replies to your comments",
    "mention" to "Mentions",
    "security" to "Security alerts",
)

private fun minuteLabel(m: Int) = "%02d:%02d".format(m / 60, m % 60)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationSettingsScreen(nav: AppNavigator, vm: SettingsViewModel = hiltViewModel()) {
    val account by vm.account.collectAsStateWithLifecycle()
    val s = account.settings
    val context = LocalContext.current
    var systemAllowed by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { systemAllowed = it || NotificationManagerCompat.from(context).areNotificationsEnabled() }
    var picking by remember { mutableStateOf<String?>(null) }

    SettingsScaffold("Notifications", nav) {
        if (!systemAllowed) {
            Spacer(Modifier.height(8.dp))
            SvCard(Modifier.padding(horizontal = 16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Notifications are off for this device", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Text("Allow notifications to hear about new messages and activity even when the app is closed.", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton("Allow notifications", {
                        if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else context.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    })
                }
            }
        }
        SectionHeader("General")
        Group {
            ToggleRow("Push notifications", "Alerts on this phone when the app is closed", s.pushEnabled, onChange = vm::setPushEnabled)
            ToggleRow("In-app notifications", "Show activity in the Notifications list", s.inAppEnabled, onChange = vm::setInAppEnabled)
            ToggleRow("Show previews", "Include message and comment text in push notifications", s.notificationPreviews, onChange = vm::setPreviews)
        }
        SectionHeader("Quiet hours")
        Group {
            ToggleRow("Quiet hours", "No push alerts during these hours. Activity still appears in the app.", s.quietHoursEnabled) {
                vm.setQuietHours(it, s.quietStartMinute, s.quietEndMinute)
            }
            if (s.quietHoursEnabled) {
                SettingsRow("From", minuteLabel(s.quietStartMinute), Icons.Outlined.Bedtime, { picking = "start" })
                SettingsRow("To", minuteLabel(s.quietEndMinute), Icons.Outlined.WbSunny, { picking = "end" })
            }
        }
        SectionHeader("Notify me about")
        Group {
            EVENT_LABELS.forEach { (type, label) ->
                val pref = vm.eventPref(s, type)
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(label, style = MaterialTheme.typography.bodyLarge)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(pref.pushEnabled, { vm.setEvent(type, !pref.pushEnabled, pref.inAppEnabled) }, label = { Text("Push") },
                            leadingIcon = { if (pref.pushEnabled) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp)) })
                        Spacer(Modifier.width(8.dp))
                        FilterChip(pref.inAppEnabled, { if (type != "security") vm.setEvent(type, pref.pushEnabled, !pref.inAppEnabled) }, label = { Text("In app") },
                            enabled = type != "security", leadingIcon = { if (pref.inAppEnabled) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp)) })
                    }
                }
            }
        }
        Text(
            "Security alerts always appear in the app so you know about changes to your account.",
            style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText, modifier = Modifier.padding(20.dp),
        )
    }

    picking?.let { which ->
        val initial = if (which == "start") s.quietStartMinute else s.quietEndMinute
        val tp = rememberTimePickerState(initial / 60, initial % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text(if (which == "start") "Quiet hours start" else "Quiet hours end") },
            text = { TimePicker(tp) },
            confirmButton = {
                TextButton(onClick = {
                    val m = tp.hour * 60 + tp.minute
                    if (which == "start") vm.setQuietHours(true, m, s.quietEndMinute) else vm.setQuietHours(true, s.quietStartMinute, m)
                    picking = null
                }) { Text("Save", color = SvColors.Red) }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } },
        )
    }
}

// ------------------------------------------------------------------------------------------------ account

private fun providerName(p: String) = when (p) {
    ProviderAuth.GOOGLE -> "Google"
    ProviderAuth.GITHUB -> "GitHub"
    ProviderAuth.PASSWORD -> "Email & password"
    else -> p
}

@Composable
fun AccountSettingsScreen(nav: AppNavigator, vm: AccountSettingsViewModel = hiltViewModel()) {
    val account by vm.account.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? Activity
    var confirmDelete by remember { mutableStateOf(false) }
    var deleteText by remember { mutableStateOf("") }
    var unlinkTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    SettingsScaffold("Account", nav) {
        SectionHeader("Email")
        Group {
            SettingsRow(account.email ?: "No email", if (account.emailVerified) "Verified" else "Not verified", Icons.Outlined.Email,
                trailing = { if (account.emailVerified) Icon(Icons.Outlined.Verified, "Verified", tint = SvColors.Success) })
        }
        SectionHeader("Username")
        Group {
            Column(Modifier.padding(16.dp)) {
                SvTextField(
                    state.username, vm::setUsername, "Username", error = state.usernameError,
                    supporting = "3–30 characters: letters, numbers, underscores and dots. Your profile link changes too.",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                )
                Spacer(Modifier.height(12.dp))
                PrimaryButton("Change username", vm::saveUsername, Modifier.fillMaxWidth(), enabled = state.username != account.username, loading = state.savingUsername)
            }
        }
        SectionHeader("Sign-in methods")
        Group {
            account.linkedProviders.forEach { p ->
                SettingsRow(
                    providerName(p.provider), p.createdAt?.let { "Added ${TimeFormat.relative(it)}" },
                    when (p.provider) { ProviderAuth.PASSWORD -> Icons.Outlined.Password; else -> Icons.Outlined.Link },
                    trailing = {
                        if (account.linkedProviders.size > 1) TextButton(onClick = { unlinkTarget = p.id to p.provider }, enabled = state.busy == null) { Text("Remove", color = SvColors.Red) }
                    },
                )
            }
            val linked = account.linkedProviders.map { it.provider }.toSet()
            listOf(ProviderAuth.GOOGLE, ProviderAuth.GITHUB).filter { it !in linked }.forEach { p ->
                if (p == ProviderAuth.GOOGLE && !AppConfig.isGoogleSignInConfigured) return@forEach
                SettingsRow("Link ${providerName(p)}", "Use ${providerName(p)} to sign in to this account", Icons.Outlined.AddLink,
                    onClick = { activity?.let { vm.link(it, p) } },
                    trailing = { if (state.busy == "link:$p") CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = SvColors.Red) })
            }
        }
        SectionHeader("Your data")
        Group {
            SettingsRow("Download your data", "Profile, posts, comments and settings as a JSON file", Icons.Outlined.FileDownload,
                onClick = {
                    vm.export { file ->
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(send, "Save your data").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                trailing = { if (state.busy == "export") CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = SvColors.Red) })
        }
        SectionHeader("Danger zone")
        Group {
            SettingsRow("Delete account", "Permanently delete your account, posts and media", Icons.Outlined.DeleteForever, { confirmDelete = true }, titleColor = SvColors.Red,
                trailing = { if (state.busy == "delete" || state.busy == "reauth") CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = SvColors.Red) })
        }
    }

    unlinkTarget?.let { (id, provider) ->
        ConfirmDialog("Remove ${providerName(provider)}?", "You won't be able to sign in with ${providerName(provider)} any more.", "Remove",
            { vm.unlink(id, provider) }, { unlinkTarget = null })
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false; deleteText = "" },
            title = { Text("Delete your account?") },
            text = {
                Column {
                    Text("This permanently deletes your profile, posts, comments and uploaded media. Messages you sent are shown as from \"Deleted user\". This can't be undone.")
                    Spacer(Modifier.height(12.dp))
                    SvTextField(deleteText, { deleteText = it }, "Type DELETE to confirm")
                }
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; deleteText = ""; vm.deleteAccount() }, enabled = deleteText == "DELETE") {
                    Text("Delete forever", color = if (deleteText == "DELETE") SvColors.Red else Sv.colors.secondaryText)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false; deleteText = "" }) { Text("Cancel") } },
        )
    }
    if (state.reauthFor != null && activity != null) {
        ReauthDialog(state.firebaseProviders, { provider, password -> vm.reauthenticate(activity, provider, password) }, vm::dismissReauth)
    }
}

@Composable
private fun ReauthDialog(providers: List<String>, onConfirm: (String, String?) -> Unit, onDismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }
    val hasPassword = ProviderAuth.PASSWORD in providers
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Confirm it's you") },
        text = {
            Column {
                Text("For your security, sign in again to continue.")
                if (hasPassword) {
                    Spacer(Modifier.height(12.dp))
                    SvTextField(password, { password = it }, "Password", visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                }
                providers.filter { it != ProviderAuth.PASSWORD }.forEach { p ->
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton("Continue with ${providerName(p)}", { onConfirm(p, null) }, Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = { if (hasPassword) TextButton(onClick = { onConfirm(ProviderAuth.PASSWORD, password) }, enabled = password.isNotEmpty()) { Text("Continue", color = SvColors.Red) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------------------------------------ sessions

@Composable
fun SessionsScreen(nav: AppNavigator, vm: SessionsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var confirmOthers by remember { mutableStateOf(false) }
    SettingsScaffold("Devices", nav) {
        when {
            state.loading && state.items.isEmpty() -> repeat(3) { ListRowSkeleton() }
            state.error != null && state.items.isEmpty() -> ErrorState(state.error!!, vm::load)
            else -> {
                Text("These devices are signed in to your account. Sign out any you don't recognise.",
                    style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText, modifier = Modifier.padding(20.dp))
                Group {
                    state.items.forEach { s ->
                        SettingsRow(
                            (s.deviceName ?: "Unknown device") + if (s.current) " · This device" else "",
                            listOfNotNull(
                                s.platform?.replaceFirstChar { it.uppercase() }, s.appVersion?.let { "v$it" }, s.country,
                                s.lastActiveAt?.let { "Active ${TimeFormat.relative(it)}" },
                            ).joinToString(" · "),
                            if (s.platform == "android") Icons.Outlined.PhoneAndroid else Icons.Outlined.Devices,
                            trailing = {
                                if (!s.current) {
                                    if (state.busy == s.id) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = SvColors.Red)
                                    else TextButton(onClick = { vm.revoke(s.id) }, enabled = state.busy == null) { Text("Sign out", color = SvColors.Red) }
                                }
                            },
                        )
                    }
                }
                if (state.items.any { !it.current }) {
                    Spacer(Modifier.height(20.dp))
                    Group {
                        SettingsRow("Sign out all other devices", null, Icons.AutoMirrored.Outlined.Logout, { confirmOthers = true }, titleColor = SvColors.Red)
                    }
                }
            }
        }
    }
    if (confirmOthers) ConfirmDialog("Sign out other devices?", "Every device except this one will be signed out.", "Sign out", vm::revokeOthers, { confirmOthers = false })
}

// ------------------------------------------------------------------------------------------------ blocked

@Composable
fun BlockedUsersScreen(nav: AppNavigator, vm: BlockedUsersViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    SettingsScaffold("Blocked accounts", nav) {
        when {
            state.loading && state.items.isEmpty() -> repeat(4) { ListRowSkeleton() }
            state.error != null && state.items.isEmpty() -> ErrorState(state.error!!, vm::load)
            state.items.isEmpty() -> EmptyState(Icons.Outlined.Block, "No blocked accounts", "People you block can't see your profile or posts, follow you, or message you.")
            else -> state.items.forEach { b ->
                UserRow(b.user, subtitle = "@${b.user.username}" + (b.blockedAt?.let { " · blocked ${TimeFormat.relative(it)}" } ?: ""), onClick = {}) {
                    if (state.busy == b.user.id) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = SvColors.Red)
                    else OutlinedButton(onClick = { vm.unblock(b) }, enabled = state.busy == null) { Text("Unblock") }
                }
            }
        }
    }
}

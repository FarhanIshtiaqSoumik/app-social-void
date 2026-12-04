package com.socialvoid.app.feature.profile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditProfileScreen(onClose: () -> Unit, vm: EditProfileViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(s.done) { if (s.done) onClose() }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::pickAvatar) }
    val bannerPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::pickBanner) }
    val imageOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    var avatarMenu by remember { mutableStateOf(false) }
    var bannerMenu by remember { mutableStateOf(false) }
    val accent = parseHexColor(s.accentColor)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Edit profile") },
                navigationIcon = { IconButton(onClick = onClose, enabled = !s.saving) { Icon(Icons.Outlined.Close, "Cancel") } },
                actions = {
                    TextButton(onClick = vm::submit, enabled = !s.saving) {
                        if (s.saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = SvColors.Red) else Text("Save", color = SvColors.Red)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
            s.progress?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth(), color = SvColors.Red) }
            Box(Modifier.fillMaxWidth().height(200.dp)) {
                Box(Modifier.fillMaxWidth().height(150.dp).background(accent).clickable { bannerMenu = true }) {
                    val banner: Any? = s.newBanner ?: s.bannerUrl.takeUnless { s.removeBanner }
                    if (banner != null) AsyncImage(banner, "Banner", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    Icon(Icons.Outlined.CameraAlt, "Change banner", tint = Color.White, modifier = Modifier.align(Alignment.Center).size(32.dp).background(Color(0x66000000), CircleShape).padding(6.dp))
                    DropdownMenu(bannerMenu, { bannerMenu = false }) {
                        DropdownMenuItem(text = { Text("Choose banner") }, onClick = { bannerMenu = false; bannerPicker.launch(imageOnly) })
                        if (banner != null) DropdownMenuItem(text = { Text("Remove banner", color = SvColors.Red) }, onClick = { bannerMenu = false; vm.removeBanner() })
                    }
                }
                Box(
                    Modifier.padding(start = 20.dp).align(Alignment.BottomStart).size(100.dp).clip(CircleShape)
                        .border(4.dp, MaterialTheme.colorScheme.background, CircleShape).background(accent.copy(alpha = 0.2f)).clickable { avatarMenu = true },
                    contentAlignment = Alignment.Center,
                ) {
                    val avatar: Any? = s.newAvatar ?: s.avatarUrl.takeUnless { s.removeAvatar }
                    if (avatar != null) AsyncImage(avatar, "Avatar", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    Icon(Icons.Outlined.CameraAlt, "Change photo", tint = Color.White, modifier = Modifier.size(30.dp).background(Color(0x66000000), CircleShape).padding(6.dp))
                    DropdownMenu(avatarMenu, { avatarMenu = false }) {
                        DropdownMenuItem(text = { Text("Choose photo") }, onClick = { avatarMenu = false; avatarPicker.launch(imageOnly) })
                        if (avatar != null) DropdownMenuItem(text = { Text("Remove photo", color = SvColors.Red) }, onClick = { avatarMenu = false; vm.removeAvatar() })
                    }
                }
            }
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (s.conflict) StaleBanner("Your profile was updated elsewhere. Review your changes and save again.")
                SvTextField(s.displayName, vm::setDisplayName, "Display name", error = s.fieldErrors["display_name"], supporting = "${s.displayName.length}/50")
                SvTextField(s.bio, vm::setBio, "Bio", singleLine = false, minLines = 3, error = s.fieldErrors["bio"], supporting = "${s.bio.length}/300 · Markdown supported")
                SvTextField(s.customStatus, vm::setStatus, "Status", error = s.fieldErrors["custom_status"], supporting = "What are you up to? ${s.customStatus.length}/80")
                SvTextField(
                    s.website, vm::setWebsite, "Website", error = s.fieldErrors["website"],
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Text("Accent colour", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    ACCENT_COLORS.forEach { hex ->
                        val c = parseHexColor(hex)
                        Box(
                            Modifier.size(28.dp).clip(CircleShape).background(c)
                                .border(if (s.accentColor.equals(hex, true)) 3.dp else 0.dp, MaterialTheme.colorScheme.onBackground, CircleShape)
                                .clickable { vm.setAccent(hex) },
                            contentAlignment = Alignment.Center,
                        ) { if (s.accentColor.equals(hex, true)) Icon(Icons.Outlined.Check, "Selected", tint = Color.White, modifier = Modifier.size(16.dp)) }
                    }
                }
                Spacer(Modifier.height(4.dp))
                SvCard {
                    SettingsRow(
                        "Private account", "Only approved followers can see your posts and follower lists.",
                        trailing = { SvSwitch(s.isPrivate, vm::setPrivate) }, onClick = { vm.setPrivate(!s.isPrivate) },
                    )
                }
                Text(
                    "Avatars up to 5 MB and banners up to 10 MB. Large photos are resized automatically.",
                    style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText,
                )
            }
        }
    }
}

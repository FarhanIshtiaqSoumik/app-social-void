package com.socialvoid.app.core.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.RecoveryAction
import com.socialvoid.app.core.network.UserSummary
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors

fun parseHexColor(hex: String?, fallback: Color = SvColors.Red): Color = try {
    if (hex == null || !hex.startsWith("#") || hex.length != 7) fallback else Color(android.graphics.Color.parseColor(hex))
} catch (_: Exception) { fallback }

@Composable
fun Avatar(url: String?, name: String, size: Dp = 40.dp, accent: String? = null, modifier: Modifier = Modifier, online: Boolean = false) {
    Box(modifier.size(size)) {
        val bg = parseHexColor(accent)
        Box(
            Modifier.fillMaxSize().clip(CircleShape).background(bg.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.trim().firstOrNull()?.uppercase() ?: "?",
                color = bg, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.42f).sp,
            )
            if (url != null) {
                AsyncImage(model = url, contentDescription = "$name's avatar", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(CircleShape))
            }
        }
        if (online) {
            Box(
                Modifier.size(size * 0.28f).align(Alignment.BottomEnd).clip(CircleShape)
                    .background(SvColors.Online).border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
            )
        }
    }
}

@Composable
fun UserAvatar(user: UserSummary, size: Dp = 40.dp, modifier: Modifier = Modifier, online: Boolean = false) =
    Avatar(user.avatarUrl, user.displayName.ifBlank { user.username }, size, user.accentColor, modifier, online)

/** Primary red button with the pressed colour from the design system. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false, icon: ImageVector? = null) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        interactionSource = interaction,
        modifier = modifier.heightIn(min = 50.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (pressed) SvColors.RedPressed else SvColors.Red, contentColor = Color.White),
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        } else {
            if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, loading: Boolean = false) {
    OutlinedButton(
        onClick = onClick, enabled = enabled && !loading, modifier = modifier.heightIn(min = 50.dp), shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else {
            if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun SvCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val base = modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Sv.colors.card)
    Column((if (onClick != null) base.clickable(onClick = onClick) else base), content = content)
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), style = MaterialTheme.typography.labelMedium, color = Sv.colors.secondaryText,
        modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
fun CenteredLoading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = SvColors.Red) }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(SvColors.Red.copy(alpha = 0.1f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = SvColors.Red, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Sv.colors.secondaryText, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            PrimaryButton(actionLabel, onAction)
        }
    }
}

@Composable
fun ErrorState(error: AppError, onRetry: (() -> Unit)?, modifier: Modifier = Modifier) {
    val offline = error.code.name.startsWith("NETWORK")
    EmptyState(
        icon = if (offline) Icons.Outlined.CloudOff else Icons.Outlined.ErrorOutline,
        title = if (offline) "You're offline" else "Something went wrong",
        body = error.message + (error.retryAfterSeconds?.let { "\nTry again in ${it}s." } ?: ""),
        modifier = modifier,
        actionLabel = if (onRetry != null && (error.retryable || error.recovery == RecoveryAction.RETRY || offline)) "Try again" else null,
        onAction = onRetry,
    )
}

/** Inline banner shown above cached content when it couldn't be refreshed. */
@Composable
fun StaleBanner(text: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp))
            .background(SvColors.Warning.copy(alpha = 0.14f)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.CloudOff, null, tint = SvColors.Warning, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        if (onRetry != null) TextButton(onClick = onRetry) { Text("Retry", color = SvColors.Red) }
    }
}

@Composable
fun SkeletonBlock(modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(0.45f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    Box(modifier.alpha(alpha).clip(RoundedCornerShape(8.dp)).background(Sv.colors.skeleton))
}

@Composable
fun PostSkeleton() {
    SvCard(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            SkeletonBlock(Modifier.size(42.dp).clip(CircleShape))
            Spacer(Modifier.width(12.dp))
            Column {
                SkeletonBlock(Modifier.width(140.dp).height(14.dp))
                Spacer(Modifier.height(6.dp))
                SkeletonBlock(Modifier.width(90.dp).height(12.dp))
            }
        }
        SkeletonBlock(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(14.dp))
        Spacer(Modifier.height(8.dp))
        SkeletonBlock(Modifier.padding(horizontal = 16.dp).fillMaxWidth(0.7f).height(14.dp))
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun ListRowSkeleton() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        SkeletonBlock(Modifier.size(52.dp).clip(CircleShape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            SkeletonBlock(Modifier.fillMaxWidth(0.5f).height(14.dp))
            Spacer(Modifier.height(8.dp))
            SkeletonBlock(Modifier.fillMaxWidth(0.8f).height(12.dp))
        }
    }
}

@Composable
fun LoadMoreFooter(loading: Boolean, error: AppError?, onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp, color = SvColors.Red)
            error != null -> TextButton(onClick = onRetry) { Text("Couldn't load more · Retry", color = SvColors.Red) }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String, text: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = true,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) {
                Text(confirmLabel, color = if (destructive) SvColors.Red else MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

val REPORT_REASONS = listOf(
    "spam" to "Spam",
    "harassment" to "Harassment or bullying",
    "impersonation" to "Impersonation",
    "inappropriate" to "Inappropriate content",
    "privacy" to "Privacy violation",
    "other" to "Something else",
)

@Composable
fun ReportDialog(title: String, onSubmit: (reason: String, details: String) -> Unit, onDismiss: () -> Unit) {
    var reason by remember { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                REPORT_REASONS.forEach { (key, label) ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { reason = key }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = reason == key, onClick = { reason = key }, colors = RadioButtonDefaults.colors(selectedColor = SvColors.Red))
                        Text(label)
                    }
                }
                OutlinedTextField(
                    value = details, onValueChange = { if (it.length <= 1000) details = it },
                    label = { Text("Details (optional)") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), maxLines = 4,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = reason != null, onClick = { onSubmit(reason!!, details.trim()); onDismiss() }) {
                Text("Report", color = if (reason != null) SvColors.Red else Sv.colors.secondaryText, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun SettingsRow(
    title: String, subtitle: String? = null, icon: ImageVector? = null, onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null, titleColor: Color = Color.Unspecified,
) {
    Row(
        Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (titleColor != Color.Unspecified) titleColor else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

@Composable
fun SvSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Switch(
        checked = checked, onCheckedChange = onCheckedChange, enabled = enabled,
        colors = SwitchDefaults.colors(checkedTrackColor = SvColors.Red, checkedThumbColor = Color.White),
    )
}

@Composable
fun SvTextField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    error: String? = null, supporting: String? = null, singleLine: Boolean = true, enabled: Boolean = true,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    trailingIcon: @Composable (() -> Unit)? = null, minLines: Int = 1, maxLines: Int = if (singleLine) 1 else 6,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, label = { Text(label) }, modifier = modifier.fillMaxWidth(),
        isError = error != null, singleLine = singleLine, enabled = enabled, keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions, visualTransformation = visualTransformation, trailingIcon = trailingIcon,
        minLines = minLines, maxLines = maxLines, shape = RoundedCornerShape(14.dp),
        supportingText = (error ?: supporting)?.let { msg -> { Text(msg) } },
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = SvColors.Red, focusedLabelColor = SvColors.Red, cursorColor = SvColors.Red),
    )
}

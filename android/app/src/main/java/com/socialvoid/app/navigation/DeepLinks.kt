package com.socialvoid.app.navigation

import android.net.Uri
import com.socialvoid.app.core.config.AppConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** A validated in-app destination parsed from a link or notification. */
sealed interface DeepLink {
    val accountUserId: String?
    data class PostLink(val postId: String, override val accountUserId: String? = null) : DeepLink
    data class ProfileLink(val handle: String, override val accountUserId: String? = null) : DeepLink
    data class ConversationLink(val conversationId: String, override val accountUserId: String? = null) : DeepLink
    data class NotificationsLink(override val accountUserId: String? = null) : DeepLink
    /** Firebase email action (verify email / reset password) opened in the app. */
    data class AuthAction(val mode: String, val oobCode: String, override val accountUserId: String? = null) : DeepLink
}

private val UUID_RE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val USERNAME_RE = Regex("^[a-z0-9_.]{3,30}$")

object DeepLinkParser {
    /** Strictly validates links; anything unexpected is ignored (PRD §21.5). */
    fun parse(uri: Uri?): DeepLink? {
        uri ?: return null
        val account = uri.getQueryParameter("account")?.takeIf { UUID_RE.matches(it) }
        val segments = uri.pathSegments ?: emptyList()
        if (uri.scheme == "socialvoid") {
            val first = uri.host ?: return null
            val arg = segments.firstOrNull()
            return when (first) {
                "post" -> arg?.takeIf { UUID_RE.matches(it) }?.let { DeepLink.PostLink(it, account) }
                "conversation" -> arg?.takeIf { UUID_RE.matches(it) }?.let { DeepLink.ConversationLink(it, account) }
                "user" -> arg?.takeIf { UUID_RE.matches(it) }?.let { DeepLink.ProfileLink(it, account) }
                "profile" -> arg?.lowercase()?.takeIf { USERNAME_RE.matches(it) }?.let { DeepLink.ProfileLink(it, account) }
                "notifications" -> DeepLink.NotificationsLink(account)
                else -> null
            }
        }
        if (uri.scheme == "https") {
            if (segments.size >= 3 && segments[0] == "__" && segments[1] == "auth" && segments[2] == "action") {
                val mode = uri.getQueryParameter("mode") ?: return null
                val code = uri.getQueryParameter("oobCode") ?: return null
                if (mode !in setOf("verifyEmail", "resetPassword")) return null
                return DeepLink.AuthAction(mode, code)
            }
            val webHost = Uri.parse(AppConfig.publicWebBase).host
            if (uri.host != webHost || segments.size != 2) return null
            return when (segments[0]) {
                "p" -> segments[1].takeIf { UUID_RE.matches(it) }?.let { DeepLink.PostLink(it) }
                "u" -> segments[1].lowercase().takeIf { USERNAME_RE.matches(it) }?.let { DeepLink.ProfileLink(it) }
                else -> null
            }
        }
        return null
    }
}

/** Holds a deep link until the app is ready (signed in, right account) to open it. */
@Singleton
class DeepLinkRouter @Inject constructor() {
    private val _pending = MutableStateFlow<DeepLink?>(null)
    val pending: StateFlow<DeepLink?> = _pending.asStateFlow()
    fun submit(link: DeepLink?) { if (link != null) _pending.value = link }
    fun consume(): DeepLink? = _pending.value.also { _pending.value = null }
}

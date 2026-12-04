package com.socialvoid.app.core.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.socialvoid.app.core.datastore.AppPreferences
import com.socialvoid.app.core.session.SessionManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * Receives data-only FCM messages and builds the notification locally, so the app controls
 * channels, grouping, account routing and previews. Push is only a hint: content is always
 * re-fetched and re-authorised through the API when opened (PRD §15.2).
 */
@AndroidEntryPoint
class SocialVoidMessagingService : FirebaseMessagingService() {
    @Inject lateinit var sessions: SessionManager
    @Inject lateinit var prefs: AppPreferences

    override fun onNewToken(token: String) {
        sessions.onNewPushToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        val eventType = data["event_type"] ?: return
        val recipient = data["recipient_id"]
        // Only show notifications for accounts that are still saved on this device.
        val saved = runBlocking { prefs.accountsNow() }
        if (recipient != null && saved.none { it.userId == recipient }) return
        val title = data["title"]?.takeIf { it.isNotBlank() } ?: "Social Void"
        val body = data["body"]?.takeIf { it.isNotBlank() } ?: "You have a new notification"
        val targetId = data["target_id"]?.takeIf { it.isNotBlank() }
        val link = Notifications.deepLinkFor(eventType, data["target_type"], targetId, data, recipient)
        val multiAccount = saved.size > 1
        val accountLabel = saved.firstOrNull { it.userId == recipient }?.username
        val shownTitle = if (multiAccount && accountLabel != null) "$title · @$accountLabel" else title
        val id = if (eventType == "new_message" && targetId != null) targetId.hashCode() else (data["notification_id"] ?: message.messageId ?: title).hashCode()
        Notifications.show(this, id, eventType, shownTitle, body, link, groupKey = if (eventType == "new_message") "messages_$recipient" else null)
    }
}

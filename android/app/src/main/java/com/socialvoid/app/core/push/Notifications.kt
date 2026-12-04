package com.socialvoid.app.core.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.socialvoid.app.MainActivity
import com.socialvoid.app.R

object Notifications {
    const val CHANNEL_MESSAGES = "messages"
    const val CHANNEL_SOCIAL = "social"
    const val CHANNEL_SECURITY = "security"

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "New direct messages"
                },
                NotificationChannel(CHANNEL_SOCIAL, "Activity", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Followers, reactions, comments, replies and mentions"
                },
                NotificationChannel(CHANNEL_SECURITY, "Account & security", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Sign-ins, account changes and moderation notices"
                },
            ),
        )
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun channelFor(eventType: String): String = when (eventType) {
        "new_message" -> CHANNEL_MESSAGES
        "security", "moderation" -> CHANNEL_SECURITY
        else -> CHANNEL_SOCIAL
    }

    /** Deep link for a notification target (re-authorised by the backend when opened). */
    fun deepLinkFor(eventType: String, targetType: String?, targetId: String?, data: Map<String, String>, accountUserId: String?): Uri {
        val base = when {
            eventType == "new_message" && targetId != null -> "socialvoid://conversation/$targetId"
            targetType == "post" && targetId != null -> "socialvoid://post/$targetId"
            targetType == "comment" && data["post_id"] != null -> "socialvoid://post/${data["post_id"]}"
            targetType == "user" && targetId != null -> "socialvoid://user/$targetId"
            eventType in setOf("new_follower", "follow_request", "follow_accepted") -> "socialvoid://notifications"
            else -> "socialvoid://notifications"
        }
        return Uri.parse(base).buildUpon().apply { if (accountUserId != null) appendQueryParameter("account", accountUserId) }.build()
    }

    fun show(context: Context, id: Int, eventType: String, title: String, body: String, link: Uri, groupKey: String?) {
        if (!canPost(context)) return
        val intent = Intent(Intent.ACTION_VIEW, link, context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pending = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, channelFor(eventType))
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFFE53935.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setCategory(if (eventType == "new_message") NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_SOCIAL)
            .setPriority(if (eventType == "new_message") NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .apply { if (groupKey != null) setGroup(groupKey) }
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
        }
    }

    fun cancelConversation(context: Context, conversationId: String) {
        NotificationManagerCompat.from(context).cancel(conversationId.hashCode())
    }
}

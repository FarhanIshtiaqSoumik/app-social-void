package com.socialvoid.app.navigation

import kotlinx.serialization.Serializable

/** Type-safe navigation destinations. Only IDs are passed; screens load data from repositories. */
sealed interface Route {
    @Serializable data object Home : Route
    @Serializable data object Chats : Route
    @Serializable data object MyProfile : Route

    @Serializable data class PostDetail(val postId: String, val commentId: String? = null) : Route
    @Serializable data class Composer(val editPostId: String? = null) : Route
    @Serializable data class Profile(val handle: String) : Route
    @Serializable data object EditProfile : Route
    @Serializable data class FollowList(val userId: String, val following: Boolean, val title: String) : Route
    @Serializable data object FollowRequests : Route
    @Serializable data class Conversation(val conversationId: String) : Route
    @Serializable data object NewChat : Route
    @Serializable data object Search : Route
    @Serializable data class Hashtag(val tag: String) : Route
    @Serializable data object Trending : Route
    @Serializable data object Notifications : Route
    @Serializable data object Saved : Route
    @Serializable data object Settings : Route
    @Serializable data object AccountSettings : Route
    @Serializable data object PrivacySettings : Route
    @Serializable data object NotificationSettings : Route
    @Serializable data object Sessions : Route
    @Serializable data object BlockedUsers : Route
    @Serializable data class Legal(val document: String) : Route
    @Serializable data object Credits : Route
    @Serializable data object ArchivedChats : Route
}

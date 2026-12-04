package com.socialvoid.app.core.config

import com.socialvoid.app.BuildConfig

/** Build-time configuration. Contains no secrets — only public endpoints and identifiers. */
object AppConfig {
    val apiBaseUrl: String = BuildConfig.API_BASE_URL.trimEnd('/')
    val apiRoot: String = "$apiBaseUrl/api/v1/"
    val webSocketUrl: String = BuildConfig.WS_BASE_URL.trimEnd('/') + "/api/v1/realtime"
    val googleWebClientId: String = BuildConfig.GOOGLE_WEB_CLIENT_ID
    val publicWebBase: String = BuildConfig.PUBLIC_WEB_BASE.trimEnd('/')
    val versionName: String = BuildConfig.VERSION_NAME
    val versionCode: Int = BuildConfig.VERSION_CODE
    val isDebug: Boolean = BuildConfig.DEBUG

    /** True when the build has a real backend URL (not the placeholder default). */
    val isBackendConfigured: Boolean = !apiBaseUrl.contains("example.workers.dev")
    val isGoogleSignInConfigured: Boolean = googleWebClientId.isNotBlank()

    fun postLink(postId: String) = "$publicWebBase/p/$postId"
    fun profileLink(username: String) = "$publicWebBase/u/$username"
}

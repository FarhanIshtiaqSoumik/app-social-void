package com.socialvoid.app.core.auth

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.socialvoid.app.core.network.TokenSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Multi-account support on top of Firebase Authentication. Firebase keeps one signed-in user per
 * FirebaseApp instance, so each Social Void account on the device gets its own named FirebaseApp.
 * That keeps credentials, token refresh and sign-out fully isolated per account (PRD §5.5).
 */
@Singleton
class FirebaseAccounts @Inject constructor(@ApplicationContext private val context: Context) {

    private val defaultOptions: FirebaseOptions? by lazy {
        try {
            FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }?.options
                ?: FirebaseOptions.fromResource(context)
        } catch (_: Exception) {
            null
        }
    }

    /** False when the APK was built without Firebase configuration. */
    val isConfigured: Boolean
        get() = defaultOptions?.let { it.apiKey.isNotBlank() && it.applicationId.isNotBlank() } == true

    fun newAccountKey(): String = "sv_" + UUID.randomUUID().toString().replace("-", "").take(20)

    @Synchronized
    fun app(key: String): FirebaseApp {
        FirebaseApp.getApps(context).firstOrNull { it.name == key }?.let { return it }
        val options = defaultOptions ?: error("Firebase is not configured")
        return FirebaseApp.initializeApp(context, options, key)
    }

    fun auth(key: String): FirebaseAuth = FirebaseAuth.getInstance(app(key))

    fun user(key: String): FirebaseUser? = try { auth(key).currentUser } catch (_: Exception) { null }

    fun tokenSource(key: String): TokenSource = TokenSource { force ->
        val user = user(key) ?: return@TokenSource null
        try {
            Tasks.await(user.getIdToken(force), 30, TimeUnit.SECONDS).token
        } catch (_: Exception) {
            null
        }
    }

    /** Signs the account out and removes its Firebase app instance. */
    fun signOut(key: String) {
        try {
            auth(key).signOut()
            FirebaseApp.getApps(context).firstOrNull { it.name == key }?.delete()
        } catch (_: Exception) {
        }
    }
}

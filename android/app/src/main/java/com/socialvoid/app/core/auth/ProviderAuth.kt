package com.socialvoid.app.core.auth

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.config.AppConfig
import kotlinx.coroutines.tasks.await

/** Thrown when the user dismissed a provider sheet; callers ignore it silently. */
class ProviderCancelled : Exception("cancelled")

/**
 * Provider operations for an already signed-in Firebase user: re-authentication (needed before
 * sensitive backend actions, which check `auth_time`) and linking additional sign-in methods.
 */
object ProviderAuth {
    const val GOOGLE = "google.com"
    const val GITHUB = "github.com"
    const val PASSWORD = "password"

    fun providersOf(user: FirebaseUser): List<String> = user.providerData.map { it.providerId }.filter { it != "firebase" }

    private suspend fun googleIdToken(activity: Activity): String {
        if (!AppConfig.isGoogleSignInConfigured) throw AppError.of(ErrorCode.AUTH_PROVIDER_ERROR, "Google sign-in isn't configured for this build.")
        val option = GetGoogleIdOption.Builder()
            .setServerClientId(AppConfig.googleWebClientId)
            .setFilterByAuthorizedAccounts(false)
            .setAutoSelectEnabled(false)
            .build()
        val credential = try {
            CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build()).credential
        } catch (e: GetCredentialCancellationException) {
            throw ProviderCancelled()
        } catch (e: NoCredentialException) {
            throw AppError.of(ErrorCode.AUTH_PROVIDER_ERROR, "No Google account is available on this device.")
        }
        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw AppError.of(ErrorCode.AUTH_PROVIDER_ERROR)
        }
        return GoogleIdTokenCredential.createFrom(credential.data).idToken
    }

    private fun github() = OAuthProvider.newBuilder(GITHUB).setScopes(listOf("user:email")).build()

    private inline fun <T> mapErrors(block: () -> T): T = try {
        block()
    } catch (e: ProviderCancelled) {
        throw e
    } catch (e: FirebaseAuthUserCollisionException) {
        throw AppError.of(ErrorCode.RESOURCE_CONFLICT, "This sign-in method is already used by another account.")
    } catch (e: FirebaseAuthInvalidCredentialsException) {
        throw AppError.of(ErrorCode.AUTH_INVALID, "That password isn't correct.")
    } catch (e: FirebaseAuthException) {
        if (e.errorCode == "ERROR_WEB_CONTEXT_CANCELED") throw ProviderCancelled()
        throw AppError.of(ErrorCode.AUTH_PROVIDER_ERROR)
    }

    /**
     * Re-authenticates with the strongest available method: password if given, otherwise the first
     * linked social provider. Forces a fresh ID token afterwards so the backend sees a new auth_time.
     */
    suspend fun reauthenticate(activity: Activity, user: FirebaseUser, password: String?, provider: String) {
        mapErrors {
            when (provider) {
                PASSWORD -> {
                    val email = user.email ?: throw AppError.of(ErrorCode.AUTH_INVALID)
                    if (password.isNullOrEmpty()) throw AppError.of(ErrorCode.VALIDATION_ERROR, "Enter your password.")
                    user.reauthenticate(EmailAuthProvider.getCredential(email, password)).await()
                }
                GOOGLE -> user.reauthenticate(GoogleAuthProvider.getCredential(googleIdToken(activity), null)).await()
                GITHUB -> user.startActivityForReauthenticateWithProvider(activity, github()).await()
                else -> throw AppError.of(ErrorCode.AUTH_PROVIDER_ERROR)
            }
            user.getIdToken(true).await()
        }
    }

    suspend fun link(activity: Activity, user: FirebaseUser, provider: String) {
        mapErrors {
            when (provider) {
                GOOGLE -> user.linkWithCredential(GoogleAuthProvider.getCredential(googleIdToken(activity), null)).await()
                GITHUB -> user.startActivityForLinkWithProvider(activity, github()).await()
                else -> throw AppError.of(ErrorCode.AUTH_PROVIDER_ERROR)
            }
            user.getIdToken(true).await()
        }
    }

    suspend fun unlinkLocal(user: FirebaseUser, provider: String) {
        try {
            if (provider in providersOf(user) && provider != PASSWORD) {
                user.unlink(provider).await()
                user.getIdToken(true).await()
            }
        } catch (_: Exception) {
            // Backend is the source of truth; a stale Firebase link only affects which sheets we offer.
        }
    }
}

package com.socialvoid.app.feature.profile

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.data.updateProfileWithRemovals
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.media.MediaUploader
import com.socialvoid.app.core.network.UpdateProfileRequest
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class EditProfileState(
    val displayName: String,
    val bio: String,
    val website: String,
    val customStatus: String,
    val accentColor: String,
    val isPrivate: Boolean,
    val avatarUrl: String?,
    val bannerUrl: String?,
    val newAvatar: Uri? = null,
    val newBanner: Uri? = null,
    val removeAvatar: Boolean = false,
    val removeBanner: Boolean = false,
    val saving: Boolean = false,
    val progress: Float? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
    val conflict: Boolean = false,
    val done: Boolean = false,
)

val ACCENT_COLORS = listOf("#E53935", "#D81B60", "#8E24AA", "#3949AB", "#1E88E5", "#00897B", "#43A047", "#F4511E", "#6D4C41", "#111111")

@HiltViewModel
class EditProfileViewModel @Inject constructor(
    sessions: SessionManager,
    private val toasts: ToastManager,
    private val uploader: MediaUploader,
    private val savedState: SavedStateHandle,
) : SessionViewModel(sessions) {
    private fun initial(): EditProfileState {
        val p = session.account.value.profile
        return EditProfileState(
            displayName = savedState["dn"] ?: p.displayName, bio = savedState["bio"] ?: p.bio, website = savedState["web"] ?: p.website,
            customStatus = savedState["status"] ?: p.customStatus, accentColor = savedState["accent"] ?: p.accentColor,
            isPrivate = savedState["private"] ?: p.isPrivate, avatarUrl = p.avatarUrl, bannerUrl = p.bannerUrl,
        )
    }

    private val _state = MutableStateFlow(initial())
    val state: StateFlow<EditProfileState> = _state.asStateFlow()

    private fun save(transform: (EditProfileState) -> EditProfileState) {
        _state.update(transform)
        val s = _state.value
        savedState["dn"] = s.displayName; savedState["bio"] = s.bio; savedState["web"] = s.website
        savedState["status"] = s.customStatus; savedState["accent"] = s.accentColor; savedState["private"] = s.isPrivate
    }

    fun setDisplayName(v: String) = save { it.copy(displayName = v.take(50), fieldErrors = it.fieldErrors - "display_name") }
    fun setBio(v: String) = save { it.copy(bio = v.take(300)) }
    fun setWebsite(v: String) = save { it.copy(website = v.take(200).trim(), fieldErrors = it.fieldErrors - "website") }
    fun setStatus(v: String) = save { it.copy(customStatus = v.take(80)) }
    fun setAccent(v: String) = save { it.copy(accentColor = v) }
    fun setPrivate(v: Boolean) = save { it.copy(isPrivate = v) }
    fun pickAvatar(uri: Uri) = _state.update { it.copy(newAvatar = uri, removeAvatar = false) }
    fun pickBanner(uri: Uri) = _state.update { it.copy(newBanner = uri, removeBanner = false) }
    fun removeAvatar() = _state.update { it.copy(newAvatar = null, removeAvatar = true) }
    fun removeBanner() = _state.update { it.copy(newBanner = null, removeBanner = true) }

    fun submit() {
        val s = _state.value
        if (s.saving) return
        val errors = buildMap {
            if (s.displayName.isBlank()) put("display_name", "Enter a display name.")
            if (s.website.isNotBlank() && !Regex("^(https?://)?[\\w.-]+\\.[a-z]{2,}(/\\S*)?$", RegexOption.IGNORE_CASE).matches(s.website)) put("website", "Enter a valid website address.")
        }
        if (errors.isNotEmpty()) { _state.update { it.copy(fieldErrors = errors) }; return }
        _state.update { it.copy(saving = true, conflict = false) }
        viewModelScope.launch {
            try {
                val avatarId = s.newAvatar?.let { uri -> uploader.upload(session.api, uri, "avatar") { p -> _state.update { it.copy(progress = p) } }.id }
                val bannerId = s.newBanner?.let { uri -> uploader.upload(session.api, uri, "banner") { p -> _state.update { it.copy(progress = p) } }.id }
                val current = session.account.value.profile
                val request = UpdateProfileRequest(
                    displayName = s.displayName.trim().takeIf { it != current.displayName },
                    bio = s.bio.trim().takeIf { it != current.bio },
                    website = s.website.takeIf { it != current.website },
                    customStatus = s.customStatus.trim().takeIf { it != current.customStatus },
                    accentColor = s.accentColor.takeIf { it != current.accentColor },
                    isPrivate = s.isPrivate.takeIf { it != current.isPrivate },
                    avatarMediaId = avatarId,
                    bannerMediaId = bannerId,
                    version = current.version,
                )
                val account = repos.profiles.updateProfileWithRemovals(request, s.removeAvatar && avatarId == null, s.removeBanner && bannerId == null)
                sessions.updateAccount(account)
                toasts.success("Profile updated")
                _state.update { it.copy(saving = false, done = true, progress = null) }
            } catch (e: Throwable) {
                val err = e.toAppError()
                val fields = err.fieldErrors()
                _state.update { it.copy(saving = false, progress = null, fieldErrors = fields, conflict = err.code == ErrorCode.RESOURCE_CONFLICT) }
                if (err.code == ErrorCode.RESOURCE_CONFLICT) {
                    // Someone else (another device) changed the profile: reload the latest version.
                    sessions.refreshAccount()
                    toasts.error("Your profile changed on another device. We loaded the latest version — review and save again.")
                } else if (fields.isEmpty()) toasts.error(err)
            }
        }
    }
}

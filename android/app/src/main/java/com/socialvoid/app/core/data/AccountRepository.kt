package com.socialvoid.app.core.data

import com.socialvoid.app.core.network.*
import kotlinx.serialization.json.JsonObject

class AccountRepository(private val ctx: AccountContext) {
    private val api get() = ctx.api
    suspend fun checkUsername(username: String) = apiCall { api.checkUsername(username) }
    suspend fun changeUsername(username: String) = apiCall { api.updateAccount(UpdateAccountRequest(username)) }
    suspend fun sessions() = apiCall { api.sessions() }.items
    suspend fun revokeSession(id: String) { apiCall { api.revokeSession(id) } }
    suspend fun revokeOthers() = apiCall { api.revokeOtherSessions() }.revoked
    suspend fun settings() = apiCall { api.settings() }
    suspend fun updateSettings(patch: JsonObject) = apiCall { api.updateSettings(patch) }
    suspend fun linkProvider() = apiCall { api.linkProvider() }
    suspend fun unlinkProvider(id: String) = apiCall { api.unlinkProvider(id) }
    suspend fun deleteAccount() { apiCall { api.deleteAccount(DeleteAccountRequest()) } }
    suspend fun export(): JsonObject = apiCall { api.exportData() }
}

package com.arflix.tv.data.repository.simkl

import android.content.Context
import androidx.datastore.preferences.core.edit
import com.arflix.tv.data.api.SimklApi
import com.arflix.tv.data.api.SimklPinResponse
import com.arflix.tv.data.repository.ProfileManager
import com.arflix.tv.util.Constants
import com.arflix.tv.util.simklDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

class SimklPinExpiredException(message: String) : Exception(message)

/**
 * Manages profile-scoped Simkl PIN authentication using direct client credentials.
 */
@Singleton
class SimklAuthManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val simklApi: SimklApi,
    private val profileManager: ProfileManager
) {
    private fun accessTokenKey(profileId: String = profileManager.getProfileIdSync()) =
        profileManager.profileStringKeyFor(profileId, "simkl_access_token")

    private fun usernameKey(profileId: String = profileManager.getProfileIdSync()) =
        profileManager.profileStringKeyFor(profileId, "simkl_username")

    private fun lastSyncKey(profileId: String = profileManager.getProfileIdSync()) =
        profileManager.profileStringKeyFor(profileId, "simkl_last_sync_at")

    val clientId: String
        get() = Constants.SIMKL_CLIENT_ID

    fun observeConnected(): Flow<Boolean> {
        val key = accessTokenKey()
        return context.simklDataStore.data.map { prefs -> !prefs[key].isNullOrBlank() }
    }

    suspend fun getAccessToken(profileId: String = profileManager.getProfileIdSync()): String? {
        val prefs = context.simklDataStore.data.first()
        return prefs[accessTokenKey(profileId)]?.takeIf { it.isNotBlank() }
    }

    suspend fun getUsername(profileId: String = profileManager.getProfileIdSync()): String? {
        val prefs = context.simklDataStore.data.first()
        return prefs[usernameKey(profileId)]?.takeIf { it.isNotBlank() }
    }

    suspend fun getLastSyncTime(profileId: String = profileManager.getProfileIdSync()): String? {
        val prefs = context.simklDataStore.data.first()
        return prefs[lastSyncKey(profileId)]?.takeIf { it.isNotBlank() }
    }

    suspend fun setLastSyncTime(timestampIso: String, profileId: String = profileManager.getProfileIdSync()) {
        context.simklDataStore.edit { prefs ->
            prefs[lastSyncKey(profileId)] = timestampIso
        }
    }

    suspend fun isConnected(profileId: String = profileManager.getProfileIdSync()): Boolean {
        return !getAccessToken(profileId).isNullOrBlank()
    }

    fun cacheIdentity(token: String, profileId: String = profileManager.getProfileIdSync()): String =
        "$profileId:${token.hashCode()}"

    suspend fun startPinAuth(): SimklPinResponse {
        val id = clientId
        if (id.isBlank()) {
            throw IllegalStateException("SIMKL_CLIENT_ID is not configured.")
        }
        return simklApi.getPinCode(id)
    }

    suspend fun pollPinAuth(userCode: String, profileId: String = profileManager.getProfileIdSync()): Boolean {
        val id = clientId
        if (id.isBlank()) {
            throw IllegalStateException("SIMKL_CLIENT_ID is not configured.")
        }
        val response = simklApi.pollPinToken(userCode, id)
        if (response.result.equals("OK", ignoreCase = true) && !response.accessToken.isNullOrBlank()) {
            context.simklDataStore.edit { prefs ->
                prefs[accessTokenKey(profileId)] = response.accessToken
            }
            val username = fetchUsername(response.accessToken)
            if (!username.isNullOrBlank()) {
                context.simklDataStore.edit { prefs ->
                    prefs[usernameKey(profileId)] = username
                }
            }
            return true
        }
        if (!response.deviceCode.isNullOrBlank()) {
            throw SimklPinExpiredException("Simkl PIN expired or invalid")
        }
        return false
    }

    suspend fun fetchUsername(tokenOverride: String? = null): String? {
        val token = tokenOverride ?: getAccessToken() ?: return null
        val id = clientId.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            val res = simklApi.getUserSettings("Bearer $token", id)
            res.user?.name?.takeIf { it.isNotBlank() }
                ?: res.user?.username?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    suspend fun disconnect(profileId: String = profileManager.getProfileIdSync()) {
        context.simklDataStore.edit { prefs ->
            prefs.remove(accessTokenKey(profileId))
            prefs.remove(usernameKey(profileId))
            prefs.remove(lastSyncKey(profileId))
        }
    }
}

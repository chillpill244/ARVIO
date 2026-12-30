package com.arflix.tv.data.repository.simkl

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.edit
import com.arflix.tv.data.api.SimklApi
import com.arflix.tv.data.api.SimklPinResponse
import com.arflix.tv.data.repository.ProfileManager
import com.arflix.tv.util.Constants
import com.arflix.tv.util.simklDataStore
import com.google.gson.Gson
import com.google.gson.JsonObject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

class SimklPinExpiredException(message: String) : Exception(message)

/**
 * Manages profile-scoped Simkl OAuth 2.0 Device Flow authentication (with PKCE and
 * automatic refresh-token renewal) using direct client credentials.
 */
@Singleton
class SimklAuthManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val simklApi: SimklApi,
    private val profileManager: ProfileManager
) {
    private data class DeviceSession(
        val deviceCode: String,
        val userCode: String,
        val verifier: String,
        val profileId: String,
        var intervalSec: Int = 5,
        var nextPollAtMs: Long = 0L
    )

    private val refreshMutex = Mutex()
    @Volatile private var activeSession: DeviceSession? = null

    private fun accessTokenKey(profileId: String = profileManager.getProfileIdSync()) =
        profileManager.profileStringKeyFor(profileId, "simkl_access_token")

    private fun refreshTokenKey(profileId: String = profileManager.getProfileIdSync()) =
        profileManager.profileStringKeyFor(profileId, "simkl_refresh_token")

    private fun expiresAtKey(profileId: String = profileManager.getProfileIdSync()) =
        profileManager.profileStringKeyFor(profileId, "simkl_expires_at_ms")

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
        val token = prefs[accessTokenKey(profileId)]?.takeIf { it.isNotBlank() } ?: return null
        val expiresAtMs = prefs[expiresAtKey(profileId)]?.toLongOrNull() ?: 0L
        val refreshToken = prefs[refreshTokenKey(profileId)]?.takeIf { it.isNotBlank() }
        // Refresh proactively if within 60 seconds of expiry
        if (refreshToken != null && expiresAtMs > 0L && expiresAtMs - System.currentTimeMillis() < 60_000L) {
            return refreshAccessToken(profileId, refreshToken, fallbackToken = token)
        }
        return token
    }

    private suspend fun refreshAccessToken(
        profileId: String,
        refreshToken: String,
        fallbackToken: String
    ): String? = refreshMutex.withLock {
        val prefs = context.simklDataStore.data.first()
        val currentToken = prefs[accessTokenKey(profileId)]?.takeIf { it.isNotBlank() } ?: return@withLock null
        val currentExpiresAt = prefs[expiresAtKey(profileId)]?.toLongOrNull() ?: 0L
        if (currentExpiresAt - System.currentTimeMillis() >= 60_000L) {
            return@withLock currentToken
        }
        val id = clientId.takeIf { it.isNotBlank() } ?: return@withLock fallbackToken
        val res = runCatching {
            simklApi.refreshOAuth2Token(
                clientId = id,
                grantType = "refresh_token",
                refreshToken = refreshToken
            )
        }.getOrNull()
        val body = res?.body()
        if (res?.isSuccessful == true && !body?.accessToken.isNullOrBlank()) {
            val newExpiresAt = System.currentTimeMillis() + ((body!!.expiresIn ?: 604_800L) * 1000L)
            context.simklDataStore.edit { editPrefs ->
                editPrefs[accessTokenKey(profileId)] = body.accessToken!!
                if (!body.refreshToken.isNullOrBlank()) {
                    editPrefs[refreshTokenKey(profileId)] = body.refreshToken
                }
                editPrefs[expiresAtKey(profileId)] = newExpiresAt.toString()
            }
            return@withLock body.accessToken
        }
        if (res?.code() == 400 || res?.code() == 401) {
            return@withLock null
        }
        return@withLock fallbackToken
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
        val prefs = context.simklDataStore.data.first()
        return !prefs[accessTokenKey(profileId)].isNullOrBlank()
    }

    fun cacheIdentity(token: String, profileId: String = profileManager.getProfileIdSync()): String =
        "$profileId:${token.hashCode()}"

    fun cancelPinAuth() {
        activeSession = null
    }

    suspend fun startPinAuth(): SimklPinResponse {
        val id = clientId
        if (id.isBlank()) {
            throw IllegalStateException("SIMKL_CLIENT_ID is not configured.")
        }
        cancelPinAuth()
        val profileId = profileManager.getProfileIdSync()

        val verifierBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val verifier = base64UrlNoPadding(verifierBytes)
        val challengeBytes = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = base64UrlNoPadding(challengeBytes)

        val device = simklApi.requestDeviceCode(
            clientId = id,
            scope = OAUTH2_SCOPE,
            codeChallenge = challenge,
            codeChallengeMethod = "S256"
        )
        val interval = device.interval.coerceAtLeast(5)
        activeSession = DeviceSession(
            deviceCode = device.deviceCode,
            userCode = device.userCode,
            verifier = verifier,
            profileId = profileId,
            intervalSec = interval,
            nextPollAtMs = System.currentTimeMillis() + interval * 1000L
        )
        return SimklPinResponse(
            userCode = device.userCode,
            verificationUrl = device.verificationUri,
            expiresIn = device.expiresIn,
            interval = interval,
            deviceCode = device.deviceCode
        )
    }

    suspend fun pollPinAuth(userCode: String, profileId: String = profileManager.getProfileIdSync()): Boolean {
        val id = clientId
        if (id.isBlank()) {
            throw IllegalStateException("SIMKL_CLIENT_ID is not configured.")
        }
        val session = activeSession
            ?: throw SimklPinExpiredException("Simkl sign-in session was cancelled")
        if (session.userCode != userCode || session.profileId != profileId) {
            throw SimklPinExpiredException("Simkl sign-in session expired")
        }
        if (System.currentTimeMillis() < session.nextPollAtMs) {
            return false
        }
        session.nextPollAtMs = System.currentTimeMillis() + session.intervalSec * 1000L

        val response = simklApi.pollOAuth2Token(
            clientId = id,
            grantType = DEVICE_GRANT_TYPE,
            deviceCode = session.deviceCode,
            codeVerifier = session.verifier
        )
        if (response.isSuccessful) {
            val body = response.body()
            val token = body?.accessToken?.takeIf { it.isNotBlank() }
                ?: throw SimklPinExpiredException("Simkl returned an empty token")
            val expiresAtMs = System.currentTimeMillis() + ((body.expiresIn ?: 604_800L) * 1000L)
            context.simklDataStore.edit { prefs ->
                prefs[accessTokenKey(profileId)] = token
                if (!body.refreshToken.isNullOrBlank()) {
                    prefs[refreshTokenKey(profileId)] = body.refreshToken
                }
                prefs[expiresAtKey(profileId)] = expiresAtMs.toString()
            }
            cancelPinAuth()
            val username = fetchUsername(token)
            if (!username.isNullOrBlank()) {
                context.simklDataStore.edit { prefs ->
                    prefs[usernameKey(profileId)] = username
                }
            }
            return true
        }

        val errorRaw = runCatching { response.errorBody()?.string().orEmpty() }.getOrDefault("")
        val errorCode = parseErrorCode(errorRaw)
        return when (errorCode) {
            "authorization_pending" -> false
            "slow_down" -> {
                session.intervalSec += 5
                session.nextPollAtMs = System.currentTimeMillis() + session.intervalSec * 1000L
                false
            }
            else -> {
                cancelPinAuth()
                val detail = parseErrorMessage(errorRaw) ?: errorCode ?: "HTTP ${response.code()}"
                throw SimklPinExpiredException("Simkl authorization failed ($detail)")
            }
        }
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
        cancelPinAuth()
        val prefs = context.simklDataStore.data.first()
        val refreshToken = prefs[refreshTokenKey(profileId)]?.takeIf { it.isNotBlank() }
        context.simklDataStore.edit { editPrefs ->
            editPrefs.remove(accessTokenKey(profileId))
            editPrefs.remove(refreshTokenKey(profileId))
            editPrefs.remove(expiresAtKey(profileId))
            editPrefs.remove(usernameKey(profileId))
            editPrefs.remove(lastSyncKey(profileId))
        }
        val id = clientId.takeIf { it.isNotBlank() }
        if (refreshToken != null && id != null) {
            runCatching { simklApi.revokeOAuth2Token(id, refreshToken) }
        }
    }

    private fun parseErrorCode(json: String): String? = runCatching {
        if (json.isBlank()) return@runCatching null
        gson.fromJson(json, JsonObject::class.java)?.get("error")?.asString?.lowercase()
    }.getOrNull()

    private fun parseErrorMessage(json: String): String? = runCatching {
        if (json.isBlank()) return@runCatching null
        val obj = gson.fromJson(json, JsonObject::class.java) ?: return@runCatching null
        obj.get("error_description")?.asString ?: obj.get("message")?.asString
    }.getOrNull()

    private val gson = Gson()

    private fun base64UrlNoPadding(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    companion object {
        private const val OAUTH2_SCOPE = "media:read media:write"
        private const val DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
    }
}

package com.arflix.tv.data.repository

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.arflix.tv.MainActivity
import com.arflix.tv.R
import com.arflix.tv.data.model.CalendarRelease
import com.arflix.tv.data.model.CalendarReleaseKind
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.util.settingsDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local release reminder scheduler backed by DataStore (followed title keys)
 * and Android's AlarmManager (no exact-alarm permission required).
 */
@Singleton
class CalendarReminderRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileManager: ProfileManager
) {
    private val channelId = CHANNEL_ID

    private fun followedKey(profileId: String) =
        stringSetPreferencesKey("profile_${profileId}_calendar_reminders_v1")

    fun titleKey(mediaType: MediaType, mediaId: Int): String = "${mediaType.name}:$mediaId"

    suspend fun observeFollowedKeys(): Flow<Set<String>> {
        val profileId = profileManager.getProfileIdSync().ifBlank { "default" }
        return context.settingsDataStore.data.map { prefs -> prefs[followedKey(profileId)].orEmpty() }
    }

    suspend fun getFollowedKeys(): Set<String> {
        val profileId = profileManager.getProfileIdSync().ifBlank { "default" }
        return context.settingsDataStore.data.first()[followedKey(profileId)].orEmpty()
    }

    suspend fun toggleFollow(
        mediaType: MediaType,
        mediaId: Int,
        title: String,
        upcomingReleases: List<CalendarRelease>
    ): Boolean {
        val profileId = profileManager.getProfileIdSync().ifBlank { "default" }
        val key = titleKey(mediaType, mediaId)
        var nowFollowed = false
        context.settingsDataStore.edit { prefs ->
            val current = prefs[followedKey(profileId)].orEmpty().toMutableSet()
            if (key in current) {
                current.remove(key)
                nowFollowed = false
            } else {
                current.add(key)
                nowFollowed = true
            }
            prefs[followedKey(profileId)] = current
        }
        val matching = upcomingReleases.filter { it.media.mediaType == mediaType && it.media.id == mediaId }
        if (nowFollowed) {
            ensureChannel(context)
            scheduleReleases(matching)
        } else {
            cancelReleases(mediaType, mediaId, matching)
        }
        return nowFollowed
    }

    fun scheduleReleases(releases: List<CalendarRelease>) {
        if (releases.isEmpty()) return
        ensureChannel(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val nowMs = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        releases
            .groupBy { it.date }
            .values
            .forEach { dayReleases ->
                val lead = dayReleases.first()
                val triggerAtMs = lead.date
                    .atTime(9, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
                if (triggerAtMs <= nowMs) return@forEach
                val requestCode = reminderRequestCode(lead.media.mediaType, lead.media.id, lead.date.toEpochDay())
                val body = if (lead.kind == CalendarReleaseKind.EPISODE) {
                    if (dayReleases.size > 1) {
                        "S${lead.seasonNumber} · ${dayReleases.size} new episodes out today"
                    } else {
                        buildString {
                            append("S${lead.seasonNumber} E${lead.episodeNumber}")
                            lead.episodeTitle?.let { append(" — $it") }
                            append(" is out today")
                        }
                    }
                } else {
                    "Releases today"
                }
                val intent = Intent(context, CalendarReminderReceiver::class.java).apply {
                    putExtra(EXTRA_TITLE, lead.media.title)
                    putExtra(EXTRA_BODY, body)
                    putExtra(EXTRA_NOTIF_ID, requestCode)
                }
                val pending = PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                runCatching {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
                }
            }
    }

    private fun cancelReleases(
        mediaType: MediaType,
        mediaId: Int,
        releases: List<CalendarRelease>
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        releases.map { it.date }.distinct().forEach { date ->
            val requestCode = reminderRequestCode(mediaType, mediaId, date.toEpochDay())
            val intent = Intent(context, CalendarReminderReceiver::class.java)
            val pending = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pending != null) {
                alarmManager.cancel(pending)
                pending.cancel()
            }
        }
    }

    private fun reminderRequestCode(mediaType: MediaType, mediaId: Int, epochDay: Long): Int =
        ("${mediaType.name}:$mediaId:$epochDay").hashCode()

    companion object {
        const val CHANNEL_ID = "muvio_release_reminders"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_BODY = "extra_body"
        const val EXTRA_NOTIF_ID = "extra_notif_id"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "Release Reminders",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "Notifications when followed shows and movies release."
                    }
                    nm.createNotificationChannel(channel)
                }
            }
        }
    }
}

class CalendarReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(CalendarReminderRepository.EXTRA_TITLE) ?: return
        val body = intent.getStringExtra(CalendarReminderRepository.EXTRA_BODY) ?: "New release today"
        val notifId = intent.getIntExtra(CalendarReminderRepository.EXTRA_NOTIF_ID, title.hashCode())
        CalendarReminderRepository.ensureChannel(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CalendarReminderRepository.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }
    }
}

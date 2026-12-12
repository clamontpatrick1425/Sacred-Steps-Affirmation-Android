package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.util.SacredCalendar
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "sacred_steps_prefs")

data class StoredPreferences(
    val isPremiumUnlocked: Boolean = false,
    val userEmail: String = "",
    val userName: String = "",
    val currentDay: Int = SacredCalendar.today().dayOfYear365,
    val notificationsEnabled: Boolean = false,
    val reminderHour: Int = 8,
    val reminderMinute: Int = 0,
    val darkModeOverride: Boolean? = null,
    val lastHeartMood: String = "",
    val lastOpenedEpochDay: Long = 0L,
    val isReturningAfterGap: Boolean = false,
    val pendingWebhookSync: Boolean = false,
    val bookmarkedDays: Set<Int> = emptySet(),
    val trustedContactName: String = "",
    val trustedContactPhone: String = "",
    val listenedPodcastIds: Set<String> = emptySet(),
    val lastPodcastTrackId: String = "",
    val lastPodcastTurnIndex: Int = 0,
    val lastCloudSyncAtMillis: Long = 0L
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val IS_PREMIUM_UNLOCKED = booleanPreferencesKey("is_premium_unlocked")
        val USER_EMAIL = stringPreferencesKey("user_email")
        val USER_NAME = stringPreferencesKey("user_name")
        val CURRENT_DAY = intPreferencesKey("current_day")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val REMINDER_HOUR = intPreferencesKey("reminder_hour")
        val REMINDER_MINUTE = intPreferencesKey("reminder_minute")
        val DARK_MODE_OVERRIDE = stringPreferencesKey("dark_mode_override")
        val LAST_HEART_MOOD = stringPreferencesKey("last_heart_mood")
        val LAST_OPENED_EPOCH_DAY = longPreferencesKey("last_opened_epoch_day")
        val RETURNING_AFTER_GAP = booleanPreferencesKey("returning_after_gap")
        val PENDING_WEBHOOK_SYNC = booleanPreferencesKey("pending_webhook_sync")
        val BOOKMARKED_DAYS = stringSetPreferencesKey("bookmarked_days")
        val TRUSTED_CONTACT_NAME = stringPreferencesKey("trusted_contact_name")
        val TRUSTED_CONTACT_PHONE = stringPreferencesKey("trusted_contact_phone")
        val LISTENED_PODCAST_IDS = stringSetPreferencesKey("listened_podcast_ids")
        val LAST_PODCAST_TRACK_ID = stringPreferencesKey("last_podcast_track_id")
        val LAST_PODCAST_TURN_INDEX = intPreferencesKey("last_podcast_turn_index")
        val LAST_CLOUD_SYNC_AT = longPreferencesKey("last_cloud_sync_at")
    }

    val preferencesFlow: Flow<StoredPreferences> = context.dataStore.data.map { prefs ->
        val darkOverride = when (prefs[Keys.DARK_MODE_OVERRIDE]) {
            "dark" -> true
            "light" -> false
            else -> null
        }
        val bookmarks = prefs[Keys.BOOKMARKED_DAYS]
            ?.mapNotNull { it.toIntOrNull() }
            ?.filter { it in 1..365 }
            ?.toSet()
            ?: emptySet()
        StoredPreferences(
            isPremiumUnlocked = prefs[Keys.IS_PREMIUM_UNLOCKED] ?: false,
            userEmail = prefs[Keys.USER_EMAIL] ?: "",
            userName = prefs[Keys.USER_NAME] ?: "",
            currentDay = (prefs[Keys.CURRENT_DAY] ?: SacredCalendar.today().dayOfYear365).coerceIn(1, 365),
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: false,
            reminderHour = prefs[Keys.REMINDER_HOUR] ?: 8,
            reminderMinute = prefs[Keys.REMINDER_MINUTE] ?: 0,
            darkModeOverride = darkOverride,
            lastHeartMood = prefs[Keys.LAST_HEART_MOOD] ?: "",
            lastOpenedEpochDay = prefs[Keys.LAST_OPENED_EPOCH_DAY] ?: 0L,
            isReturningAfterGap = prefs[Keys.RETURNING_AFTER_GAP] ?: false,
            pendingWebhookSync = prefs[Keys.PENDING_WEBHOOK_SYNC] ?: false,
            bookmarkedDays = bookmarks,
            trustedContactName = prefs[Keys.TRUSTED_CONTACT_NAME] ?: "",
            trustedContactPhone = prefs[Keys.TRUSTED_CONTACT_PHONE] ?: "",
            listenedPodcastIds = prefs[Keys.LISTENED_PODCAST_IDS] ?: emptySet(),
            lastPodcastTrackId = prefs[Keys.LAST_PODCAST_TRACK_ID] ?: "",
            lastPodcastTurnIndex = (prefs[Keys.LAST_PODCAST_TURN_INDEX] ?: 0).coerceAtLeast(0),
            lastCloudSyncAtMillis = prefs[Keys.LAST_CLOUD_SYNC_AT] ?: 0L
        )
    }

    suspend fun recordAppOpen() {
        val todayEpochDay = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())
        val todayCalendarDay = SacredCalendar.today().dayOfYear365
        context.dataStore.edit { prefs ->
            val previous = prefs[Keys.LAST_OPENED_EPOCH_DAY] ?: 0L
            val returningAfterGap = previous > 0L && (todayEpochDay - previous) > 1L
            prefs[Keys.RETURNING_AFTER_GAP] = returningAfterGap
            prefs[Keys.LAST_OPENED_EPOCH_DAY] = todayEpochDay
            prefs[Keys.CURRENT_DAY] = todayCalendarDay
        }
    }

    suspend fun setCurrentDay(dayNumber: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CURRENT_DAY] = dayNumber.coerceIn(1, 365)
        }
    }

    suspend fun unlockPremium(email: String, firstName: String, webhookSynced: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.IS_PREMIUM_UNLOCKED] = true
            prefs[Keys.USER_EMAIL] = email.trim()
            prefs[Keys.USER_NAME] = firstName.trim()
            prefs[Keys.PENDING_WEBHOOK_SYNC] = !webhookSynced
        }
    }

    suspend fun setHeartMood(moodLabel: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAST_HEART_MOOD] = moodLabel
        }
    }

    suspend fun setNotificationSettings(enabled: Boolean, hour: Int, minute: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.NOTIFICATIONS_ENABLED] = enabled
            prefs[Keys.REMINDER_HOUR] = hour.coerceIn(0, 23)
            prefs[Keys.REMINDER_MINUTE] = minute.coerceIn(0, 59)
        }
    }

    suspend fun setDarkModeOverride(override: Boolean?) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DARK_MODE_OVERRIDE] = when (override) {
                true -> "dark"
                false -> "light"
                null -> "system"
            }
        }
    }

    suspend fun toggleBookmark(dayNumber: Int): Boolean {
        val clamped = dayNumber.coerceIn(1, 365).toString()
        var nowBookmarked = false
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.BOOKMARKED_DAYS]?.toMutableSet() ?: mutableSetOf()
            if (current.contains(clamped)) {
                current.remove(clamped)
                nowBookmarked = false
            } else {
                current.add(clamped)
                nowBookmarked = true
            }
            prefs[Keys.BOOKMARKED_DAYS] = current
        }
        return nowBookmarked
    }

    suspend fun mergeBookmarkedDays(days: Set<Int>) {
        if (days.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.BOOKMARKED_DAYS]?.toMutableSet() ?: mutableSetOf()
            days.filter { it in 1..365 }.forEach { current.add(it.toString()) }
            prefs[Keys.BOOKMARKED_DAYS] = current
        }
    }

    suspend fun setTrustedContact(name: String, phone: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TRUSTED_CONTACT_NAME] = name.trim().take(60)
            prefs[Keys.TRUSTED_CONTACT_PHONE] = phone.trim().take(30)
        }
    }

    suspend fun markPodcastListened(trackId: String) {
        val cleaned = trackId.trim()
        if (cleaned.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.LISTENED_PODCAST_IDS]?.toMutableSet() ?: mutableSetOf()
            current.add(cleaned)
            prefs[Keys.LISTENED_PODCAST_IDS] = current
        }
    }

    suspend fun mergeListenedPodcastIds(trackIds: Set<String>) {
        if (trackIds.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.LISTENED_PODCAST_IDS]?.toMutableSet() ?: mutableSetOf()
            trackIds.filter { it.isNotBlank() }.forEach { current.add(it.trim()) }
            prefs[Keys.LISTENED_PODCAST_IDS] = current
        }
    }

    suspend fun saveLastPodcastPlayback(trackId: String, turnIndex: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAST_PODCAST_TRACK_ID] = trackId.trim()
            prefs[Keys.LAST_PODCAST_TURN_INDEX] = turnIndex.coerceAtLeast(0)
        }
    }

    suspend fun setLastCloudSyncAt(timestampMillis: Long) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAST_CLOUD_SYNC_AT] = timestampMillis
        }
    }
}

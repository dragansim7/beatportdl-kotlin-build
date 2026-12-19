package com.example.data.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AppSettings
import com.example.data.model.AudioQuality
import com.example.data.model.DownloadRecord
import com.example.data.network.BeatportUrlParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.userPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "beatportdl_preferences"
)

class UserPreferencesRepository(context: Context) {

    private val dataStore = context.applicationContext.userPrefsDataStore
    private val json = Json { ignoreUnknownKeys = true }

    val settingsFlow: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
            AppSettings(
                defaultQuality = AudioQuality.fromApiValue(prefs[KEY_DEFAULT_QUALITY]),
                downloadSubfolder = BeatportUrlParser.sanitizeSubfolder(
                    prefs[KEY_DOWNLOAD_SUBFOLDER] ?: AppSettings.DEFAULT_DOWNLOAD_SUBFOLDER
                ),
                showNotifications = prefs[KEY_SHOW_NOTIFICATIONS] ?: true,
            )
        }

    val historyFlow: Flow<List<DownloadRecord>> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
            val raw = prefs[KEY_DOWNLOAD_HISTORY] ?: return@map emptyList()
            runCatching { json.decodeFromString<List<DownloadRecord>>(raw) }.getOrDefault(emptyList())
        }

    suspend fun setDefaultQuality(quality: AudioQuality) {
        dataStore.edit { prefs ->
            prefs[KEY_DEFAULT_QUALITY] = quality.apiValue
        }
    }

    suspend fun setDownloadSubfolder(rawFolder: String): String {
        val sanitized = BeatportUrlParser.sanitizeSubfolder(rawFolder)
        dataStore.edit { prefs ->
            prefs[KEY_DOWNLOAD_SUBFOLDER] = sanitized
        }
        return sanitized
    }

    suspend fun setShowNotifications(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_SHOW_NOTIFICATIONS] = enabled
        }
    }

    suspend fun addDownloadRecord(record: DownloadRecord) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_DOWNLOAD_HISTORY]
                ?.let { runCatching { json.decodeFromString<List<DownloadRecord>>(it) }.getOrNull() }
                .orEmpty()
            val updated = (listOf(record) + current.filterNot { it.id == record.id }).take(MAX_HISTORY_ITEMS)
            prefs[KEY_DOWNLOAD_HISTORY] = json.encodeToString(updated)
        }
    }

    suspend fun clearHistory() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_DOWNLOAD_HISTORY)
        }
    }

    private companion object {
        val KEY_DEFAULT_QUALITY = stringPreferencesKey("default_quality")
        val KEY_DOWNLOAD_SUBFOLDER = stringPreferencesKey("download_subfolder")
        val KEY_SHOW_NOTIFICATIONS = booleanPreferencesKey("show_notifications")
        val KEY_DOWNLOAD_HISTORY = stringPreferencesKey("download_history_json")
        const val MAX_HISTORY_ITEMS = 25
    }
}

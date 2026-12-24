package com.xcgcode.pptv.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.ppTvDataStore by preferencesDataStore(name = "pp_tv_prefs")

class PreferencesStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private val KEY_FAVORITES = stringSetPreferencesKey("favorite_channel_ids")
        private val KEY_LAST_CHANNEL_ID = stringPreferencesKey("last_channel_id")
        private val KEY_LAST_GROUP_ID = stringPreferencesKey("last_group_id")
        private val KEY_CUSTOM_SOURCE_URL = stringPreferencesKey("custom_source_url")
        private val KEY_ASPECT_MODE = stringPreferencesKey("aspect_mode")
        private val KEY_PREFERRED_SOURCES = stringPreferencesKey("preferred_source_map")
        private val KEY_DRAMA_CROP_CLEAN = booleanPreferencesKey("drama_crop_clean")
        private val KEY_DRAMA_CROP_LEVEL = stringPreferencesKey("drama_crop_level")
        private val KEY_DEBUG_MODE = booleanPreferencesKey("debug_mode")
    }

    val favoriteIdsFlow: Flow<Set<String>> = context.ppTvDataStore.data.map { prefs ->
        prefs[KEY_FAVORITES] ?: emptySet()
    }

    val aspectModeFlow: Flow<AspectMode> = context.ppTvDataStore.data.map { prefs ->
        runCatching { AspectMode.valueOf(prefs[KEY_ASPECT_MODE] ?: AspectMode.FIT.name) }
            .getOrDefault(AspectMode.FIT)
    }

    val dramaCropLevelFlow: Flow<DramaCropLevel> = context.ppTvDataStore.data.map { prefs ->
        val savedLevel = prefs[KEY_DRAMA_CROP_LEVEL]
        if (savedLevel != null) {
            runCatching { DramaCropLevel.valueOf(savedLevel) }.getOrDefault(DramaCropLevel.STANDARD)
        } else {
            val legacyEnabled = prefs[KEY_DRAMA_CROP_CLEAN] ?: true
            if (legacyEnabled) DramaCropLevel.STANDARD else DramaCropLevel.OFF
        }
    }

    val customSourceUrlFlow: Flow<String> = context.ppTvDataStore.data.map { prefs ->
        prefs[KEY_CUSTOM_SOURCE_URL] ?: ""
    }

    val debugModeFlow: Flow<Boolean> = context.ppTvDataStore.data.map { prefs ->
        prefs[KEY_DEBUG_MODE] ?: false
    }

    suspend fun toggleFavorite(channelId: String): Boolean {
        var added = false
        context.ppTvDataStore.edit { prefs ->
            val current = prefs[KEY_FAVORITES]?.toMutableSet() ?: mutableSetOf()
            if (current.contains(channelId)) {
                current.remove(channelId)
                added = false
            } else {
                current.add(channelId)
                added = true
            }
            prefs[KEY_FAVORITES] = current
        }
        return added
    }

    suspend fun saveLastPlayed(channelId: String, groupId: String) {
        context.ppTvDataStore.edit { prefs ->
            prefs[KEY_LAST_CHANNEL_ID] = channelId
            prefs[KEY_LAST_GROUP_ID] = groupId
        }
    }

    suspend fun getLastPlayed(): Pair<String?, String?> {
        val prefs = context.ppTvDataStore.data.first()
        return prefs[KEY_LAST_CHANNEL_ID] to prefs[KEY_LAST_GROUP_ID]
    }

    suspend fun setAspectMode(mode: AspectMode) {
        context.ppTvDataStore.edit { prefs ->
            prefs[KEY_ASPECT_MODE] = mode.name
        }
    }

    suspend fun setDramaCropLevel(level: DramaCropLevel) {
        context.ppTvDataStore.edit { prefs ->
            prefs[KEY_DRAMA_CROP_LEVEL] = level.name
        }
    }

    suspend fun setDebugMode(enabled: Boolean) {
        context.ppTvDataStore.edit { prefs ->
            prefs[KEY_DEBUG_MODE] = enabled
        }
    }

    suspend fun setCustomSourceUrl(url: String) {
        context.ppTvDataStore.edit { prefs ->
            prefs[KEY_CUSTOM_SOURCE_URL] = url.trim()
        }
    }

    suspend fun getCustomSourceUrl(): String {
        return context.ppTvDataStore.data.first()[KEY_CUSTOM_SOURCE_URL].orEmpty()
    }

    suspend fun savePreferredSourceUrl(bucketKey: String, sourceUrl: String) {
        context.ppTvDataStore.edit { prefs ->
            val map = decodeMap(prefs[KEY_PREFERRED_SOURCES]).toMutableMap()
            map[bucketKey] = sourceUrl
            prefs[KEY_PREFERRED_SOURCES] = json.encodeToString(map)
        }
    }

    suspend fun getPreferredSourceUrl(bucketKey: String): String? {
        val raw = context.ppTvDataStore.data.first()[KEY_PREFERRED_SOURCES]
        return decodeMap(raw)[bucketKey]
    }

    suspend fun clearPreferredSources() {
        context.ppTvDataStore.edit { prefs ->
            prefs.remove(KEY_PREFERRED_SOURCES)
        }
    }

    private fun decodeMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrDefault(emptyMap())
    }
}

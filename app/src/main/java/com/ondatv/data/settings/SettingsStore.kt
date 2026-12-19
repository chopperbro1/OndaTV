package com.ondatv.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ondatv.data.model.Playlist
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.atomic.AtomicBoolean

/** The viewer's own API credentials for the metadata services. */
data class MetadataKeys(
    /** TMDB v3 API key, used for movies. */
    val tmdb: String = "",
    /** TheTVDB v4 subscriber key, used for series. */
    val tvdb: String = "",
) {
    val hasTmdb: Boolean get() = tmdb.isNotBlank()
    val hasTvdb: Boolean get() = tvdb.isNotBlank()
    val hasAny: Boolean get() = hasTmdb || hasTvdb
}

/**
 * What the catalogue should show, language-wise.
 *
 * [preferredLanguage] is an ISO 639-1 code, or null for every language.
 * [includeUntagged] decides what happens to rows the provider never tagged:
 * excluded when false — the strict reading of "only French" — and included
 * alongside the tagged ones when true, for providers whose tagging is sparse
 * enough that a strict filter would empty the screen.
 */
data class LanguageFilter(
    val preferredLanguage: String? = null,
    val includeUntagged: Boolean = false,
)

/**
 * How the Live TV tab presents channels: the time-grid guide, or the card
 * grid it replaces. Persisted because it is a viewing preference, not
 * catalogue state — and because a provider with no usable EPG is one tap
 * away from the cards either way.
 */
enum class LiveViewMode { GUIDE, CARDS }

/**
 * The playlist to open: the stored choice while it still exists, else the
 * first of [playlists] (in id order), else null, meaning onboarding.
 *
 * The fallback covers installs from before the choice was stored, and a stored
 * id whose playlist is gone.
 */
internal fun resolveActivePlaylist(storedId: Long?, playlists: List<Playlist>): Playlist? =
    playlists.firstOrNull { it.id == storedId } ?: playlists.firstOrNull()

/**
 * The id to store once [deletedId] is gone and [remaining] (in id order) is
 * left. Deleting any other playlist leaves the viewer's choice alone.
 */
internal fun activeIdAfterDelete(storedId: Long?, deletedId: Long, remaining: List<Playlist>): Long? =
    if (storedId == deletedId) remaining.firstOrNull()?.id else storedId

/**
 * A corrupt settings file (a power cut mid-write on a TV box) is replaced with
 * empty settings rather than throwing on every read, which would leave the
 * app unable to start until its data was cleared.
 */
private val Context.preferences: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * The live switch behind the dialogue-boost setting; see
 * `DialogueBoostProcessor` for what it does to the audio.
 *
 * It is read on the audio thread, once per buffer, so it is a plain atomic
 * rather than a flow: the audio thread can neither suspend nor collect. It
 * lives beside the setting rather than on the processor so the data layer
 * never imports the UI layer — [SettingsStore] writes it, the processor reads
 * it, and a player start seeds it from the stored value.
 */
object DialogueBoostFlag {
    val enabled = AtomicBoolean(false)
}

/**
 * App preferences that are not part of a playlist.
 *
 * Currently just the metadata API keys. These are the viewer's own credentials
 * for services they signed up to themselves — the app ships no keys of its
 * own, both because embedding one in a public repository hands it to everyone
 * who clones it, and because TMDB and TVDB licence a key to the person who
 * requested it, not to whoever redistributes the binary.
 *
 * Stored in DataStore rather than the Room database because a key is a setting
 * rather than catalogue content, and so it survives the destructive migration
 * fallback that the catalogue tables rely on.
 */
class SettingsStore(context: Context) {
    private val store = context.applicationContext.preferences

    val keys: Flow<MetadataKeys> = store.data.map { prefs ->
        MetadataKeys(
            tmdb = prefs[TMDB_KEY].orEmpty(),
            tvdb = prefs[TVDB_KEY].orEmpty(),
        )
    }

    suspend fun current(): MetadataKeys = keys.first()

    suspend fun setTmdbKey(value: String) {
        store.edit { it[TMDB_KEY] = value.trim() }
    }

    suspend fun setTvdbKey(value: String) {
        store.edit { it[TVDB_KEY] = value.trim() }
    }

    /**
     * How the player maps a stream's pixels onto the screen.
     *
     * `square` is the default because IPTV panels routinely ship scope
     * (2.39:1) content pre-squashed into a 16:9 frame with a compensating
     * sample aspect ratio — 3840x1608 at SAR 0.744 is the shape this provider's
     * whole 4K catalogue arrives in. Honouring that SAR fills the screen and
     * hides the bars; reading the pixels as square puts the bars back. The
     * other two values exist for the panels that do the opposite: `stream`
     * keeps the declared geometry, and `fill` crops to full screen.
     */
    suspend fun currentVideoAspect(): String =
        store.data.map { prefs -> prefs[VIDEO_ASPECT] ?: "square" }.first()

    suspend fun setVideoAspect(value: String) {
        store.edit { it[VIDEO_ASPECT] = value }
    }

    /** The language filter, as a stream so Browse reacts to changes live. */
    val languageFilter: Flow<LanguageFilter> = store.data.map { prefs ->
        LanguageFilter(
            preferredLanguage = prefs[PREFERRED_LANGUAGE]?.ifBlank { null },
            includeUntagged = prefs[INCLUDE_UNTAGGED] ?: false,
        )
    }

    suspend fun currentLanguageFilter(): LanguageFilter = languageFilter.first()

    suspend fun setPreferredLanguage(code: String?) {
        store.edit { it[PREFERRED_LANGUAGE] = code.orEmpty() }
    }

    suspend fun setIncludeUntagged(value: Boolean) {
        store.edit { it[INCLUDE_UNTAGGED] = value }
    }

    /** Live TV presentation, as a stream so Browse reacts to changes live. */
    val liveViewMode: Flow<LiveViewMode> = store.data.map { prefs ->
        if (prefs[LIVE_VIEW_MODE] == LiveViewMode.CARDS.name) LiveViewMode.CARDS else LiveViewMode.GUIDE
    }

    suspend fun setLiveViewMode(mode: LiveViewMode) {
        store.edit { it[LIVE_VIEW_MODE] = mode.name }
    }

    /**
     * Whether programme times read as 24-hour (`HH:mm`) rather than 12-hour
     * with AM/PM, as a stream so the guide reacts to changes live. Defaults to
     * true, which is how they were always shown before there was a choice.
     */
    val guideClock24Hour: Flow<Boolean> = store.data.map { prefs -> prefs[GUIDE_CLOCK_24_HOUR] ?: true }

    suspend fun currentGuideClock24Hour(): Boolean = guideClock24Hour.first()

    suspend fun setGuideClock24Hour(value: Boolean) {
        store.edit { it[GUIDE_CLOCK_24_HOUR] = value }
    }

    /**
     * Whether dialogue boost is on; see `DialogueBoostProcessor`. Defaults to
     * false: it changes how every title sounds, so it is the viewer's call to
     * make, not the app's.
     */
    val dialogueBoost: Flow<Boolean> = store.data.map { prefs -> prefs[DIALOGUE_BOOST] ?: false }

    suspend fun currentDialogueBoost(): Boolean = dialogueBoost.first()

    /**
     * Persists the choice and hands it straight to the processor, so a player
     * that is already running follows without a restart. Straight to it rather
     * than through [dialogueBoost] because the processor runs on the audio
     * thread and reads a plain atomic flag, not a coroutine flow.
     */
    suspend fun setDialogueBoost(value: Boolean) {
        store.edit { it[DIALOGUE_BOOST] = value }
        DialogueBoostFlag.enabled.set(value)
    }

    /**
     * The playlist the app opens on, or null when none was ever chosen. It may
     * name a playlist that no longer exists: read it through
     * [resolveActivePlaylist].
     */
    val activePlaylistId: Flow<Long?> = store.data.map { prefs -> prefs[ACTIVE_PLAYLIST_ID] }

    suspend fun currentActivePlaylistId(): Long? = activePlaylistId.first()

    suspend fun setActivePlaylistId(id: Long?) {
        store.edit { if (id == null) it.remove(ACTIVE_PLAYLIST_ID) else it[ACTIVE_PLAYLIST_ID] = id }
    }

    private companion object {
        val TMDB_KEY = stringPreferencesKey("tmdb_api_key")
        val TVDB_KEY = stringPreferencesKey("tvdb_api_key")
        val VIDEO_ASPECT = stringPreferencesKey("video_aspect_mode")
        val PREFERRED_LANGUAGE = stringPreferencesKey("preferred_language")
        val INCLUDE_UNTAGGED = booleanPreferencesKey("include_untagged")
        val LIVE_VIEW_MODE = stringPreferencesKey("live_view_mode")
        val GUIDE_CLOCK_24_HOUR = booleanPreferencesKey("guide_clock_24_hour")
        val ACTIVE_PLAYLIST_ID = longPreferencesKey("active_playlist_id")
        val DIALOGUE_BOOST = booleanPreferencesKey("dialogue_boost")
    }
}

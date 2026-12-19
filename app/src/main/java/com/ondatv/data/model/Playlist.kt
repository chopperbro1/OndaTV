package com.ondatv.data.model

/**
 * How a playlist's catalogue is fetched.
 *
 * This app supports the two backends that account for
 * almost all real-world use. The enum is stored in Room by name, so new cases
 * may be appended but existing names must not be renamed.
 */
enum class PlaylistKind {
    /** Xtream Codes `player_api.php` panel. */
    XTREAM,

    /** A single M3U / M3U8 URL in the extended IPTV dialect. */
    M3U,
}

/**
 * A configured source of content.
 *
 * For [PlaylistKind.XTREAM] the triple of [serverUrl], [username] and
 * [password] drives both the catalogue API and the per-stream play URLs. For
 * [PlaylistKind.M3U] only [m3uUrl] is used and the credential fields stay
 * blank.
 */
data class Playlist(
    val id: Long = 0,
    val name: String,
    val kind: PlaylistKind,
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val m3uUrl: String = "",
    /**
     * XMLTV guide URL. For Xtream this is derived from the panel
     * (`xmltv.php`) unless the user overrode it; for M3U it comes from the
     * playlist header's `url-tvg` / `x-tvg-url` attribute, again unless
     * overridden.
     */
    val epgUrl: String = "",
    val lastSyncedAt: Long? = null,
    /**
     * Ordered fallback addresses tried after the primary ([serverUrl] for
     * Xtream, [m3uUrl] for M3U) when it is unreachable. The first one that
     * syncs wins and becomes the active address; see `SyncManager.sync`.
     */
    val backupUrls: List<String> = emptyList(),
) {
    val isXtream: Boolean get() = kind == PlaylistKind.XTREAM

    /**
     * The server URL with any trailing slash removed.
     *
     * Every Xtream URL this app builds appends a `/`-prefixed path, so a
     * user-entered `http://host:8080/` would otherwise produce `//player_api.php`
     * — which some panels answer with a 404.
     */
    val normalizedServerUrl: String get() = serverUrl.trimEnd('/')
}

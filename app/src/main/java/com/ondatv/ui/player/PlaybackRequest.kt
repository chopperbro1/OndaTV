package com.ondatv.ui.player

import com.ondatv.data.model.ContentKind

/**
 * Everything the player needs to start.
 *
 * Passed through an in-memory handoff rather than as navigation arguments
 * because a stream URL carries credentials and query strings that would have
 * to be double-encoded into a route, where they would also end up in the back
 * stack and in logs.
 */
data class PlaybackRequest(
    val url: String,
    val title: String,
    val subtitle: String? = null,
    val mediaKey: String,
    val playlistId: Long,
    val kind: ContentKind,
    val posterUrl: String? = null,
    /** Where to resume from; 0 starts at the beginning. */
    val startPositionMs: Long = 0,
    /**
     * Channels in the same category, for up/down channel surfing. Empty for
     * on-demand playback.
     */
    val siblingStreamIds: List<Int> = emptyList(),
) {
    val isLive: Boolean get() = kind == ContentKind.LIVE
}

/**
 * Single-slot handoff between a detail screen and the player.
 *
 * Deliberately not a queue: there is one player and one request in flight, and
 * anything more invites a stale request being played after the user has
 * navigated on.
 */
class PlaybackHandoff {
    @Volatile
    private var pending: PlaybackRequest? = null

    fun offer(request: PlaybackRequest) {
        pending = request
    }

    /** Takes the pending request, clearing it so a replay cannot pick it up. */
    fun take(): PlaybackRequest? {
        val current = pending
        pending = null
        return current
    }

    /** Peeks without clearing, for a configuration change mid-playback. */
    fun peek(): PlaybackRequest? = pending
}

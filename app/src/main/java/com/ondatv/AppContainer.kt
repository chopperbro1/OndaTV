package com.ondatv

import android.content.Context
import android.util.Log
import com.ondatv.data.local.OndaDatabase
import com.ondatv.data.remote.xtream.XtreamClient
import com.ondatv.data.repo.AutoSyncPolicy
import com.ondatv.data.repo.CatalogRepository
import com.ondatv.data.repo.PlaylistRepository
import com.ondatv.data.repo.MetadataRepository
import com.ondatv.data.repo.SyncManager
import com.ondatv.data.settings.SettingsStore
import com.ondatv.data.settings.resolveActivePlaylist
import com.ondatv.ui.player.PlaybackHandoff
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first

/**
 * Manual dependency graph.
 *
 * Hilt would be the usual choice, but the graph here is a handful of
 * singletons with no scoping beyond the process, and a hand-written container
 * keeps the build free of an annotation processor and makes the wiring
 * readable in one screen.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: OndaDatabase by lazy { OndaDatabase.build(appContext) }
    val xtream: XtreamClient by lazy { XtreamClient() }
    val catalog: CatalogRepository by lazy { CatalogRepository(database, xtream) }
    val sync: SyncManager by lazy { SyncManager(database, xtream) }
    val playlists: PlaylistRepository by lazy { PlaylistRepository(database, xtream) }
    val settings: SettingsStore by lazy { SettingsStore(appContext) }
    val metadata: MetadataRepository by lazy { MetadataRepository(database, settings) }

    /**
     * Process-wide scope for short persistence tasks (such as saving final
     * watch progress on player exit) that must survive a ViewModel clearing.
     */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Carries the active playback request across navigation and Activity recreation. */
    val playbackHandoff: PlaybackHandoff = PlaybackHandoff()

    /**
     * Refreshes the active playlist in the background when its stored guide is
     * running out (see [AutoSyncPolicy]). Cheap enough to call on every app
     * open: one Room read, and the sync only starts when the guide is stale.
     * Goes through [SyncManager.requestSync] so it never overlaps a running
     * sync and outlives the screen that asked.
     */
    suspend fun autoSyncIfNeeded() {
        val now = System.currentTimeMillis()
        val playlist = resolveActivePlaylist(
            settings.currentActivePlaylistId(),
            catalog.playlists().first(),
        ) ?: return
        // A failed sync leaves lastSyncedAt untouched, so without this the
        // foreground check would retry a full sync on every open and every
        // 30-minute tick while the provider is down. Kept per playlist, so
        // switching to another playlist is not held back by this one's
        // failures; a clock that stepped back does not extend the wait.
        val lastAttempt = lastAutoSyncAttemptAt[playlist.id]
        if (lastAttempt != null && now >= lastAttempt &&
            now - lastAttempt < AutoSyncPolicy.MIN_INTERVAL_MILLIS
        ) return
        val guideEnd = database.epg().latestEnd(playlist.id)
        val decision = AutoSyncPolicy.shouldSync(playlist.lastSyncedAt, guideEnd, now)
        Log.i(
            TAG,
            "autoSync lastSyncedAt=${playlist.lastSyncedAt} guideEnd=$guideEnd " +
                "now=$now shouldSync=$decision",
        )
        if (decision) {
            lastAutoSyncAttemptAt[playlist.id] = now
            sync.requestSync(playlist)
        }
    }

    /** When the last automatic sync of each playlist was asked for, for the failure backoff above. */
    private val lastAutoSyncAttemptAt = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    companion object {
        private const val TAG = "AppContainer"
    }
}

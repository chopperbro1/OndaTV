package com.ondatv.data.repo

import android.database.sqlite.SQLiteConstraintException
import android.util.Log
import androidx.room.withTransaction
import com.ondatv.data.local.CategoryEntity
import com.ondatv.data.local.EpgListingEntity
import com.ondatv.data.local.EpisodeEntity
import com.ondatv.data.local.LiveStreamEntity
import com.ondatv.data.local.OndaDatabase
import com.ondatv.data.local.MovieEntity
import com.ondatv.data.local.SeriesEntity
import com.ondatv.data.local.toModel
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.Playlist
import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.Http
import com.ondatv.data.remote.LanguageDetector
import com.ondatv.data.remote.epg.XmltvParser
import com.ondatv.data.remote.m3u.M3uClassifier
import com.ondatv.data.remote.m3u.M3uEntry
import com.ondatv.data.remote.m3u.M3uParser
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.remote.sanitizeThrowable
import com.ondatv.data.remote.useResponse
import com.ondatv.data.remote.xtream.XtreamClient
import com.ondatv.data.remote.xtream.XtreamUrls
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.BufferedSource

/** Where a sync has got to, for the progress line in the UI. */
sealed interface SyncState {
    data object Idle : SyncState
    data class Running(val step: String, val fraction: Float?) : SyncState
    data class Failed(val message: String) : SyncState
    data class Done(val counts: CatalogCounts, val finishedAt: Long) : SyncState
}

/**
 * Keeps an artwork URL only if it is usable, normalised so it loads.
 *
 * Panels are inconsistent about scheme case and pad values with whitespace,
 * and a logo that survives a sync as `null` cannot be repaired later without
 * a full re-sync. Anything relative is still dropped: the UI has no base URL
 * at read time, and the panel host a relative path would hang off is not
 * recorded on the row.
 *
 * Keeping an uppercase scheme is not enough on its own. Coil decides whether
 * a URI is a network fetch by comparing `uri.scheme` to `"http"` and
 * `"https"` exactly, so `HTTP://host/logo.png` is kept by the sync and then
 * never requested — the tile shows its fallback with no error anywhere. The
 * scheme is therefore lowercased here; the rest of the URL is left alone,
 * since paths and query strings are case-sensitive.
 */
internal fun httpUrl(raw: String?): String? {
    val url = raw?.trim().orEmpty()
    val scheme = when {
        url.startsWith("http://", ignoreCase = true) -> "http://"
        url.startsWith("https://", ignoreCase = true) -> "https://"
        else -> return null
    }
    return scheme + url.substring(scheme.length)
}

/**
 * Whether a stored guide URL was derived from [primary], so it should
 * follow the playlist when the active address moves to a backup. A blank
 * guide URL always qualifies; for Xtream the derived `xmltv.php` lives under
 * the server base — matched on a `/` (or `?`) boundary, so `http://iptv.com`
 * does not claim `http://iptv.com.epg.net/…` or `http://iptv.com:9000/…` —
 * and for M3U the header guide is usually on the playlist's own host.
 */
internal fun epgTracksPrimary(playlist: Playlist, primary: String): Boolean {
    val epg = playlist.epgUrl.trim()
    if (epg.isEmpty()) return true
    val base = primary.trim().trimEnd('/')
    if (base.isEmpty()) return false
    if (playlist.isXtream) {
        return epg.equals(base, ignoreCase = true) ||
            epg.startsWith("$base/", ignoreCase = true) ||
            epg.startsWith("$base?", ignoreCase = true)
    }
    val epgHost = hostOf(epg) ?: return false
    return epgHost.equals(hostOf(primary), ignoreCase = true)
}

private fun hostOf(url: String): String? = try {
    URI(url.trim()).host
} catch (e: URISyntaxException) {
    null
}

/**
 * A panel's `container_extension` trimmed, or `mp4` when it is missing or
 * blank. Panels send `" mkv "` often enough that the raw value would build
 * a playback URL ending in whitespace.
 */
internal fun containerExtensionOrDefault(raw: String?): String =
    raw?.trim()?.ifEmpty { null } ?: "mp4"

/**
 * Validates the first non-blank line of an M3U response before clearing any
 * existing catalogue. Accepts a line that starts (after a BOM and
 * whitespace) with the `#EXTM3U` header, an `#EXTINF:` entry of a playlist
 * that omits the header, or an `http://` / `https://` URL of a plain list.
 * Everything else — empty bodies, HTML/XML error pages, JSON, and error text
 * that merely mentions a URL somewhere — is rejected.
 */
internal fun isValidM3uFirstLine(line: String?): Boolean {
    val trimmed = line?.let(::stripBom)?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    return M3uParser.isDirective(trimmed, "#EXTM3U") ||
        M3uParser.isDirective(trimmed, "#EXTINF:") ||
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
}

/** [line] without any byte-order marks, wherever a careless export left them. */
internal fun stripBom(line: String): String = line.replace("\uFEFF", "")

/**
 * Peeks the first two bytes of [source] without consuming them to detect the
 * gzip magic header (`0x1f 0x8b`). Works regardless of URL query strings,
 * `Content-Type`, or OkHttp's transparent `Content-Encoding: gzip` decoding.
 */
internal fun isGzipStream(source: BufferedSource): Boolean {
    if (!source.request(2)) return false
    val peek = source.peek()
    return peek.readByte() == 0x1f.toByte() && peek.readByte() == 0x8b.toByte()
}

/**
 * Imports a playlist's catalogue into Room.
 *
 * Two shapes of work:
 *
 *  - **Xtream** fetches six list endpoints (categories and items for live,
 *    movies and series) and writes each section in one transaction.
 *  - **M3U** streams one potentially enormous file, classifies each entry, and
 *    writes in batches.
 *
 * Both are guarded by a mutex: a user mashing Refresh while a sync runs would
 * otherwise have two imports interleaving deletes and inserts on the same
 * tables.
 */
class SyncManager(
    private val db: OndaDatabase,
    private val xtream: XtreamClient,
) {

    private val mutex = Mutex()
    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state.asStateFlow()

    /**
     * Where a sync the viewer asked for runs: as long as the process, not as
     * long as the screen.
     *
     * Refresh used to be launched in the asking screen's viewModelScope. A
     * large catalogue takes minutes, so the viewer pressed Refresh, saw
     * nothing much happen and pressed Back — which cleared that ViewModel and
     * cancelled the sync part-way, silently, leaving the old catalogue in
     * place. That is the "Refresh catalogue does nothing" report.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Starts a sync that outlives the screen that asked for it. A request
     * while one is already running is ignored rather than queued: the
     * running one is already fetching the same catalogue.
     */
    fun requestSync(playlist: Playlist) {
        // The flag closes the gap between launching and the launched sync
        // taking the mutex: two presses inside it would otherwise both pass
        // the lock check and run two full syncs back to back.
        if (mutex.isLocked || !requested.compareAndSet(false, true)) return
        scope.launch {
            try {
                sync(playlist)
            } finally {
                requested.set(false)
            }
        }
    }

    /** True from [requestSync] launching a sync until that sync returns. */
    private val requested = AtomicBoolean(false)

    /**
     * Rows written per transaction.
     *
     * Large enough that a 300k-row catalogue is not 300k statements, small
     * enough that the transaction journal does not grow past what a TV box can
     * hold. Room binds each row separately, so a batch of 500 is also well
     * under SQLite's parameter ceiling.
     */
    private val writeBatch = 500

    suspend fun sync(target: Playlist, includeEpg: Boolean = true): SyncState = mutex.withLock {
        // Re-read under the lock: the playlist may have been edited or
        // removed while this sync waited. A removed one is not synced at all —
        // its rows would only fail their foreign keys, or be written for a
        // playlist the viewer no longer has.
        val playlist = db.playlists().byId(target.id)?.toModel()
            ?: return@withLock SyncState.Idle.also { _state.value = it }
        _state.value = SyncState.Running("Starting", null)
        try {
            syncWithFailover(playlist)
            if (includeEpg) {
                runCatching { syncEpg(playlist) }
                    .onFailure {
                        // A missing or broken guide must not fail the whole
                        // import: the catalogue is already in and usable.
                        if (it is CancellationException) throw it
                        Log.w(TAG, "EPG sync failed for playlist ${playlist.id}: ${sanitizeThrowable(it)}")
                    }
            }
            db.playlists().markSynced(playlist.id, System.currentTimeMillis())
            val counts = CatalogCounts(
                live = db.liveStreams().count(playlist.id),
                movies = db.movies().count(playlist.id),
                series = db.series().count(playlist.id),
                epg = db.epg().count(playlist.id),
            )
            SyncState.Done(counts, System.currentTimeMillis()).also { _state.value = it }
        } catch (e: CancellationException) {
            _state.value = SyncState.Idle
            throw e
        } catch (e: Exception) {
            if (e is SQLiteConstraintException && db.playlists().byId(playlist.id) == null) {
                // Removed part-way through: the foreign keys refused the rest
                // of the import. Nothing failed that the viewer cares about.
                Log.i(TAG, "Playlist ${playlist.id} was removed during its sync")
                return@withLock SyncState.Idle.also { _state.value = it }
            }
            Log.e(TAG, "Sync failed for playlist ${playlist.id}: ${sanitizeThrowable(e)}")
            SyncState.Failed(e.message?.let(::redactErrorText) ?: "The catalogue could not be loaded.")
                .also { _state.value = it }
        }
    }

    // MARK: - Failover

    /**
     * Runs the catalogue import against the primary address, then against each
     * backup in order until one succeeds.
     *
     * With no backups this is exactly the old single attempt, on the original
     * playlist object, so nothing changes for anyone who never adds one.
     */
    private suspend fun syncWithFailover(playlist: Playlist) {
        val backups = playlist.backupUrls.map { it.trim() }.filter { it.isNotEmpty() }
        if (backups.isEmpty()) {
            syncOnce(playlist)
            return
        }

        val primary = (if (playlist.isXtream) playlist.serverUrl else playlist.m3uUrl).trim()
        // Deduplicated ignoring a trailing slash, so `http://a/` listed as a
        // backup of `http://a` does not retry the primary.
        val candidates = (listOf(primary) + backups).filter { it.isNotEmpty() }.distinctBy { it.trimEnd('/') }

        var lastError: Exception? = null
        for ((index, candidate) in candidates.withIndex()) {
            if (index > 0) step("Using backup server", null)

            // A guide URL that was derived from the old primary would keep
            // pointing at the old host after a rotation, so it is cleared for
            // the attempt and Xtream re-derives it from the candidate. A
            // custom guide URL elsewhere is left alone.
            val rotatesEpg = index > 0 && epgTracksPrimary(playlist, primary)
            val epgBefore = if (rotatesEpg) db.playlists().byId(playlist.id)?.epgUrl else null
            if (rotatesEpg) db.playlists().setEpgUrl(playlist.id, "")

            // The primary runs on the playlist as stored, so its behaviour is
            // unchanged; only backups are copied with their own address.
            val attempt = when {
                index == 0 -> playlist
                playlist.isXtream -> playlist.copy(
                    serverUrl = candidate,
                    epgUrl = if (rotatesEpg) "" else playlist.epgUrl,
                )
                else -> playlist.copy(
                    m3uUrl = candidate,
                    epgUrl = if (rotatesEpg) "" else playlist.epgUrl,
                )
            }

            try {
                syncOnce(attempt)
                if (index > 0) {
                    // Persist the winner so the next sync starts there rather
                    // than re-trying the dead primary first.
                    if (playlist.isXtream) {
                        db.playlists().setServerUrl(playlist.id, candidate)
                    } else {
                        db.playlists().setM3uUrl(playlist.id, candidate)
                    }
                }
                return
            } catch (e: CancellationException) {
                // Cancelled mid-attempt: the cleared guide URL must not stay
                // cleared, and the restore must run although we are cancelled.
                if (rotatesEpg) {
                    withContext(NonCancellable) {
                        db.playlists().setEpgUrl(playlist.id, epgBefore.orEmpty())
                    }
                }
                throw e
            } catch (e: Exception) {
                Log.w(
                    TAG,
                    "Sync via candidate $index failed for playlist ${playlist.id}: ${sanitizeThrowable(e)}",
                )
                lastError = e
                // Put back the guide URL a failed backup attempt cleared or
                // overwrote, so only a winning address changes stored state.
                if (rotatesEpg) db.playlists().setEpgUrl(playlist.id, epgBefore.orEmpty())
            }
        }
        // Several candidates: the last one's error is the one the viewer sees.
        // A single candidate rethrows its own error unchanged, as before.
        throw checkNotNull(lastError)
    }

    private suspend fun syncOnce(playlist: Playlist) {
        when {
            playlist.isXtream -> syncXtream(playlist)
            else -> syncM3u(playlist)
        }
    }

    // MARK: - Xtream

    private suspend fun syncXtream(playlist: Playlist) {
        val auth = xtream.authenticate(playlist)
        val user = auth.userInfo
            ?: throw CatalogException("The server did not return account details. Check the address.")
        if (!user.isActive) {
            throw CatalogException(
                "The provider reports this account as \"${user.status ?: "inactive"}\"."
            )
        }

        // The panel exposes its own guide; record it so the EPG step has a URL
        // even when the user did not supply one.
        if (playlist.epgUrl.isBlank()) {
            XtreamUrls.xmltv(playlist)?.let { db.playlists().setEpgUrl(playlist.id, it) }
        }

        // Each section is cleared and refilled in one transaction, written
        // batch by batch from the streaming reader as the reply arrives, so
        // only one batch of DTOs is ever in memory and a failure part-way
        // rolls the section back to the old catalogue. The small category
        // lists are fetched first, outside it.
        step("Live channels", 0.1f)
        val liveCategories = xtream.liveCategories(playlist)
        // The category's own name is a language signal too — panels tag whole
        // sections (`|EN| DRAMA`) far more reliably than individual channels.
        val liveCategoryNames = liveCategories.associate { it.categoryId to it.categoryName }
        db.withTransaction {
            db.categories().clear(playlist.id, ContentKind.LIVE)
            db.liveStreams().clear(playlist.id)
            db.categories().upsertAll(
                liveCategories.mapIndexed { index, c ->
                    CategoryEntity(playlist.id, ContentKind.LIVE, c.categoryId, c.categoryName, index)
                }
            )
            xtream.streamLiveStreams(playlist, writeBatch) { batch ->
                db.liveStreams().upsertAll(
                    batch.map { s ->
                        LiveStreamEntity(
                            playlistId = playlist.id,
                            streamId = s.streamId ?: 0,
                            name = s.name?.trim().orEmpty().ifEmpty { "Channel ${s.streamId}" },
                            logoUrl = httpUrl(s.streamIcon),
                            categoryId = s.categoryId,
                            epgChannelId = s.epgChannelId?.trim()?.ifEmpty { null },
                            directUrl = null,
                            isAdult = s.isAdult,
                            num = s.num,
                            language = LanguageDetector.detect(s.name, liveCategoryNames[s.categoryId]),
                        )
                    }
                )
            }
        }

        step("Movies", 0.4f)
        val vodCategories = xtream.vodCategories(playlist)
        val vodCategoryNames = vodCategories.associate { it.categoryId to it.categoryName }
        db.withTransaction {
            db.categories().clear(playlist.id, ContentKind.MOVIE)
            db.movies().clear(playlist.id)
            db.categories().upsertAll(
                vodCategories.mapIndexed { index, c ->
                    CategoryEntity(playlist.id, ContentKind.MOVIE, c.categoryId, c.categoryName, index)
                }
            )
            xtream.streamVodStreams(playlist, writeBatch) { batch ->
                db.movies().upsertAll(
                    batch.map { v ->
                        MovieEntity(
                            playlistId = playlist.id,
                            streamId = v.streamId ?: 0,
                            name = v.name?.trim().orEmpty().ifEmpty { "Movie ${v.streamId}" },
                            posterUrl = httpUrl(v.streamIcon),
                            categoryId = v.categoryId,
                            containerExtension = containerExtensionOrDefault(v.containerExtension),
                            rating = v.rating,
                            plot = null,
                            genre = null,
                            releaseDate = null,
                            durationSecs = null,
                            director = null,
                            actors = null,
                            tmdbId = v.tmdb,
                            directUrl = null,
                            addedAt = v.addedAt,
                            language = LanguageDetector.detect(v.name, vodCategoryNames[v.categoryId]),
                        )
                    }
                )
            }
        }

        step("Series", 0.7f)
        val seriesCategories = xtream.seriesCategories(playlist)
        val seriesCategoryNames = seriesCategories.associate { it.categoryId to it.categoryName }
        db.withTransaction {
            db.categories().clear(playlist.id, ContentKind.SERIES)
            db.series().clear(playlist.id)
            // Keeps every episode of a series that has one in progress, so
            // Continue Watching rows stay playable and the series still lists
            // all its episodes; the rest are fetched again on view.
            db.episodes().clearExceptInProgress(playlist.id)
            db.categories().upsertAll(
                seriesCategories.mapIndexed { index, c ->
                    CategoryEntity(playlist.id, ContentKind.SERIES, c.categoryId, c.categoryName, index)
                }
            )
            xtream.streamSeries(playlist, writeBatch) { batch ->
                db.series().upsertAll(
                    batch.map { s ->
                        SeriesEntity(
                            playlistId = playlist.id,
                            seriesId = s.seriesId ?: 0,
                            name = s.name?.trim().orEmpty().ifEmpty { "Series ${s.seriesId}" },
                            posterUrl = httpUrl(s.cover),
                            categoryId = s.categoryId,
                            plot = s.plot,
                            genre = s.genre,
                            actors = s.cast,
                            director = s.director,
                            releaseDate = s.releaseDate,
                            rating = s.rating,
                            tmdbId = s.tmdb,
                            addedAt = s.lastModified,
                            language = LanguageDetector.detect(s.name, seriesCategoryNames[s.categoryId]),
                        )
                    }
                )
            }
        }
    }

    // MARK: - M3U

    /**
     * Imports a single M3U playlist.
     *
     * Entries are classified as they stream past and buffered per section;
     * each section flushes once its buffer fills, so peak memory is bounded by
     * the batch size rather than by the playlist, which may be hundreds of
     * megabytes and over a million entries.
     *
     * Groups become categories. Episodes are grouped into synthetic series
     * keyed by the series name, because an M3U carries no series ids.
     */
    private suspend fun syncM3u(playlist: Playlist) {
        val url = playlist.m3uUrl.ifBlank {
            throw CatalogException("This playlist has no URL.")
        }
        step("Downloading playlist", 0.05f)

        withContext(Dispatchers.IO) {
            // Downloaded in full before the database is touched: a write
            // transaction held across a slow transfer of hundreds of
            // megabytes would block every other write in the app (progress,
            // favourites) for the length of the download.
            val file = File.createTempFile("onda-m3u-", ".m3u", File(System.getProperty("java.io.tmpdir")))
            try {
                downloadM3u(url, file)

                step("Importing entries", null)
                // Clear and import inside one transaction so a read error,
                // cancellation or empty result rolls back to the previous
                // catalogue intact.
                try {
                    db.withTransaction {
                        db.categories().clear(playlist.id, ContentKind.LIVE)
                        db.categories().clear(playlist.id, ContentKind.MOVIE)
                        db.categories().clear(playlist.id, ContentKind.SERIES)
                        db.liveStreams().clear(playlist.id)
                        db.movies().clear(playlist.id)
                        db.series().clear(playlist.id)
                        db.episodes().clear(playlist.id)

                        val importer = M3uImporter(db, playlist, writeBatch)
                        file.bufferedReader(Charsets.UTF_8).use { reader ->
                            M3uParser.parse(
                                lines = generateSequence { reader.readLine() },
                                onHeader = { header ->
                                    // The playlist's own guide URL, unless the user set one.
                                    val embedded = header.epgUrl
                                    if (!embedded.isNullOrBlank() && playlist.epgUrl.isBlank()) {
                                        importer.pendingEpgUrl = embedded
                                    }
                                },
                            ) { batch -> importer.consume(batch) }
                        }
                        if (importer.accepted == 0) {
                            throw CatalogException(
                                "The playlist has no playable entries, so the current catalogue was kept."
                            )
                        }
                        importer.finish()
                    }
                } catch (e: IOException) {
                    throw CatalogException(
                        "Could not read the downloaded playlist: ${redactErrorText(e.message.orEmpty())}",
                        e,
                    )
                }
            } finally {
                file.delete()
            }
        }
    }

    /**
     * Streams the playlist at [url] into [file], checking the status and the
     * first non-blank line on the way so an error page never reaches the
     * import. The first line is written without its BOM, which the parser
     * would otherwise see as part of `#EXTM3U`.
     */
    private suspend fun downloadM3u(url: String, file: File) {
        val request = Http.request(url)
        try {
            Http.catalog.useResponse(request, gate = Http.catalogGate(request)) { res ->
                if (!res.isSuccessful) {
                    throw CatalogException("The playlist URL returned HTTP ${res.code}.")
                }
                val body = res.body ?: throw CatalogException("The playlist was empty.")
                val ctx = currentCoroutineContext()
                body.charStream().buffered().use { reader ->
                    val firstLine = generateSequence { reader.readLine() }
                        .firstOrNull { stripBom(it).trim().isNotEmpty() }
                    if (!isValidM3uFirstLine(firstLine)) {
                        throw CatalogException("The playlist URL did not return a valid M3U playlist.")
                    }
                    file.bufferedWriter(Charsets.UTF_8).use { out ->
                        out.write(stripBom(firstLine!!))
                        out.write("\n")
                        val buffer = CharArray(64 * 1024)
                        while (true) {
                            ctx.ensureActive()
                            val count = reader.read(buffer)
                            if (count == -1) break
                            out.write(buffer, 0, count)
                        }
                    }
                }
            }
        } catch (e: IOException) {
            throw CatalogException(
                "Could not download the playlist: ${redactErrorText(e.message.orEmpty())}",
                e,
            )
        }
    }

    /**
     * Accumulates classified M3U entries and flushes them in batches.
     *
     * Kept as a class rather than locals so [M3uParser.parse]'s inline lambda
     * stays small and the flush logic is testable on its own.
     */
    private class M3uImporter(
        private val db: OndaDatabase,
        private val playlist: Playlist,
        private val batchSize: Int,
    ) {
        var pendingEpgUrl: String? = null

        /** Entries with a usable URL seen so far; zero means nothing to import. */
        var accepted = 0
            private set

        private val live = ArrayList<LiveStreamEntity>(batchSize)
        private val movies = ArrayList<MovieEntity>(batchSize)
        private val episodes = ArrayList<EpisodeEntity>(batchSize)

        /** Group name → category id, assigned in first-seen order. */
        private val liveGroups = LinkedHashMap<String, String>()
        private val movieGroups = LinkedHashMap<String, String>()
        private val seriesGroups = LinkedHashMap<String, String>()

        /** Synthetic series, keyed by name, built as episodes are seen. */
        private val series = LinkedHashMap<String, SeriesEntity>()

        /** Per-series episode counter, so an entry without SxxEyy still orders. */
        private val episodeCounters = HashMap<Int, Int>()

        suspend fun consume(batch: List<M3uEntry>) {
            for (entry in batch) {
                if (!entry.url.contains("://")) continue
                accepted++
                // Classified once: the regex scan is the single most expensive
                // thing done per entry, and there may be a million of them.
                val classified = M3uClassifier.classification(entry)
                when (val kind = classified.kind) {
                    is M3uClassifier.Kind.Live -> live.add(liveRow(entry))
                    is M3uClassifier.Kind.Movie -> movies.add(movieRow(entry))
                    is M3uClassifier.Kind.EpisodeOf ->
                        addEpisode(entry, kind, classified.episodeTitle)
                }
            }
            if (live.size >= batchSize || movies.size >= batchSize || episodes.size >= batchSize) {
                flush()
            }
        }

        private fun liveRow(entry: M3uEntry) = LiveStreamEntity(
            playlistId = playlist.id,
            streamId = stableStreamId(entry.url),
            name = entry.name.trim().ifEmpty { M3uParser.fallbackName(entry.url) },
            logoUrl = httpUrl(entry.logo),
            categoryId = entry.group?.let { groupId(liveGroups, it) },
            epgChannelId = entry.tvgId?.trim()?.ifEmpty { null },
            directUrl = entry.url,
            isAdult = false,
            num = null,
            language = LanguageDetector.detect(entry.name, entry.group),
        )

        private fun movieRow(entry: M3uEntry) = MovieEntity(
            playlistId = playlist.id,
            streamId = stableStreamId(entry.url),
            name = entry.name.trim().ifEmpty { M3uParser.fallbackName(entry.url) },
            posterUrl = httpUrl(entry.logo),
            categoryId = entry.group?.let { groupId(movieGroups, it) },
            containerExtension = entry.url.substringAfterLast('.', "mp4").substringBefore('?'),
            rating = 0.0,
            plot = null,
            genre = entry.group,
            releaseDate = null,
            durationSecs = null,
            director = null,
            actors = null,
            tmdbId = null,
            directUrl = entry.url,
            addedAt = null,
            language = LanguageDetector.detect(entry.name, entry.group),
        )

        private fun addEpisode(
            entry: M3uEntry,
            kind: M3uClassifier.Kind.EpisodeOf,
            episodeTitle: String,
        ) {
            // An M3U has no series ids, so one is derived from the series name.
            // Deriving from the name rather than a URL keeps every episode of a
            // show under one parent even when the episodes live on different
            // hosts.
            val seriesKey = kind.series.lowercase(Locale.ROOT)
            val seriesId = stableStreamId("series:$seriesKey")
            series.getOrPut(seriesKey) {
                SeriesEntity(
                    playlistId = playlist.id,
                    seriesId = seriesId,
                    name = kind.series,
                    posterUrl = httpUrl(entry.logo),
                    categoryId = entry.group?.let { groupId(seriesGroups, it) },
                    plot = null,
                    genre = entry.group,
                    actors = null,
                    director = null,
                    releaseDate = null,
                    rating = 0.0,
                    tmdbId = null,
                    addedAt = null,
                    // The series is created from its first episode; the show's
                    // own name and the group are the language signals there.
                    language = LanguageDetector.detect(kind.series, entry.group),
                )
            }
            val counter = episodeCounters.getOrDefault(seriesId, 0) + 1
            episodeCounters[seriesId] = counter

            episodes.add(
                EpisodeEntity(
                    playlistId = playlist.id,
                    seriesId = seriesId,
                    episodeId = stableStreamId(entry.url).toString(),
                    season = kind.season,
                    episodeNum = kind.episode,
                    title = episodeTitle.ifEmpty { "Episode ${kind.episode}" },
                    containerExtension = entry.url.substringAfterLast('.', "mp4").substringBefore('?'),
                    plot = null,
                    stillUrl = httpUrl(entry.logo),
                    durationSecs = null,
                    airDate = null,
                    directUrl = entry.url,
                )
            )
        }

        /** Stable per-group id; the group name itself would break on quoting. */
        private fun groupId(into: MutableMap<String, String>, group: String): String =
            into.getOrPut(group) { stableStreamId("group:$group").toString() }

        private suspend fun flush() {
            if (live.isEmpty() && movies.isEmpty() && episodes.isEmpty()) return
            if (live.isNotEmpty()) db.liveStreams().upsertAll(live)
            if (movies.isNotEmpty()) db.movies().upsertAll(movies)
            if (episodes.isNotEmpty()) db.episodes().upsertAll(episodes)
            live.clear()
            movies.clear()
            episodes.clear()
        }

        suspend fun finish() {
            flush()
            db.categories().upsertAll(
                buildList {
                    liveGroups.entries.forEachIndexed { index, (name, id) ->
                        add(CategoryEntity(playlist.id, ContentKind.LIVE, id, name, index))
                    }
                    movieGroups.entries.forEachIndexed { index, (name, id) ->
                        add(CategoryEntity(playlist.id, ContentKind.MOVIE, id, name, index))
                    }
                    seriesGroups.entries.forEachIndexed { index, (name, id) ->
                        add(CategoryEntity(playlist.id, ContentKind.SERIES, id, name, index))
                    }
                }
            )
            if (series.isNotEmpty()) db.series().upsertAll(series.values.toList())
            pendingEpgUrl?.let { db.playlists().setEpgUrl(playlist.id, it) }
        }
    }

    // MARK: - EPG

    /**
     * Loads the XMLTV guide.
     *
     * Only programmes in a window around now are kept — a full guide is often
     * two weeks deep and millions of rows, and nothing in this app shows more
     * than the next day or so. Rows that ended before the window are pruned
     * first, so repeated syncs do not grow the table without bound.
     */
    private suspend fun syncEpg(playlist: Playlist) {
        val url = db.playlists().byId(playlist.id)?.epgUrl?.takeIf { it.isNotBlank() } ?: return
        step("Loading guide", 0.9f)

        val now = System.currentTimeMillis()
        val windowStart = now - RETAIN_PAST_MILLIS
        val windowEnd = now + RETAIN_FUTURE_MILLIS

        withContext(Dispatchers.IO) {
            val request = Http.request(url)
            Http.catalog.useResponse(request, gate = Http.catalogGate(request)) { res ->
                if (!res.isSuccessful) {
                    throw CatalogException("The guide URL returned HTTP ${res.code}.")
                }
                val body = res.body ?: return@useResponse

                db.epg().pruneBefore(playlist.id, windowStart)
                // The rows already stored. The table has no natural key to
                // de-duplicate on, so without replacing them every sync would
                // insert the same programmes again beside the old ones, and
                // now-and-next would list each programme once per sync.
                val previousMaxId = db.epg().maxId(playlist.id)
                val baselineId = previousMaxId ?: 0L
                var inserted = 0

                // Peek the magic header bytes rather than trusting the URL or
                // Content-Type: handles `.gz?token=…`, `application/octet-stream`,
                // and OkHttp's transparent `Content-Encoding: gzip` decoding.
                val source = body.source()
                val raw = source.inputStream()
                val stream = if (isGzipStream(source)) GZIPInputStream(raw) else raw

                // The parser's callback is not a suspend function, so it
                // checks for cancellation against the context captured here.
                val ctx = currentCoroutineContext()
                val pending = ArrayList<EpgListingEntity>(writeBatch)
                try {
                    stream.use { input ->
                        XmltvParser.parse(input) { programmes ->
                            ctx.ensureActive()
                            for (p in programmes) {
                                if (p.endMillis < windowStart || p.startMillis > windowEnd) continue
                                pending.add(
                                    EpgListingEntity(
                                        playlistId = playlist.id,
                                        channelId = p.channelId,
                                        startMillis = p.startMillis,
                                        endMillis = p.endMillis,
                                        title = p.title,
                                        description = p.description,
                                    )
                                )
                            }
                            if (pending.size >= writeBatch) {
                                // The parser callback is synchronous by design, and
                                // this whole block already runs on Dispatchers.IO,
                                // so the insert uses the blocking DAO rather than
                                // bouncing through runBlocking.
                                db.epg().insertAllBlocking(ArrayList(pending))
                                inserted += pending.size
                                pending.clear()
                            }
                        }
                    }
                    ctx.ensureActive()
                    if (pending.isNotEmpty()) {
                        db.epg().insertAllBlocking(pending)
                        inserted += pending.size
                    }
                } catch (t: Throwable) {
                    if (inserted > 0) {
                        withContext(NonCancellable) {
                            db.epg().deleteAfter(playlist.id, baselineId)
                        }
                    }
                    throw t
                }
                // Only once the new guide is fully in, and only if it brought
                // anything: a feed that parsed to nothing keeps the old guide.
                // Not cancellable: the new rows are already in, and stopping
                // here would leave the old and new guides side by side.
                if (inserted > 0 && previousMaxId != null) {
                    withContext(NonCancellable) {
                        db.epg().deleteUpTo(playlist.id, previousMaxId)
                    }
                }
            }
        }
    }

    private fun step(label: String, fraction: Float?) {
        _state.value = SyncState.Running(label, fraction)
    }

    companion object {
        private const val TAG = "SyncManager"

        /** Guide history kept, so "what was just on" still resolves. */
        private const val RETAIN_PAST_MILLIS = 6L * 60 * 60 * 1000

        /** Guide depth kept. Two days covers every screen in the app. */
        private const val RETAIN_FUTURE_MILLIS = 48L * 60 * 60 * 1000
    }
}

// Rewritten for OndaTV with reference to OpenTV
// (https://github.com/opentvproject/opentv), Copyright (C) 2026 The OpenTV
// Contributors, GPL-3.0-or-later. The rules below are derived from the public
// extended-M3U attributes and Xtream URL conventions.
package com.ondatv.data.remote.m3u

import java.util.Locale

/**
 * Sorts M3U entries into live channels, movies and series episodes.
 *
 * Extended M3U has no standard content-type field, so the decision is made
 * from whatever signals an entry carries, strongest first:
 *
 *  1. **Title token** — `S02E07`, `S2 E7` or `2x07` with a series name before
 *     it makes the entry an episode.
 *  2. **`type` attribute** — `video`, `movie` or `vod` (any case, untrimmed)
 *     makes it a movie. This is an explicit statement from the provider, so it
 *     outranks anything inferred from the URL.
 *  3. **Xtream VOD path** — a `/movie/` or `/series/` segment.
 *  4. **Live endpoint** — a `/live/`, `/channel/` or `/stream/` segment, or a
 *     file named `index.*`. This must come before the extension rule: some
 *     providers serve live channels as `…/index.mpeg` or `…/live/…/5.mpeg`.
 *  5. **File extension** — a container used for on-demand files.
 *  6. Anything else is live; HLS (`m3u8`) and MPEG-TS (`ts`) included.
 *
 * `group-title` is deliberately not a signal.
 */
object M3uClassifier {

    sealed interface Kind {
        data object Live : Kind
        data object Movie : Kind
        data class EpisodeOf(val series: String, val season: Int, val episode: Int) : Kind
    }

    /** On-demand containers. `ts` and `m3u8` are intentionally absent: both are live formats. */
    val VOD_EXTENSIONS: Set<String> = setOf(
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "wmv", "flv", "mpg", "mpeg",
    )

    /** Path segments of a live streaming endpoint. */
    val LIVE_PATH_MARKERS: List<String> = listOf("/live/", "/channel/", "/stream/")

    /** `type` attribute values that mean on-demand. */
    val VOD_TYPE_MARKERS: Set<String> = setOf("video", "movie", "vod")

    private val VOD_PATH_MARKERS = listOf("/movie/", "/series/")

    /**
     * `S<season>E<episode>` (optional space between) or `<season>x<episode>`.
     * Compiled once: this runs against every title of a playlist that can
     * hold a million entries.
     */
    private val EPISODE_TOKEN = Regex(
        """\bS(\d{1,3})\s*E(\d{1,4})\b|\b(\d{1,3})x(\d{1,4})\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Separators trimmed off either side of the episode token. */
    private val TOKEN_PUNCTUATION = charArrayOf('-', '–', '—', '.', ':', '|', ' ')

    /**
     * Whitespace, then separators and plain spaces, then whitespace again — in
     * that order, so a tab or other non-space whitespace sitting between two
     * separators stops the separator trim.
     */
    private fun String.trimAroundToken(): String =
        trim().trim(*TOKEN_PUNCTUATION).trim()

    /** The decision, plus the episode title when the entry is an episode. */
    data class Result(val kind: Kind, val episodeTitle: String)

    fun classify(entry: M3uEntry): Kind = classification(entry).kind

    /**
     * Like [classify], and also returns the episode title found by the same
     * match, so an importer need not run the pattern twice per episode.
     */
    fun classification(entry: M3uEntry): Result {
        val episode = episodeInfo(entry.name)
        if (episode != null) {
            return Result(Kind.EpisodeOf(episode.series, episode.season, episode.episode), episode.title)
        }

        val movie = Result(Kind.Movie, "")
        val live = Result(Kind.Live, "")

        if (entry.type?.lowercase(Locale.ROOT) in VOD_TYPE_MARKERS) return movie

        val url = entry.url.lowercase(Locale.ROOT)
        if (VOD_PATH_MARKERS.any { it in url }) return movie
        if (isLiveStreamUrl(url)) return live
        if (extensionOf(url) in VOD_EXTENSIONS) return movie
        return live
    }

    /**
     * Whether an already-lowercased URL points at a live endpoint: a live path
     * segment, or a streaming-manifest file named `index.*`.
     */
    fun isLiveStreamUrl(lowerUrl: String): Boolean {
        if (LIVE_PATH_MARKERS.any { it in lowerUrl }) return true
        return fileNameOf(lowerUrl).startsWith("index.")
    }

    private fun fileNameOf(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        return path.substring(path.lastIndexOf('/') + 1)
    }

    private fun extensionOf(url: String): String? {
        val file = fileNameOf(url)
        val dot = file.lastIndexOf('.')
        if (dot < 0 || dot == file.length - 1) return null
        return file.substring(dot + 1)
    }

    data class EpisodeInfo(
        val series: String,
        val season: Int,
        val episode: Int,
        val title: String,
    )

    /**
     * Splits a title around its first season/episode token: the text before
     * it is the series, the text after it the episode title.
     *
     * Null when there is no token, or when nothing precedes it — without a
     * series name there is nothing to group the episode under.
     */
    fun episodeInfo(title: String): EpisodeInfo? {
        val match = EPISODE_TOKEN.find(title) ?: return null
        val series = title.substring(0, match.range.first).trimAroundToken()
        if (series.isEmpty()) return null

        val g = match.groupValues
        val season = (g[1].ifEmpty { g[3] }).toIntOrNull() ?: return null
        val episode = (g[2].ifEmpty { g[4] }).toIntOrNull() ?: return null
        val episodeTitle = title.substring(match.range.last + 1).trimAroundToken()

        return EpisodeInfo(series, season, episode, episodeTitle)
    }
}

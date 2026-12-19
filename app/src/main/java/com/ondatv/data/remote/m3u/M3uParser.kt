// Rewritten for OndaTV with reference to OpenTV
// (https://github.com/opentvproject/opentv), Copyright (C) 2026 The OpenTV
// Contributors, GPL-3.0-or-later. Format behaviour follows the public
// extended-M3U conventions (#EXTM3U / #EXTINF / #EXTGRP, tvg-* attributes).
package com.ondatv.data.remote.m3u

/** Attributes carried on the playlist's `#EXTM3U` line. */
data class M3uHeader(
    /** XMLTV guide address from `url-tvg`, or `x-tvg-url` when that is absent. */
    val epgUrl: String? = null,
)

/** One playlist entry: the `#EXTINF` metadata and the stream URL under it. */
data class M3uEntry(
    val name: String,
    val url: String,
    val tvgId: String? = null,
    val logo: String? = null,
    val group: String? = null,
    /**
     * The entry's `type="…"` attribute (`video`, `movie`, …) when present.
     * Some providers serve live and on-demand content from identical URL
     * shapes, and this is then the only thing telling them apart.
     */
    val type: String? = null,
)

/**
 * Line-streaming reader for extended M3U playlists.
 *
 * The playlist is consumed as a [Sequence] of lines and entries leave in
 * batches, so memory use is bounded by the batch size rather than by the file:
 * provider exports can run to hundreds of megabytes, far beyond the heap of a
 * low-end TV box.
 *
 * Tolerance rules:
 *  - Directive names (`#EXTINF`, `#EXTGRP`, `#EXTM3U`) are matched
 *    case-insensitively; attribute keys are matched exactly as written, and
 *    attribute values are kept untrimmed.
 *  - A directive this reader does not use (`#EXTVLCOPT`, `#KODIPROP`, plain
 *    comments) is ignored and leaves the pending `#EXTINF` in place for the
 *    URL that follows.
 *  - A URL line without a preceding `#EXTINF` is still an entry, named after
 *    its file, so plain (non-extended) M3U lists import too. An `#EXTINF`
 *    entry with neither a display name nor `tvg-name` is named by its whole
 *    URL.
 */
object M3uParser {

    /** Entries per [parse] callback. */
    const val DEFAULT_BATCH_SIZE: Int = 2_000

    private const val EXTINF = "#EXTINF:"
    private const val EXTGRP = "#EXTGRP:"

    /**
     * Reads [lines] and returns how many entries were produced.
     *
     * [onHeader] fires at most once, for the first `#EXTM3U` line. [onBatch]
     * receives a fresh list each time [batchSize] entries have accumulated,
     * and once more at the end for whatever is left.
     */
    inline fun parse(
        lines: Sequence<String>,
        batchSize: Int = DEFAULT_BATCH_SIZE,
        onHeader: (M3uHeader) -> Unit = {},
        onBatch: (List<M3uEntry>) -> Unit,
    ): Int {
        val pending = ArrayList<M3uEntry>(batchSize)
        var count = 0
        var headerSeen = false
        var info: ExtInf? = null
        var groupDirective: String? = null

        var first = true
        for (raw in lines) {
            // A byte-order mark before `#EXTM3U` would otherwise hide the
            // header (and its guide URL) from the directive match.
            val line = (if (first) raw.removePrefix("\uFEFF") else raw).trim()
            first = false
            if (line.isEmpty()) continue

            if (line[0] == '#') {
                when {
                    isDirective(line, "#EXTINF:") -> info = parseExtInf(line)
                    // A running group for the entries below it, used by
                    // playlists that do not put `group-title` on each entry.
                    isDirective(line, "#EXTGRP:") ->
                        groupDirective = line.substring("#EXTGRP:".length).trim().ifEmpty { null }
                    isDirective(line, "#EXTM3U") -> if (!headerSeen) {
                        headerSeen = true
                        onHeader(parseHeader(line))
                    }
                }
                continue
            }

            val meta = info
            info = null
            if (meta == null && !line.contains("://")) continue

            pending += M3uEntry(
                name = if (meta == null) fallbackName(line) else meta.name.ifEmpty { meta.tvgName ?: line },
                url = line,
                tvgId = meta?.tvgId,
                logo = meta?.logo,
                group = meta?.group ?: groupDirective,
                type = meta?.type,
            )
            count++
            if (pending.size >= batchSize) {
                onBatch(ArrayList(pending))
                pending.clear()
            }
        }

        if (pending.isNotEmpty()) onBatch(ArrayList(pending))
        return count
    }

    /** Whether [line] starts with [tag], ignoring case, without allocating. */
    fun isDirective(line: String, tag: String): Boolean =
        line.regionMatches(0, tag, 0, tag.length, ignoreCase = true)

    /** A display name for an entry with no metadata: the URL's file name, minus extension. */
    fun fallbackName(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val file = path.substring(path.lastIndexOf('/') + 1)
        val dot = file.lastIndexOf('.')
        val stem = if (dot >= 0) file.substring(0, dot) else file
        return stem.ifEmpty { url }
    }

    /** The parts of an `#EXTINF` line this app uses. */
    data class ExtInf(
        val name: String,
        val tvgId: String? = null,
        val tvgName: String? = null,
        val logo: String? = null,
        val group: String? = null,
        val type: String? = null,
    )

    /**
     * Reads `#EXTINF:<duration> key="value" …,<display name>`.
     *
     * The display name begins after the first comma that is not inside a
     * quoted attribute value, so `group-title="Sport, Live"` stays an
     * attribute and a name such as `News, Weather` keeps its comma.
     */
    fun parseExtInf(line: String): ExtInf {
        val body = line.substring(EXTINF.length)
        val (attrs, end) = scanAttributes(body)
        val nameStart = body.indexOf(',', end)
        val name = if (nameStart < 0) "" else body.substring(nameStart + 1).trim()

        fun attr(key: String) = attrs[key]?.ifEmpty { null }

        return ExtInf(
            name = name,
            tvgId = attr("tvg-id"),
            tvgName = attr("tvg-name"),
            logo = attr("tvg-logo"),
            group = attr("group-title"),
            type = attr("type"),
        )
    }

    /** Reads the guide address off an `#EXTM3U` line (the whole line is scanned). */
    fun parseHeader(line: String): M3uHeader {
        val attrs = scanAttributes(line).first
        val raw = attrs["url-tvg"]?.ifEmpty { null }
            ?: attrs["x-tvg-url"]?.ifEmpty { null }
        return M3uHeader(epgUrl = raw?.let(::firstGuideUrl))
    }

    /**
     * The first `http(s)` address in a guide attribute, which some providers
     * fill with a comma-separated list (`url-tvg="http://a.xml,http://b.xml"`).
     * A value with no such address is returned as written.
     */
    fun firstGuideUrl(value: String): String =
        value.split(',')
            .map { it.trim() }
            .firstOrNull {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }
            ?: value

    /**
     * Collects `key="value"` and bare `key=value` attributes from [text].
     *
     * Keys are kept exactly as written (case-sensitive). The scan ends at the first comma found outside a
     * quoted value — on an `#EXTINF` line, the start of the display name —
     * and the returned index is where it ended, so a name like `Sky F1=HD`
     * never contributes an attribute.
     *
     * A single forward pass with no regular expression: this runs once per
     * entry, and a large playlist has over a million of them.
     */
    fun scanAttributes(text: String): Pair<Map<String, String>, Int> {
        val attrs = HashMap<String, String>(8)
        val n = text.length
        var i = 0
        var keyStart = -1

        while (i < n) {
            val c = text[i]
            when {
                c == ',' -> break

                c == '=' -> {
                    val key = if (keyStart >= 0) text.substring(keyStart, i) else ""
                    keyStart = -1
                    i++
                    if (i >= n) break
                    if (text[i] == '"') {
                        val close = text.indexOf('"', i + 1)
                        if (close < 0) break
                        if (key.isNotEmpty()) attrs[key] = text.substring(i + 1, close)
                        i = close + 1
                    } else {
                        val start = i
                        while (i < n && text[i] != ',' && !text[i].isWhitespace()) i++
                        if (key.isNotEmpty() && i > start) attrs[key] = text.substring(start, i)
                    }
                    continue
                }

                c.isLetterOrDigit() || c == '-' || c == '_' -> if (keyStart < 0) keyStart = i

                else -> keyStart = -1
            }
            i++
        }
        return attrs to i
    }
}

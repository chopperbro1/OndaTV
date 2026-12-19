package com.ondatv.data.remote.metadata

/** What a metadata service could tell us about one title. */
data class RemoteMetadata(
    val remoteId: String,
    val title: String,
    val overview: String?,
    val posterUrl: String?,
    val backdropUrl: String?,
    val rating: Double?,
    val year: String?,
    val genres: String?,
)

/**
 * Turns a provider's stream name into something a metadata service can match.
 *
 * IPTV catalogues are built from file names, so a title arrives looking like
 * `EN - The.Matrix.1999.1080p.BluRay.x264-GROUP [MULTI]`. Searching TMDB for
 * that returns nothing at all, and the viewer sees "no description" for a film
 * the service knows perfectly well.
 *
 * The cleanup is deliberately conservative. Anything it cannot confidently
 * identify as noise is left alone, because a wrong guess that removes a real
 * word ("Alien 3" → "Alien") matches the wrong title and shows the viewer a
 * confidently incorrect description, which is worse than none.
 */
object TitleCleaner {

    /**
     * Country and language prefixes: `EN - `, `US | `, `[FR] `, `AR: `.
     *
     * The separator must be spaced, or bracketed, which is the whole reason
     * this pattern is as fussy as it is: a looser `[A-Z]{2,4}[-|:]` also
     * matches the start of `WALL-E`, and silently turns that title into `E`.
     * Real prefixes are written with a space; hyphenated words are not.
     */
    private val LEADING_TAG = Regex(
        """^\s*(?:[\[(][A-Z]{2,4}[\])]\s+|[A-Z]{2,4}\s+[-|:]\s+|[A-Z]{2,4}:\s+)"""
    )

    /** Quality, source and codec noise, from the first match to the end. */
    private val NOISE = Regex(
        """[\s.\-_(\[]+(?:
            \d{3,4}[pi]|4K|UHD|HDR10?|HDR|SDR|DV|HEVC|[hx]\.?26[45]|AV1|
            WEB[-.]?DL|WEBRip|WEB|BluRay|BRRip|BDRip|HDRip|DVDRip|DVDScr|
            CAM|TS|TC|HDTV|PDTV|REMUX|PROPER|REPACK|EXTENDED|UNRATED|
            DUAL|MULTI|SUBBED|DUBBED|AAC\d?|AC3|DTS(?:[-.]HD)?|DDP?\d?(?:\.\d)?|
            Atmos|TrueHD|\d{1,2}CH
        )\b.*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.COMMENTS)
    )

    /** A bracketed suffix: `[MULTI]`, `(2019)` is handled separately. */
    private val TRAILING_BRACKETS = Regex("""\s*[\[(][^\])]*[\])]\s*$""")

    /** A four-digit year, wherever it sits. */
    private val YEAR = Regex("""(?:^|[\s.\-_(\[])((?:19|20)\d{2})(?:[\s.\-_)\]]|$)""")

    /** A parenthesised year: `Barbie (2023)`. Always a release year. */
    private val BRACKETED_YEAR = Regex("""\s*[(\[](?:19|20)\d{2}[)\]]""")

    /** A trailing season or episode marker: `S02`, `S02E05`. */
    private val TRAILING_SEASON = Regex("""\s+S\d{1,2}(\s*E\d{1,3})?\s*$""", RegexOption.IGNORE_CASE)

    private val SPACE_RUN = Regex("""\s{2,}""")

    /** Every standalone four-digit year, matches allowed to share separators. */
    private val YEAR_CANDIDATE = Regex("""(?:(?<=[\s.\-_(\[])|^)((?:19|20)\d{2})(?=[\s.\-_)\]]|$)""")

    /** A year in brackets anywhere: `(2017)`, `[2019]`. */
    private val ANY_BRACKETED_YEAR = Regex("""[(\[]((?:19|20)\d{2})[)\]]""")

    /**
     * The release year in [raw], if it carries one.
     *
     * Used to narrow a search: two films share a title far more often than two
     * films share a title and a release year — which also means a wrong year
     * finds nothing, so this only answers when it is fairly sure:
     *  - a bracketed year is always the release year (`1917 (2019)`);
     *  - otherwise the last year with more of the name after it
     *    (`Dune.2021.1080p`), as release junk follows the year;
     *  - a year that ends the name, or is the whole of it, is taken to be
     *    part of the title (`Blade Runner 2049`, `1917`), and gives null.
     */
    fun year(raw: String): String? {
        ANY_BRACKETED_YEAR.findAll(raw).lastOrNull()?.let { return it.groupValues[1] }
        return YEAR_CANDIDATE.findAll(raw)
            .lastOrNull { match -> raw.substring(match.range.last + 1).any { it.isLetterOrDigit() } }
            ?.groupValues?.get(1)
    }

    /**
     * Removes a year that has more of the name after it, and leaves one that
     * ends the title.
     */
    private fun stripInteriorYear(text: String): String {
        val match = YEAR.find(text) ?: return text
        val tail = text.substring(match.range.last + 1)
        // Anything but separators after the year means the year was in the
        // middle of the name, so it is release noise rather than part of it.
        val hasContentAfter = tail.any { it.isLetterOrDigit() }
        if (!hasContentAfter) return text
        return text.removeRange(match.groups[1]!!.range)
    }

    /** [raw] reduced to something worth searching for. */
    fun clean(raw: String): String {
        var text = raw.trim()
        text = LEADING_TAG.replace(text, "")
        text = BRACKETED_YEAR.replace(text, "")
        // The year is dropped *before* the noise, while there is still
        // something after it to judge by. A year with more of the name behind
        // it is a release year ("The.Matrix.1999.1080p"); a year that ends the
        // title may well be part of it ("Blade Runner 2049"), and removing
        // that searches for the wrong film. After noise removal every year
        // looks trailing, so this cannot be done later.
        text = stripInteriorYear(text)
        text = NOISE.replace(text, "")
        text = TRAILING_BRACKETS.replace(text, "")
        // Separators only become spaces once the noise is gone, so that the
        // patterns above can rely on dots still being there.
        text = text.replace('.', ' ').replace('_', ' ')
        // A trailing season or episode marker: the series search wants the
        // show, not the episode.
        text = text.replace(TRAILING_SEASON, "")
        text = text.replace(SPACE_RUN, " ")
        text = text.trim().trim('-', '|', ':', ' ')
        // If cleaning emptied the string, the original is all there is.
        return text.ifBlank { raw.trim() }
    }
}

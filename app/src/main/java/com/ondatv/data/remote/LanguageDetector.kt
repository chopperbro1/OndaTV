package com.ondatv.data.remote

import java.util.Locale

/**
 * Works out which language a title is in, from the text the provider gave it.
 *
 * Most IPTV catalogues carry no language field at all, so the language has to
 * be read off the name — which providers write as a leading tag: `UK| BBC 1
 * HD`, `AR| BEIN SPORTS`, `|EN| DRAMA`, `[FR] ...`. Detection is deliberately
 * conservative. A tag that is not a recognised country or language code is
 * dropped rather than guessed, because a wrong guess hides titles the viewer
 * would have wanted: `NO EVENT STREAMING NOW` is not Norwegian, and guessing
 * "no" there would file an English-language placeholder under Norway.
 *
 * Everything unrecognised returns null, which the filter reads as *untagged*
 * and leaves to the viewer's "include untagged" choice rather than dropping
 * silently.
 */
object LanguageDetector {

    /**
     * A leading language or country tag, if the string carries one.
     *
     * Three shapes are accepted, all of them real panel conventions:
     * bracketed (`[FR] `, `(ES) `), bar-delimited on either side (`|EN| DRAMA`,
     * `UK| NEWS`) and separated by a dash or colon (`FR - Dune`, `US | ESPN`).
     * Every shape demands a separator, which is what keeps ordinary words out:
     * `NO EVENT STREAMING NOW` is not Norwegian, `ITV` is not Italian and
     * `WALL-E` is not two letters followed by a hyphen. Guessing here would
     * file titles under a language they are not in, and a filter that hides
     * what the viewer wanted is worse than one that shows a little too much.
     */
    private val LEADING_TAG = Regex(
        """^\s*(?:\|\s*)?(?:\[([A-Za-z]{2,5})\]|\(([^)]{2,5})\)|([A-Za-z]{2,5})\s*[|\-:])""",
    )

    /**
     * Country codes seen on panels, mapped to the language they are broadcast
     * in. Checked *before* [LANGUAGE_CODES], because several tokens are both:
     * `UK` is Ukrainian as a language code and the United Kingdom as a country
     * one, and on an IPTV panel it means the latter almost every time — filing
     * a viewer's BBC channels under Ukrainian would be nonsense.
     */
    private val COUNTRY_LANGUAGE = mapOf(
        "GB" to "en", "UK" to "en", "US" to "en", "AU" to "en", "IE" to "en",
        "CA" to "en", "NZ" to "en", "PH" to "en",
        "FR" to "fr", "BE" to "fr", "CH" to "fr",
        "DE" to "de", "AT" to "de",
        // `AR` is genuinely ambiguous: Argentina, or Arabic. This provider uses
        // it for Arabic (`AR| BEIN SPORTS`, `AR| AL SAHAAARAA`, `AR| PANORAMA
        // FM`), so it is read that way here; the rest of the Spanish-speaking
        // countries are still listed below. A panel tagging Argentina this way
        // loses the distinction, and being wrong hides titles from the viewer
        // who wanted them either way round.
        "AR" to "ar",
        "ES" to "es", "MX" to "es", "CL" to "es", "CO" to "es",
        "PE" to "es", "VE" to "es", "EC" to "es", "UY" to "es",
        "IT" to "it", "PT" to "pt", "BR" to "pt",
        "NL" to "nl", "TR" to "tr", "RU" to "ru", "PL" to "pl",
        "SE" to "sv", "DK" to "da", "NO" to "no", "FI" to "fi",
        "GR" to "el", "IL" to "he", "IR" to "fa", "IN" to "hi",
        "PK" to "ur", "CN" to "zh", "TW" to "zh", "HK" to "zh",
        "JP" to "ja", "KR" to "ko", "TH" to "th", "VN" to "vi",
        "ID" to "id", "MY" to "ms",
        "SA" to "ar", "AE" to "ar", "EG" to "ar", "QA" to "ar",
        "MA" to "ar", "DZ" to "ar", "TN" to "ar", "LB" to "ar",
        "JO" to "ar", "IQ" to "ar", "KW" to "ar",
        // Ukrainian, spelled the way a country code rather than a language code
        // is spelled on a panel.
        "UA" to "uk",
    )

    /**
     * ISO 639-1 codes treated as languages rather than countries. Deliberately
     * excludes anything a country code also claims (`uk` above), so a country
     * reading always wins.
     */
    private val LANGUAGE_CODES = setOf(
        "en", "fr", "de", "es", "it", "pt", "nl", "ru", "tr", "ar", "he",
        "fa", "hi", "ur", "zh", "ja", "ko", "th", "vi", "id", "ms", "pl",
        "sv", "da", "no", "fi", "el", "cs", "hu", "ro", "bg",
    )

    /**
     * The language of [name], falling back to [category] when the name carries
     * none. Panels often tag whole categories instead of individual channels
     * (`|EN| DRAMA`), so both are worth reading.
     *
     * Returns a lowercase ISO 639-1 code, or null when nothing recognisable is
     * found.
     */
    fun detect(name: String?, category: String?): String? =
        fromText(name) ?: fromText(category)

    /** The language [text] declares, or null. */
    fun fromText(text: String?): String? {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val match = LEADING_TAG.find(trimmed) ?: return null
        // Whichever group matched; only one can be non-null.
        val raw = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: return null
        // Root locale: under a Turkish default, `uppercase()` turns `it` into
        // `İT`, which no table entry matches, and every Italian, Indian or
        // Finnish tag would silently read as untagged.
        val upper = raw.uppercase(Locale.ROOT)
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            COUNTRY_LANGUAGE.containsKey(upper) -> COUNTRY_LANGUAGE[upper]
            LANGUAGE_CODES.contains(lower) -> lower
            else -> null
        }
    }
}
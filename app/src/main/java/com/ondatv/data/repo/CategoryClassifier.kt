package com.ondatv.data.repo

import java.text.Normalizer
import java.util.Locale

/**
 * The generalized buckets a raw provider live category ("AR| BEIN SPORTS",
 * "24/7 KIDS/FAMILY", …) is filed under for the bucket filter.
 *
 * Eleven buckets, in display order. [OTHER] is both a real bucket (platform
 * rows like TUBI, adult rows) and the fallback for anything unrecognized.
 */
enum class LiveBucket(val label: String) {
    NEWS("News"),
    SPORTS("Sports"),
    MOVIES("Movies"),
    KIDS("Kids"),
    ENTERTAINMENT("Entertainment"),
    DOCUMENTARY("Documentary"),
    MUSIC("Music"),
    COOKING("Cooking"),
    RELIGIOUS("Religious"),
    GENERAL("General"),
    OTHER("Other"),
}

/**
 * Maps a provider category name to a [LiveBucket] by keyword.
 *
 * Derived at read time from the category name — no stored column, so no
 * Room migration and new providers' categories classify as soon as they
 * sync. Names arrive in many languages ("Noticias", "Actualités",
 * "Nachrichten", "Спорт"), so matching is on accent-folded tokens:
 * "Películas" and "Peliculas" are the same token.
 *
 * Precedence is the whole design: the first bucket in [PRECEDENCE] with a
 * matching keyword wins, which is what files "Kids Movies" under Kids,
 * "Sports Entertainment" under Sports and "General Entertainment" under
 * Entertainment rather than under the vaguer bucket.
 */
object CategoryClassifier {

    private val PRECEDENCE = listOf(
        LiveBucket.KIDS,
        LiveBucket.SPORTS,
        LiveBucket.NEWS,
        LiveBucket.DOCUMENTARY,
        LiveBucket.MUSIC,
        LiveBucket.COOKING,
        LiveBucket.RELIGIOUS,
        LiveBucket.MOVIES,
        LiveBucket.ENTERTAINMENT,
        LiveBucket.GENERAL,
    )

    private val PHRASES = mapOf(
        "nat geo" to LiveBucket.DOCUMENTARY,
    )

    private val KEYWORDS: Map<LiveBucket, List<String>> = mapOf(
        LiveBucket.NEWS to listOf(
            "news", "noticias", "noticiario", "actualidad", "actualites", "informacion",
            "informacao", "info", "nachrichten", "novosti", "vijesti", "вести", "cnn", "breaking",
        ),
        LiveBucket.SPORTS to listOf(
            "sport", "sports", "deportes", "deporte", "esportes", "esporte", "eurosport",
            "bein", "calcio", "fussball", "футбол", "спорт",
        ),
        LiveBucket.MOVIES to listOf(
            "movie", "movies", "pelicula", "peliculas", "cinema", "cine", "filme", "filmes",
            "film", "films", "filmy", "hollywood", "кино", "фильм", "филмови",
        ),
        LiveBucket.KIDS to listOf(
            "kids", "kid", "children", "child", "infantil", "jeunesse", "enfants", "enfant",
            "kinder", "djeca", "deca", "junior", "family", "familia", "famille", "cartoon",
            "дети",
        ),
        LiveBucket.ENTERTAINMENT to listOf(
            "entertain", "entertainment", "entretenimiento", "divertissement", "unterhaltung",
            "zabava", "забавн",
        ),
        LiveBucket.DOCUMENTARY to listOf(
            "document", "documentary", "documentaries", "documentaire", "documentaires",
            "documentarios", "doku", "discovery", "nature",
        ),
        LiveBucket.MUSIC to listOf(
            "music", "musica", "musique", "musik", "muzika", "музика", "mtv", "musical",
        ),
        LiveBucket.COOKING to listOf(
            "cook", "cooking", "cuisine", "cocina", "culinaria", "kochen", "koch", "kuhanje",
            "food", "chef",
        ),
        LiveBucket.RELIGIOUS to listOf(
            "religi", "religious", "religion", "christian", "cristiano", "cristiana", "gospel",
            "faith", "church", "igreja",
        ),
        LiveBucket.GENERAL to listOf(
            "general", "generale", "generalista", "geral",
        ),
    )

    fun bucketFor(categoryName: String): LiveBucket {
        val normalized = normalize(categoryName)
        for ((phrase, bucket) in PHRASES) {
            if (phrase in normalized) return bucket
        }
        val tokens = normalized.split(TOKEN_SEPARATOR).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return LiveBucket.OTHER
        for (bucket in PRECEDENCE) {
            val keywords = KEYWORDS[bucket].orEmpty()
            if (keywords.any { keyword -> tokens.any { matches(it, keyword) } }) return bucket
        }
        return LiveBucket.OTHER
    }

    /**
     * Exact token, its simple plural, a word ending in the keyword
     * ("eurosport"), or — for distinctive stems of six-plus letters —
     * containing it ("documentaries" contains "document").
     */
    private fun matches(token: String, keyword: String): Boolean =
        token == keyword ||
            token == keyword + "s" ||
            (keyword.length >= 5 && token.endsWith(keyword)) ||
            (keyword.length >= 6 && token.contains(keyword))

    /**
     * Lowercase (root locale, so Turkish dotted I does not manufacture
     * tokens) and fold accents away: NFD decomposition, then drop the
     * combining marks. Cyrillic and other scripts pass through untouched.
     */
    private fun normalize(name: String): String {
        val decomposed = Normalizer.normalize(name, Normalizer.Form.NFD)
        val folded = decomposed.replace(COMBINING_MARKS, "")
        return folded.lowercase(Locale.ROOT)
    }

    // Compiled once: the rail classifies every category whenever the list
    // changes, and the bucket filter does again on every page load.
    private val TOKEN_SEPARATOR = Regex("[^\\p{L}\\p{N}]+")
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
}

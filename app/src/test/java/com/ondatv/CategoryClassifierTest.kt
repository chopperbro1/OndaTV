package com.ondatv

import com.ondatv.data.repo.CategoryClassifier
import com.ondatv.data.repo.LiveBucket
import org.junit.Assert.assertEquals
import org.junit.Test

class CategoryClassifierTest {

    private fun bucket(name: String) = CategoryClassifier.bucketFor(name)

    @Test
    fun `fake panel categories map to their obvious buckets`() {
        assertEquals(LiveBucket.NEWS, bucket("UK| NEWS"))
        assertEquals(LiveBucket.SPORTS, bucket("AR| BEIN SPORTS"))
        assertEquals(LiveBucket.MOVIES, bucket("FR| CINEMA"))
        assertEquals(LiveBucket.NEWS, bucket("FR| INFO"))
        assertEquals(LiveBucket.KIDS, bucket("24/7 KIDS/FAMILY"))
        assertEquals(LiveBucket.DOCUMENTARY, bucket("DOCUMENTARY"))
        assertEquals(LiveBucket.ENTERTAINMENT, bucket("UK| ENTERTAINMENT"))
        assertEquals(LiveBucket.OTHER, bucket("US| LOCAL ABC"))
        assertEquals(LiveBucket.OTHER, bucket("TR| ULUSAL"))
    }

    @Test
    fun `english provider names`() {
        assertEquals(LiveBucket.SPORTS, bucket("Sky Sports F1"))
        assertEquals(LiveBucket.SPORTS, bucket("Eurosport 1"))
        assertEquals(LiveBucket.SPORTS, bucket("Sports Entertainment"))
        assertEquals(LiveBucket.NEWS, bucket("CNN International"))
        assertEquals(LiveBucket.NEWS, bucket("News 24/7"))
        assertEquals(LiveBucket.MOVIES, bucket("4K Movies"))
        assertEquals(LiveBucket.MOVIES, bucket("HBO Movies"))
        assertEquals(LiveBucket.KIDS, bucket("Kids Movies"))
        assertEquals(LiveBucket.KIDS, bucket("Disney Junior"))
        assertEquals(LiveBucket.DOCUMENTARY, bucket("Nat Geo Wild"))
        assertEquals(LiveBucket.DOCUMENTARY, bucket("Discovery Channel"))
        assertEquals(LiveBucket.MUSIC, bucket("MTV Music"))
        assertEquals(LiveBucket.COOKING, bucket("Cooking Channel"))
        assertEquals(LiveBucket.COOKING, bucket("Food Network"))
        assertEquals(LiveBucket.RELIGIOUS, bucket("Christian Channel"))
        assertEquals(LiveBucket.GENERAL, bucket("General"))
        assertEquals(LiveBucket.ENTERTAINMENT, bucket("General Entertainment"))
    }

    @Test
    fun `spanish names classify by keyword, accents aside`() {
        assertEquals(LiveBucket.SPORTS, bucket("Deportes"))
        assertEquals(LiveBucket.NEWS, bucket("Noticias 24h"))
        assertEquals(LiveBucket.MOVIES, bucket("Películas"))
        assertEquals(LiveBucket.KIDS, bucket("Infantil"))
        assertEquals(LiveBucket.ENTERTAINMENT, bucket("Entretenimiento"))
        assertEquals(LiveBucket.DOCUMENTARY, bucket("Documentales"))
        assertEquals(LiveBucket.MUSIC, bucket("Música"))
        assertEquals(LiveBucket.COOKING, bucket("Cocina"))
    }

    @Test
    fun `french names`() {
        assertEquals(LiveBucket.MOVIES, bucket("Cinéma"))
        assertEquals(LiveBucket.KIDS, bucket("Jeunesse"))
        assertEquals(LiveBucket.ENTERTAINMENT, bucket("Divertissement"))
        assertEquals(LiveBucket.DOCUMENTARY, bucket("Documentaires"))
        assertEquals(LiveBucket.NEWS, bucket("Actualités"))
        assertEquals(LiveBucket.MUSIC, bucket("Musique"))
        assertEquals(LiveBucket.COOKING, bucket("Cuisine"))
    }

    @Test
    fun `portuguese and german names`() {
        assertEquals(LiveBucket.SPORTS, bucket("Esportes"))
        assertEquals(LiveBucket.NEWS, bucket("Notícias"))
        assertEquals(LiveBucket.NEWS, bucket("Nachrichten"))
        assertEquals(LiveBucket.KIDS, bucket("Kinder"))
        assertEquals(LiveBucket.MUSIC, bucket("Musik"))
    }

    @Test
    fun `slavic names including cyrillic`() {
        assertEquals(LiveBucket.NEWS, bucket("Novosti"))
        assertEquals(LiveBucket.SPORTS, bucket("Спорт"))
        assertEquals(LiveBucket.MUSIC, bucket("Muzika"))
        assertEquals(LiveBucket.KIDS, bucket("Djeca"))
    }

    @Test
    fun `platforms and unknowns fall to other`() {
        assertEquals(LiveBucket.OTHER, bucket("TUBI"))
        assertEquals(LiveBucket.OTHER, bucket("XXX Adult"))
        assertEquals(LiveBucket.OTHER, bucket(""))
        assertEquals(LiveBucket.MOVIES, bucket("Plex Movies"))
    }

    @Test
    fun `precedence puts kids and sports ahead of movies and entertainment`() {
        assertEquals(LiveBucket.KIDS, bucket("Family Movies"))
        assertEquals(LiveBucket.SPORTS, bucket("Sports Movies"))
        assertEquals(LiveBucket.NEWS, bucket("Movie News"))
    }
}

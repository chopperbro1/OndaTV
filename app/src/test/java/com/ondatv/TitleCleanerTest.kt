package com.ondatv

import com.ondatv.data.remote.metadata.TitleCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The cleanup that decides whether a title matches anything at all.
 *
 * These are the shapes real Xtream panels serve. The last few guard the
 * opposite failure — a title that is already clean, or that contains a word
 * the patterns could mistake for noise, must come back untouched.
 */
class TitleCleanerTest {

    @Test
    fun `strips release junk`() {
        assertEquals("The Matrix", TitleCleaner.clean("The.Matrix.1999.1080p.BluRay.x264-GROUP"))
    }

    @Test
    fun `strips a language prefix`() {
        assertEquals("Dune Part Two", TitleCleaner.clean("EN - Dune Part Two"))
        assertEquals("Oppenheimer", TitleCleaner.clean("[FR] Oppenheimer"))
    }

    @Test
    fun `strips a trailing bracket tag`() {
        assertEquals("Interstellar", TitleCleaner.clean("Interstellar [MULTI]"))
    }

    @Test
    fun `strips a bare year`() {
        assertEquals("Barbie", TitleCleaner.clean("Barbie (2023)"))
    }

    @Test
    fun `strips a season marker from a series name`() {
        assertEquals("Severance", TitleCleaner.clean("Severance S02"))
        assertEquals("The Bear", TitleCleaner.clean("The Bear S03E01"))
    }

    @Test
    fun `finds the year when there is one`() {
        assertEquals("1999", TitleCleaner.year("The.Matrix.1999.1080p"))
        assertEquals("2023", TitleCleaner.year("Barbie (2023)"))
    }

    @Test
    fun `reports no year when there is none`() {
        assertNull(TitleCleaner.year("Severance"))
    }

    @Test
    fun `does not mistake a number in the title for a year`() {
        // 2012 the film, not 2012 the release year — but either reading gives
        // the same search, so what matters is that the title is not emptied.
        assertEquals("Blade Runner 2049", TitleCleaner.clean("Blade Runner 2049"))
    }

    @Test
    fun `leaves a clean title alone`() {
        assertEquals("Alien 3", TitleCleaner.clean("Alien 3"))
        assertEquals("Se7en", TitleCleaner.clean("Se7en"))
        assertEquals("WALL-E", TitleCleaner.clean("WALL-E"))
    }

    @Test
    fun `never returns an empty string`() {
        // A name that is nothing but noise still has to search for something,
        // or the lookup silently does nothing.
        assertEquals("1080p", TitleCleaner.clean("1080p"))
    }

    @Test
    fun `a year that ends the name or is the name is part of the title`() {
        assertNull(TitleCleaner.year("Blade Runner 2049"))
        assertNull(TitleCleaner.year("1917"))
    }

    @Test
    fun `a bracketed year is preferred`() {
        assertEquals("2017", TitleCleaner.year("Blade Runner 2049 (2017)"))
        assertEquals("2019", TitleCleaner.year("1917 (2019)"))
        assertEquals("2019", TitleCleaner.year("1917 [2019] 1080p"))
    }

    @Test
    fun `the last year followed by release junk is the release year`() {
        assertEquals("2021", TitleCleaner.year("Dune.2021.1080p"))
        assertEquals("2019", TitleCleaner.year("1917.2019.1080p.BluRay"))
        assertEquals("2017", TitleCleaner.year("Blade.Runner.2049.2017.2160p"))
    }
}

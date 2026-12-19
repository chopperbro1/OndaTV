package com.ondatv

import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.repo.epgUrlAfterEdit
import org.junit.Assert.assertEquals
import org.junit.Test

/** Whether a stored guide URL survives an edit of the playlist it belongs to. */
class EpgUrlAfterEditTest {

    private val m3u = Playlist(
        id = 1, name = "M", kind = PlaylistKind.M3U,
        m3uUrl = "http://old/list", epgUrl = "http://old/guide",
    )
    private val xtream = Playlist(
        id = 2, name = "X", kind = PlaylistKind.XTREAM,
        serverUrl = "http://old", username = "u", password = "p", epgUrl = "http://old/derived",
    )

    // Stands in for XtreamUrls.xmltv, which needs android.net.Uri.
    private fun after(before: Playlist, next: Playlist, changed: Boolean = true) =
        epgUrlAfterEdit(before, next, changed) { "${it.serverUrl}/derived" }

    @Test
    fun `without a connection change the guide is as edited`() {
        for (before in listOf(m3u, xtream)) {
            assertEquals(before.epgUrl, after(before, before.copy(name = "N"), changed = false))
            assertEquals("http://e", after(before, before.copy(epgUrl = "http://e"), changed = false))
        }
    }

    @Test
    fun `a new M3U address clears the guide it did not touch`() {
        assertEquals("", after(m3u, m3u.copy(m3uUrl = "http://new/list")))
    }

    @Test
    fun `a guide entered together with a new M3U address is kept`() {
        val next = m3u.copy(m3uUrl = "http://new/list", epgUrl = "http://new/guide")
        assertEquals("http://new/guide", after(m3u, next))
        assertEquals("http://new/guide", after(m3u.copy(epgUrl = ""), next))
    }

    @Test
    fun `a new Xtream login clears only the guide derived from the old one`() {
        assertEquals("", after(xtream, xtream.copy(serverUrl = "http://new")))
        val custom = xtream.copy(epgUrl = "http://custom/guide")
        assertEquals("http://custom/guide", after(custom, custom.copy(serverUrl = "http://new")))
    }

    @Test
    fun `the kind before the edit decides when the kind changes`() {
        assertEquals("", after(m3u, m3u.copy(kind = PlaylistKind.XTREAM, serverUrl = "http://new")))
        assertEquals("", after(xtream, xtream.copy(kind = PlaylistKind.M3U, m3uUrl = "http://new")))
    }

    @Test
    fun `a blank guide stays blank`() {
        val blank = m3u.copy(epgUrl = "")
        assertEquals("", after(blank, blank.copy(m3uUrl = "http://new/list")))
    }
}

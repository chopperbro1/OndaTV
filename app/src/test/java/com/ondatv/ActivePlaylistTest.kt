package com.ondatv

import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.settings.activeIdAfterDelete
import com.ondatv.data.settings.resolveActivePlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which playlist the app opens on, and what deleting one does to that choice. */
class ActivePlaylistTest {

    private fun playlist(id: Long) = Playlist(id = id, name = "P$id", kind = PlaylistKind.M3U)
    private val all = listOf(playlist(1), playlist(2), playlist(3))

    @Test
    fun `the stored playlist opens while it exists`() {
        assertEquals(2L, resolveActivePlaylist(2, all)?.id)
    }

    @Test
    fun `without a usable choice the first one opens`() {
        assertEquals(1L, resolveActivePlaylist(null, all)?.id)
        assertEquals(1L, resolveActivePlaylist(99, all)?.id)
    }

    @Test
    fun `with no playlists nothing opens`() {
        assertNull(resolveActivePlaylist(null, emptyList()))
        assertNull(resolveActivePlaylist(2, emptyList()))
    }

    @Test
    fun `deleting the stored playlist moves on to the first one left`() {
        assertEquals(1L, activeIdAfterDelete(2, 2, all.filter { it.id != 2L }))
        assertEquals(2L, activeIdAfterDelete(1, 1, all.filter { it.id != 1L }))
        assertNull(activeIdAfterDelete(1, 1, emptyList()))
    }

    @Test
    fun `deleting another playlist keeps the choice`() {
        assertEquals(3L, activeIdAfterDelete(3, 1, all.filter { it.id != 1L }))
        assertNull(activeIdAfterDelete(null, 1, all.filter { it.id != 1L }))
    }
}

package com.ondatv

import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.remote.pairing.escapeHtml
import com.ondatv.data.remote.pairing.generatePairingCode
import com.ondatv.data.remote.pairing.isPairingCodeValid
import com.ondatv.data.remote.pairing.missingFieldMessage
import com.ondatv.data.remote.pairing.pairingFormHtml
import com.ondatv.data.remote.pairing.parseFormBody
import com.ondatv.data.remote.pairing.submissionFrom
import com.ondatv.ui.onboarding.OnboardingViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone entry form: decoding, mapping and the pairing code. */
class PairingFormTest {

    @Test
    fun `plus is a space and percent escapes are UTF-8`() {
        val fields = parseFormBody("name=My+TV&username=J%C3%BCrgen&password=a%2Bb%26c%3Dd%25")
        assertEquals("My TV", fields["name"])
        assertEquals("Jürgen", fields["username"])
        assertEquals("a+b&c=d%", fields["password"])
    }

    @Test
    fun `empty, valueless and repeated fields are handled`() {
        val fields = parseFormBody("&a=&b&c=1&c=2&d=x=y&")
        assertEquals(mapOf("a" to "", "b" to "", "c" to "1", "d" to "x=y"), fields)
        assertTrue(parseFormBody("").isEmpty())
    }

    @Test
    fun `a malformed escape is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { parseFormBody("a=%zz") }
        assertThrows(IllegalArgumentException::class.java) { parseFormBody("a=%4") }
    }

    @Test
    fun `without a playlist URL the submission is Xtream`() {
        val s = submissionFrom(
            mapOf("serverUrl" to " http://h:8080 ", "username" to "u", "password" to "p", "m3uUrl" to "  ")
        )
        assertEquals(PlaylistKind.XTREAM, s.kind)
        assertEquals("http://h:8080", s.serverUrl)
        assertEquals("u", s.username)
        assertEquals("p", s.password)
        assertNull(missingFieldMessage(s))
    }

    @Test
    fun `a playlist URL makes it M3U even with a server URL`() {
        val s = submissionFrom(
            mapOf("serverUrl" to "http://h", "m3uUrl" to "http://h/get.php", "epgUrl" to "http://h/epg")
        )
        assertEquals(PlaylistKind.M3U, s.kind)
        assertEquals("http://h/get.php", s.m3uUrl)
        assertEquals("http://h/epg", s.epgUrl)
        assertNull(missingFieldMessage(s))
    }

    @Test
    fun `an incomplete Xtream login is reported`() {
        assertNotNull(missingFieldMessage(submissionFrom(emptyMap())))
        assertNotNull(missingFieldMessage(submissionFrom(mapOf("serverUrl" to "h"))))
        assertNotNull(
            missingFieldMessage(submissionFrom(mapOf("serverUrl" to "h", "username" to "u")))
        )
    }

    @Test
    fun `backup lines become the list the on-screen field parses`() {
        val fields = parseFormBody("backups=http%3A%2F%2Fa%0D%0A%0D%0A+http%3A%2F%2Fb%2Chttp%3A%2F%2Fc")
        val backups = submissionFrom(fields).backupUrls
        assertEquals("http://a, http://b, http://c", backups)
        assertEquals(
            listOf("http://a", "http://b", "http://c"),
            OnboardingViewModel.parseBackupUrls(backups),
        )
    }

    @Test
    fun `only the exact code is accepted, however it is grouped`() {
        assertTrue(isPairingCodeValid("012345", "012345"))
        assertTrue(isPairingCodeValid(" 012 345 ", "012345"))
        assertTrue(isPairingCodeValid("012-345", "012345"))
        assertFalse(isPairingCodeValid("12345", "012345"))
        assertFalse(isPairingCodeValid("012346", "012345"))
        assertFalse(isPairingCodeValid("0123456", "012345"))
        assertFalse(isPairingCodeValid("", "012345"))
        assertFalse(isPairingCodeValid("", ""))
    }

    @Test
    fun `generated codes are always six digits`() {
        repeat(1_000) { assertTrue(generatePairingCode().matches(Regex("[0-9]{6}"))) }
    }

    @Test
    fun `metadata keys are trimmed and do not affect kind selection`() {
        val xtream = submissionFrom(
            mapOf(
                "serverUrl" to "http://h:8080",
                "username" to "u",
                "password" to "p",
                "tmdbKey" to "  tmdb-secret  ",
                "tvdbKey" to "\ttvdb-secret\n",
            )
        )
        assertEquals(PlaylistKind.XTREAM, xtream.kind)
        assertEquals("tmdb-secret", xtream.tmdbKey)
        assertEquals("tvdb-secret", xtream.tvdbKey)

        val m3u = submissionFrom(
            mapOf(
                "m3uUrl" to "http://h/get.php",
                "tmdbKey" to " k1 ",
                "tvdbKey" to " k2 ",
            )
        )
        assertEquals(PlaylistKind.M3U, m3u.kind)
        assertEquals("k1", m3u.tmdbKey)
        assertEquals("k2", m3u.tvdbKey)

        val empty = submissionFrom(emptyMap())
        assertEquals("", empty.tmdbKey)
        assertEquals("", empty.tvdbKey)
    }

    @Test
    fun `form includes metadata key inputs and never echoes secrets on re-render`() {
        val blankHtml = pairingFormHtml()
        assertTrue(blankHtml.contains("""name="tmdbKey""""))
        assertTrue(blankHtml.contains("""name="tvdbKey""""))

        val errorHtml = pairingFormHtml(
            values = mapOf(
                "code" to "123456",
                "name" to "My TV",
                "username" to "alice",
                "password" to "super-secret-pw",
                "m3uUrl" to "http://m3u.example/list?password=m3u-secret",
                "epgUrl" to "http://epg.example/xmltv?token=epg-secret",
                "serverUrl" to "http://user:url-secret@panel.example:8080",
                "backups" to "http://clean-backup.example:8080\nhttp://u:backup-secret@bad.example",
                "tmdbKey" to "tmdb-secret-value",
                "tvdbKey" to "tvdb-secret-value",
            ),
            error = "That code does not match the one on the TV.",
        )
        // Secrets must never be echoed back on re-render.
        assertFalse(errorHtml.contains("super-secret-pw"))
        assertFalse(errorHtml.contains("m3u-secret"))
        assertFalse(errorHtml.contains("m3u.example"))
        assertFalse(errorHtml.contains("epg-secret"))
        assertFalse(errorHtml.contains("epg.example"))
        assertFalse(errorHtml.contains("url-secret"))
        assertFalse(errorHtml.contains("backup-secret"))
        assertFalse(errorHtml.contains("tmdb-secret-value"))
        assertFalse(errorHtml.contains("tvdb-secret-value"))

        // Non-secret values and credential-free backup lines are preserved.
        assertTrue(errorHtml.contains("""value="My TV""""))
        assertTrue(errorHtml.contains("""value="alice""""))
        assertTrue(errorHtml.contains("http://clean-backup.example:8080"))
    }

    @Test
    fun `submitted values are escaped when the form is shown again`() {
        assertEquals("&lt;a b=&quot;&#39;&amp;&quot;&gt;", escapeHtml("<a b=\"'&\">"))
        val html = pairingFormHtml(mapOf("name" to "\"><script>", "backups" to "</textarea><script>"))
        assertFalse(html.contains("<script>"))
    }

    @Test
    fun `a submission does not print its credentials`() {
        val s = submissionFrom(
            mapOf(
                "serverUrl" to "h",
                "username" to "user1",
                "password" to "secret",
                "tmdbKey" to "tmdb-secret-key",
                "tvdbKey" to "tvdb-secret-key",
            )
        )
        assertFalse(s.toString().contains("secret"))
        assertFalse(s.toString().contains("user1"))
        assertFalse(s.toString().contains("tmdb-secret-key"))
        assertFalse(s.toString().contains("tvdb-secret-key"))
    }
}

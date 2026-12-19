package com.ondatv.data.remote.pairing

import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.remote.CREDENTIAL_MASK
import com.ondatv.data.remote.redactUrlCredentials
import java.security.SecureRandom
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/*
 * The pure half of the Settings phone page: what a submitted form means, and
 * the HTML. ConfigServer decides who may see it and carries it out.
 */

/** Form field names; playlist fields are shared with the onboarding page. */
internal object ConfigFields {
    const val ID = "id"
    const val KIND = "kind"
    const val CONFIRM = "confirm"
    const val CSRF = "csrf"
    const val TMDB_KEY = "tmdbKey"
    const val TVDB_KEY = "tvdbKey"
    const val CLEAR_TMDB = "clearTmdb"
    const val CLEAR_TVDB = "clearTvdb"
}

/** Which keys are saved. Only that: the page must have no way to show a key. */
internal class SavedKeys(val tmdb: Boolean, val tvdb: Boolean)

/** A form read into a playlist, or why it cannot be. */
internal sealed interface PlaylistForm {
    class Valid(val playlist: Playlist) : PlaylistForm
    class Invalid(val message: String) : PlaylistForm
}

/** A rejected form to show again. [playlistId] is null for the add form. */
internal class RejectedForm(val playlistId: Long?, val fields: Map<String, String>)

// MARK: - Session

private const val SESSION_COOKIE = "onda_session"
private const val SESSION_TOKEN_BYTES = 32

/** 256 random bits in hex. Not java.util.Base64, which needs API 26. */
internal fun generateSessionToken(): String =
    ByteArray(SESSION_TOKEN_BYTES).also { SecureRandom().nextBytes(it) }
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** No Max-Age, so the browser forgets it too; no Secure, as this is plain HTTP. */
internal fun sessionCookieHeader(token: String): String =
    "Set-Cookie: $SESSION_COOKIE=$token; Path=/; HttpOnly; SameSite=Strict"

/** The session token in a `Cookie` header, or null. */
internal fun sessionTokenFrom(cookies: String): String? =
    cookies.split(';')
        .map { it.trim() }
        .firstOrNull { it.startsWith("$SESSION_COOKIE=") }
        ?.substringAfter('=')

// MARK: - Credential masking

private const val MASK = CREDENTIAL_MASK

/** Masks credential values in a URL using the shared data-layer helper. */
internal fun maskCredentials(url: String): String = redactUrlCredentials(url)

/**
 * Undoes [maskCredentials] for addresses that were shown masked and came back
 * untouched. Each stored address is used once, so two that differ only in
 * their password both survive, in order.
 */
private fun unmask(submitted: List<String>, stored: List<String>): List<String> {
    val remaining = stored.toMutableList()
    return submitted.map { line ->
        val match = remaining.firstOrNull { maskCredentials(it) == line }
        if (match != null) remaining.remove(match)
        match ?: line
    }
}

/**
 * Only `scheme://host[:port]` of [url], without userinfo, path, query or
 * fragment; empty when it has no recognisable scheme and host. Pure string
 * work, as this file is unit-tested without Android.
 */
internal fun originOf(url: String): String {
    val trimmed = url.trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return ""
    val scheme = trimmed.substring(0, schemeEnd)
    if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return ""
    val rest = trimmed.substring(schemeEnd + 3)
    val authority = rest.substring(0, rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it })
    val hostPort = authority.substringAfterLast('@')
    if (hostPort.isEmpty()) return ""
    return "${scheme.lowercase(Locale.ROOT)}://$hostPort"
}

// MARK: - Decisions

/**
 * What to do with one API key: the value to store, or null to keep the saved
 * one. Clearing wins over typed input, being the more deliberate action.
 */
internal fun keyDecision(input: String, clear: Boolean): String? = when {
    clear -> ""
    input.isNotBlank() -> input.trim()
    else -> null
}

private const val KIND_MESSAGE = "Choose Xtream Codes or M3U."
private const val BACKUP_MESSAGE = "Backup servers must start with http:// or https://"
private const val MASKED_MESSAGE =
    "An address with a hidden password ($MASK) was changed. Type that address in full."

/** Reads the add form. */
internal fun playlistToAdd(fields: Map<String, String>): PlaylistForm {
    val kind = kindFrom(fields) ?: return PlaylistForm.Invalid(KIND_MESSAGE)
    fun field(name: String) = fields[name].orEmpty().trim()
    return checked(
        Playlist(
            name = field(PairingFields.NAME).ifEmpty {
                // The same defaults as onboarding.
                if (kind == PlaylistKind.XTREAM) "My provider" else "My playlist"
            },
            kind = kind,
            serverUrl = field(PairingFields.SERVER_URL),
            username = field(PairingFields.USERNAME),
            password = field(PairingFields.PASSWORD),
            m3uUrl = field(PairingFields.M3U_URL),
            epgUrl = field(PairingFields.EPG_URL),
            backupUrls = backupLines(field(PairingFields.BACKUPS)),
        )
    )
}

/**
 * Applies the edit form to [existing]. The secret fields are never sent to the
 * phone, so blank means "unchanged" for them; for the prefilled ones blank
 * means the user emptied it. Fields of the other kind are kept, so switching
 * kind and back loses nothing.
 */
internal fun playlistToUpdate(existing: Playlist, fields: Map<String, String>): PlaylistForm {
    val kind = kindFrom(fields) ?: return PlaylistForm.Invalid(KIND_MESSAGE)
    fun prefilled(name: String, saved: String) = fields[name]?.trim() ?: saved
    fun secret(name: String, saved: String) = fields[name].orEmpty().trim().ifEmpty { saved }
    return checked(
        existing.copy(
            // A playlist always has a name, so there is nothing to empty it to.
            name = secret(PairingFields.NAME, existing.name),
            kind = kind,
            serverUrl = unmask(
                listOf(prefilled(PairingFields.SERVER_URL, existing.serverUrl)),
                listOf(existing.serverUrl),
            ).single(),
            username = prefilled(PairingFields.USERNAME, existing.username),
            password = secret(PairingFields.PASSWORD, existing.password),
            m3uUrl = secret(PairingFields.M3U_URL, existing.m3uUrl),
            epgUrl = secret(PairingFields.EPG_URL, existing.epgUrl),
            backupUrls = fields[PairingFields.BACKUPS]
                ?.let { unmask(backupLines(it), existing.backupUrls) }
                ?: existing.backupUrls,
        )
    )
}

/** Why a delete is refused, or null to go ahead. The browser's `required` is only a hint. */
internal fun deleteRefusal(fields: Map<String, String>): String? =
    if (fields[ConfigFields.CONFIRM].isNullOrEmpty()) {
        "Tick the box to confirm deleting the playlist."
    } else {
        null
    }

private fun kindFrom(fields: Map<String, String>): PlaylistKind? =
    PlaylistKind.entries.firstOrNull { it.name == fields[ConfigFields.KIND] }

/** One per line or comma-separated, as on the onboarding page. */
private fun backupLines(raw: String): List<String> =
    raw.split('\n', '\r', ',').map { it.trim() }.filter { it.isNotEmpty() }

private fun checked(playlist: Playlist): PlaylistForm {
    val problem = when {
        playlist.isXtream && playlist.serverUrl.isEmpty() -> "Enter the server URL."
        playlist.isXtream && playlist.username.isEmpty() -> "Enter the username."
        playlist.isXtream && playlist.password.isEmpty() -> "Enter the password."
        !playlist.isXtream && playlist.m3uUrl.isEmpty() -> "Enter the M3U playlist URL."
        playlist.backupUrls.any { !isHttpUrl(it) } -> BACKUP_MESSAGE
        // Would otherwise be saved with the dots as its password.
        (playlist.backupUrls + playlist.serverUrl).any { MASK in it } -> MASKED_MESSAGE
        else -> null
    }
    return if (problem == null) PlaylistForm.Valid(playlist) else PlaylistForm.Invalid(problem)
}

private fun isHttpUrl(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

// MARK: - Pages

/** All that is shown without a session: it must reveal nothing about the TV. */
internal fun unlockPageHtml(error: String? = null): String = page(
    """
    <h1>OndaTV</h1>
    <p>Enter the code shown in Settings on your TV to manage playlists and API keys.</p>
    ${errorHtml(error)}
    <form method="post" action="/unlock">
    <label for="code">Code on the TV</label>
    <input id="code" name="${PairingFields.CODE}" type="text" inputmode="numeric" maxlength="12" required
      autocomplete="off">
    <button type="submit">Continue</button>
    </form>
    """
)

/** The result of a change. The session goes on, so the link back needs no code. */
internal fun configSuccessHtml(title: String, message: String): String = page(
    """
    <h1>${escapeHtml(title)}</h1>
    <p>${escapeHtml(message)}</p>
    <p><a href="/">Back to OndaTV settings</a></p>
    """
)

/**
 * The page behind the code. Saved secrets are described ("leave blank to keep
 * it") but never included. After a rejected submission [rejected] refills that
 * form, again without its secret fields. [activeId] is the playlist the app
 * opens on.
 */
internal fun configPageHtml(
    playlists: List<Playlist>,
    keys: SavedKeys,
    error: String? = null,
    rejected: RejectedForm? = null,
    activeId: Long? = null,
    csrfToken: String = "",
): String {
    val csrfInput = """<input type="hidden" name="${ConfigFields.CSRF}" value="${escapeHtml(csrfToken)}">"""
    val list = if (playlists.isEmpty()) {
        "<p>No playlists yet.</p>"
    } else {
        playlists.joinToString("\n") { playlist ->
            playlistHtml(
                playlist,
                isActive = playlist.id == activeId,
                typed = rejected?.takeIf { it.playlistId == playlist.id }?.fields,
                csrfInput = csrfInput,
            )
        }
    }
    val added = rejected?.takeIf { it.playlistId == null }?.fields
    return page(
        """
        <h1>OndaTV</h1>
        <p>Changes are saved on the TV immediately. This page stops working when you leave Settings there.</p>
        ${errorHtml(error)}
        <h2>Descriptions keys</h2>
        <form method="post" action="/keys">
        $csrfInput
        ${keyHtml("TMDB API key (films)", ConfigFields.TMDB_KEY, ConfigFields.CLEAR_TMDB, keys.tmdb)}
        ${keyHtml("TheTVDB API key (series)", ConfigFields.TVDB_KEY, ConfigFields.CLEAR_TVDB, keys.tvdb)}
        <button type="submit">Save keys</button>
        </form>
        <h2>Playlists</h2>
        $list
        <h2>Add a playlist</h2>
        <form method="post" action="/playlists/add">
        $csrfInput
        ${playlistFieldsHtml(prefix = "add", existing = null, typed = added)}
        <button type="submit">Add playlist</button>
        </form>
        """,
        extraCss = CONFIG_CSS,
    )
}

private val CONFIG_CSS = """
select{box-sizing:border-box;width:100%;padding:.8rem;border:1px solid #3d4a44;border-radius:.6rem;background:#151d1a;color:#fff;font:inherit}
input[type=checkbox]{width:auto;margin:0 .5rem 0 0}
section{margin:1rem 0;padding:1rem;border:1px solid #3d4a44;border-radius:.6rem;overflow-wrap:anywhere}
h3{margin:0}
summary{padding:.6rem 0;color:#35c4b5}
.danger{background:#ff8a8a}
""".trimStart()

private fun errorHtml(error: String?): String =
    error?.let { """<p class="error">${escapeHtml(it)}</p>""" }.orEmpty()

private fun keyHtml(label: String, name: String, clearName: String, saved: Boolean): String = """
    <label for="$name">$label</label>
    <input id="$name" name="$name" type="password" $NO_ASSIST>
    <p class="hint">${if (saved) "A key is saved — leave blank to keep it" else "No key saved"}</p>
    <label><input type="checkbox" name="$clearName" value="1">Clear saved key</label>
"""

private fun playlistHtml(
    playlist: Playlist,
    isActive: Boolean,
    typed: Map<String, String>?,
    csrfInput: String,
): String {
    // An M3U address is often a provider token in its path
    // (`/get/abc123/playlist.m3u`), which no masking can recognise, so the
    // summary shows only where it points. The edit form never shows it at all.
    val source = if (playlist.isXtream) maskCredentials(playlist.normalizedServerUrl) else originOf(playlist.m3uUrl)
    val synced = playlist.lastSyncedAt
        ?.let { DateFormat.getDateTimeInstance().format(Date(it)) }
        ?: "Never"
    val id = """<input type="hidden" name="${ConfigFields.ID}" value="${playlist.id}">"""
    val opening = if (isActive) {
        "<p>✓ Opens on the TV</p>"
    } else {
        """
    <form method="post" action="/playlists/activate">
    $csrfInput
    $id
    <button type="submit">Make this the opening playlist</button>
    </form>
        """
    }
    return """
    <section>
    <h3>${escapeHtml(playlist.name)}</h3>
    <p class="hint">${if (playlist.isXtream) "Xtream Codes" else "M3U"}<br>
    ${escapeHtml(source)}<br>
    Backup servers: ${playlist.backupUrls.size}<br>
    Last synced: ${escapeHtml(synced)}</p>
    $opening
    <details${if (typed != null) " open" else ""}>
    <summary>Edit</summary>
    <form method="post" action="/playlists/edit">
    $csrfInput
    $id
    ${playlistFieldsHtml(prefix = "edit${playlist.id}", existing = playlist, typed = typed)}
    <button type="submit">Save changes</button>
    </form>
    </details>
    <details>
    <summary>Delete</summary>
    <form method="post" action="/playlists/delete">
    $csrfInput
    $id
    <label><input type="checkbox" name="${ConfigFields.CONFIRM}" value="1" required>Delete this playlist and its catalogue</label>
    <button type="submit" class="danger">Delete playlist</button>
    </form>
    </details>
    </section>
    """
}

/**
 * The fields shared by the add form ([existing] null) and the edit forms.
 * [prefix] keeps element ids unique, as the page has many of these forms.
 */
private fun playlistFieldsHtml(
    prefix: String,
    existing: Playlist?,
    typed: Map<String, String>?,
): String {
    // Typed addresses can contain a password too. One that does is dropped
    // rather than masked: only a stored address can be recovered from its mask.
    fun typedSafely(name: String): String? = typed?.get(name)
        ?.lines()?.filter { maskCredentials(it) == it }?.joinToString("\n")

    fun address(name: String, saved: String?) =
        escapeHtml(typedSafely(name) ?: saved?.let(::maskCredentials).orEmpty())

    // Not masked: a name that merely looks like a credential would come back,
    // and be saved, as dots.
    fun plain(name: String, saved: String?) = escapeHtml(typed?.get(name) ?: saved.orEmpty())

    fun input(name: String, label: String, value: String, attributes: String = "") = """
        <label for="$prefix-$name">$label</label>
        <input id="$prefix-$name" name="$name" type="text" value="$value" $NO_ASSIST $attributes>
    """

    // Never given a value, not even one typed a moment ago.
    fun secret(name: String, label: String, saved: String?, type: String) = """
        <label for="$prefix-$name">$label</label>
        <input id="$prefix-$name" name="$name" type="$type" $NO_ASSIST
          placeholder="${if (saved.isNullOrEmpty()) "" else "Saved — leave blank to keep it"}">
    """

    val selected = typed?.get(ConfigFields.KIND) ?: existing?.kind?.name
    fun option(kind: PlaylistKind, label: String) =
        """<option value="${kind.name}"${if (kind.name == selected) " selected" else ""}>$label</option>"""

    // Only an edit can leave an old guide address behind.
    val guideHint = if (existing == null) {
        ""
    } else {
        """<p class="hint">Changing the playlist or server address clears a guide URL carried over """ +
            """from the old one. The next sync looks for it again, unless you enter a new one here.</p>"""
    }

    return """
        <label for="$prefix-kind">Type</label>
        <select id="$prefix-kind" name="${ConfigFields.KIND}">
        ${option(PlaylistKind.XTREAM, "Xtream Codes")}
        ${option(PlaylistKind.M3U, "M3U")}
        </select>
        ${input(PairingFields.NAME, "Playlist name", plain(PairingFields.NAME, existing?.name))}
        ${input(PairingFields.SERVER_URL, "Server URL (Xtream)", address(PairingFields.SERVER_URL, existing?.serverUrl), """inputmode="url" placeholder="http://example.com:8080"""")}
        ${input(PairingFields.USERNAME, "Username (Xtream)", plain(PairingFields.USERNAME, existing?.username))}
        ${secret(PairingFields.PASSWORD, "Password (Xtream)", existing?.password, "password")}
        ${secret(PairingFields.M3U_URL, "Playlist URL (M3U)", existing?.m3uUrl, "text")}
        ${secret(PairingFields.EPG_URL, "XMLTV guide URL (optional)", existing?.epgUrl, "text")}
        $guideHint
        <label for="$prefix-backups">Backup servers (optional), one per line</label>
        <textarea id="$prefix-backups" name="${PairingFields.BACKUPS}" rows="3" $NO_ASSIST>
${address(PairingFields.BACKUPS, existing?.backupUrls?.joinToString("\n"))}</textarea>
    """
}

private const val NO_ASSIST =
    """autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false""""

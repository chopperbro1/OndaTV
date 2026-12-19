package com.ondatv.data.remote.pairing

import com.ondatv.data.model.PlaylistKind
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * A playlist login typed on a phone.
 *
 * Deliberately not a data class. A generated `toString` would put the password
 * into any log line that mentions the object, and identity equality lets a
 * `StateFlow` deliver the same details twice when they are sent twice.
 */
class PairingSubmission(
    val kind: PlaylistKind,
    val name: String,
    val serverUrl: String,
    val username: String,
    val password: String,
    val m3uUrl: String,
    val epgUrl: String,
    /** Comma-separated, the format of the on-screen field. */
    val backupUrls: String,
    val tmdbKey: String,
    val tvdbKey: String,
)

/** Form field names, shared by the page and the parser. */
internal object PairingFields {
    const val CODE = "code"
    const val SERVER_URL = "serverUrl"
    const val USERNAME = "username"
    const val PASSWORD = "password"
    const val M3U_URL = "m3uUrl"
    const val EPG_URL = "epgUrl"
    const val BACKUPS = "backups"
    const val NAME = "name"
}

private const val CODE_LENGTH = 6
private val secureRandom = SecureRandom()

/** A random 6-digit code; leading zeros are kept. */
internal fun generatePairingCode(): String =
    // Not String.format: it would use the device locale's digits.
    secureRandom.nextInt(1_000_000).toString().padStart(CODE_LENGTH, '0')

/** A new code that is never [old] again by chance, for when the old one must stop working. */
internal fun replacePairingCode(old: String): String =
    generateSequence(::generatePairingCode).first { it != old }

/** Whether [entered] is the [expected] code, ignoring spaces and dashes typed for grouping. */
internal fun isPairingCodeValid(entered: String, expected: String): Boolean {
    val cleaned = entered.filterNot { it.isWhitespace() || it == '-' }
    return expected.length == CODE_LENGTH &&
        MessageDigest.isEqual(cleaned.toByteArray(), expected.toByteArray())
}

/**
 * Parses an `application/x-www-form-urlencoded` body: `+` is a space and `%XX`
 * sequences are UTF-8. The first value wins if a key is repeated.
 *
 * @throws IllegalArgumentException on a malformed `%` escape.
 */
internal fun parseFormBody(body: String): Map<String, String> {
    val fields = LinkedHashMap<String, String>()
    for (pair in body.split('&')) {
        if (pair.isEmpty()) continue
        val key = urlDecode(pair.substringBefore('='))
        val value = urlDecode(pair.substringAfter('=', ""))
        if (key !in fields) fields[key] = value
    }
    return fields
}

private fun urlDecode(value: String): String = URLDecoder.decode(value, "UTF-8")

/**
 * Maps form fields onto a playlist login. There is no kind selector on the
 * page: a filled-in playlist URL means M3U, anything else means Xtream.
 */
internal fun submissionFrom(fields: Map<String, String>): PairingSubmission {
    fun field(name: String) = fields[name].orEmpty().trim()
    val m3uUrl = field(PairingFields.M3U_URL)
    return PairingSubmission(
        kind = if (m3uUrl.isNotEmpty()) PlaylistKind.M3U else PlaylistKind.XTREAM,
        name = field(PairingFields.NAME),
        serverUrl = field(PairingFields.SERVER_URL),
        username = field(PairingFields.USERNAME),
        password = field(PairingFields.PASSWORD),
        m3uUrl = m3uUrl,
        epgUrl = field(PairingFields.EPG_URL),
        // The page has a multi-line box, the TV a single comma-separated line.
        backupUrls = field(PairingFields.BACKUPS)
            .split('\n', '\r', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(", "),
        tmdbKey = field(ConfigFields.TMDB_KEY),
        tvdbKey = field(ConfigFields.TVDB_KEY),
    )
}

/**
 * What is missing from [submission], or null when it can be sent to the TV.
 * Caught here because it is far easier to fix on the phone than on the TV.
 */
internal fun missingFieldMessage(submission: PairingSubmission): String? = when {
    submission.kind == PlaylistKind.M3U -> null
    submission.serverUrl.isEmpty() -> "Enter a server URL or an M3U playlist URL."
    submission.username.isEmpty() -> "Enter the username."
    submission.password.isEmpty() -> "Enter the password."
    else -> null
}

internal fun escapeHtml(value: String): String = buildString(value.length) {
    for (c in value) {
        when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(c)
        }
    }
}

/**
 * The entry form. After a rejected submission it is rendered again with
 * [error] and the non-secret values already typed, so a mistyped code does
 * not cost the user the whole form while never echoing secrets back over HTTP.
 */
internal fun pairingFormHtml(
    values: Map<String, String> = emptyMap(),
    error: String? = null,
): String {
    // Drop lines that carry credentials rather than echoing them back.
    fun typedSafely(name: String): String = values[name]
        ?.lines()?.filter { maskCredentials(it) == it }?.joinToString("\n").orEmpty()

    fun input(name: String, label: String, value: String, attributes: String) = """
        <label for="$name">$label</label>
        <input id="$name" name="$name" value="${escapeHtml(value)}"
          autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false" $attributes>
    """
    // Secret inputs are never echoed back in HTML `value="..."` attributes.
    fun secretInput(name: String, label: String, attributes: String) = """
        <label for="$name">$label</label>
        <input id="$name" name="$name"
          autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false" $attributes>
    """
    val errorHtml = error?.let { """<p class="error">${escapeHtml(it)}</p>""" }.orEmpty()
    // A leading newline straight after <textarea> is dropped by the browser.
    val backups = "\n" + escapeHtml(typedSafely(PairingFields.BACKUPS))

    return page(
        """
        <h1>OndaTV</h1>
        <p>Enter the code shown on your TV and your playlist details.</p>
        $errorHtml
        <form method="post" action="/submit">
        ${input(PairingFields.CODE, "Code on the TV", values[PairingFields.CODE].orEmpty(), """type="text" inputmode="numeric" maxlength="12" required""")}
        <h2>Xtream Codes</h2>
        ${input(PairingFields.SERVER_URL, "Server URL", typedSafely(PairingFields.SERVER_URL), """type="text" inputmode="url" placeholder="http://example.com:8080"""")}
        ${input(PairingFields.USERNAME, "Username", values[PairingFields.USERNAME].orEmpty(), """type="text"""")}
        ${secretInput(PairingFields.PASSWORD, "Password", """type="password"""")}
        <h2>Or an M3U playlist</h2>
        ${secretInput(PairingFields.M3U_URL, "Playlist URL", """type="text" inputmode="url"""")}
        <p class="hint">If this is filled in, it is used instead of the Xtream login.</p>
        <h2>Optional</h2>
        ${input(PairingFields.NAME, "Playlist name", values[PairingFields.NAME].orEmpty(), """type="text"""")}
        <label for="${PairingFields.BACKUPS}">Backup servers, one per line</label>
        <textarea id="${PairingFields.BACKUPS}" name="${PairingFields.BACKUPS}" rows="3"
          autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false">$backups</textarea>
        ${secretInput(PairingFields.EPG_URL, "XMLTV guide URL", """type="text" inputmode="url"""")}
        <h2>Descriptions and artwork (optional)</h2>
        <p class="hint">Both services issue keys free for personal use, and the app works without them.</p>
        ${secretInput(ConfigFields.TMDB_KEY, "TMDB API key (films)", """type="password"""")}
        ${secretInput(ConfigFields.TVDB_KEY, "TheTVDB API key (series)", """type="password"""")}
        <button type="submit">Send to TV</button>
        </form>
        """
    )
}

internal fun pairingSuccessHtml(): String = page(
    """
    <h1>Sent to your TV</h1>
    <p>Check the details on the TV and press Connect there.</p>
    <p><a href="/">Send different details</a> (the TV now shows a new code)</p>
    """
)

/** The document around every page, for both servers. [extraCss] is appended to the shared style. */
internal fun page(body: String, extraCss: String = ""): String = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>OndaTV</title>
<style>
body{margin:0 auto;max-width:32rem;padding:1.25rem;background:#0c1210;color:#fff;font:1rem/1.45 system-ui,sans-serif}
h1{font-size:1.6rem;margin:.5rem 0}
h2{font-size:1.1rem;margin:2rem 0 0}
label{display:block;margin:1rem 0 .35rem;color:#b5b6b8}
input,textarea{box-sizing:border-box;width:100%;padding:.8rem;border:1px solid #3d4a44;border-radius:.6rem;background:#151d1a;color:#fff;font:inherit}
button{width:100%;margin:1.75rem 0;padding:.95rem;border:0;border-radius:.6rem;background:#35c4b5;color:#03211c;font:inherit;font-weight:600}
a{color:#35c4b5}
.hint{color:#b5b6b8;font-size:.9rem}
.error{padding:.8rem;border-radius:.6rem;background:#4a1a1a}
$extraCss</style>
</head>
<body>
$body
</body>
</html>
"""

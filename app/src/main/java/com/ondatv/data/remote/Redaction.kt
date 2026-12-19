package com.ondatv.data.remote

/** Replacement text shown where a password, token, or API key was masked. */
internal const val CREDENTIAL_MASK: String = "••••"

/**
 * Masks credential values in a URL: HTTP userinfo (`://user:pass@`) and
 * credential query parameters (`password`, `passwd`, `pass`, `pwd`, `token`,
 * `access_token`, `auth_token`, `refresh_token`, `api_key`, `apikey`, `key`,
 * `secret`, `auth`, plus underscore-prefixed variants such as `user_token`).
 *
 * Parameter names are bounded by start-of-string, `?`, or `&` so unrelated
 * names such as `bypass=` or `compass=` are untouched.
 */
fun redactUrlCredentials(url: String): String =
    url.replace(USER_INFO) { it.groupValues[1] + CREDENTIAL_MASK + "@" }
        .replace(URL_CREDENTIAL_PARAM) { m ->
            m.groupValues[1] + m.groupValues[2] + "=" + CREDENTIAL_MASK
        }

/**
 * Masks embedded URL userinfo and credential parameters inside free-form
 * error text before it is logged or displayed on screen.
 */
fun redactErrorText(text: String): String =
    text.replace(USER_INFO) { it.groupValues[1] + CREDENTIAL_MASK + "@" }
        .replace(TEXT_CREDENTIAL_PARAM) { m ->
            m.groupValues[1] + m.groupValues[2] + "=" + CREDENTIAL_MASK
        }

/** Safe summary of a throwable for logcat: exception class and redacted message. */
fun sanitizeThrowable(t: Throwable): String {
    val name = t.javaClass.simpleName.ifEmpty { t.javaClass.name }
    val msg = t.message?.takeIf { it.isNotBlank() }?.let(::redactErrorText)
    return if (msg != null) "$name: $msg" else name
}

private const val SECRET_PARAM_NAMES =
    "(?:[a-z0-9_]*_)?(?:password|passwd|pass|pwd|token|access_token|auth_token|refresh_token|api_key|apikey|key|secret|auth)"

private val USER_INFO = Regex("""(://)[^/?#\s]*@""")

private val URL_CREDENTIAL_PARAM =
    Regex("""(?i)(^|[?&])($SECRET_PARAM_NAMES)=[^&#\s]*""")

private val TEXT_CREDENTIAL_PARAM =
    Regex("""(?i)(^|[?&\s'"(\[])($SECRET_PARAM_NAMES)=[^&#\s'")]*""")

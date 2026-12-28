package com.cinubo

import android.content.Context
import android.content.SharedPreferences
import com.lagradost.cloudstream3.app
import java.net.URLEncoder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup

const val CINUBO_BASE_URL = "https://cinubo.com"

const val CINUBO_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private val FORM_MEDIA = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
private val CSRF_META_REGEX = Regex("""window\.livewireScriptConfig\s*=\s*\{"csrf":"([^"]+)"""")
private const val PREFS_NAME = "cinubo_session"
private const val KEY_SESSION_COOKIE = "seriesly_session"
private const val KEY_XSRF_COOKIE = "XSRF-TOKEN"
private const val KEY_STORED_COOKIES = "cookies"
private const val KEY_CSRF = "csrf"

data class CinuboSession(
    val csrf: String,
    val cookies: Map<String, String>,
)

object CinuboSessionStore {
    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var cached: CinuboSession? = null

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        cached = read()
    }

    fun get(): CinuboSession? = cached ?: read().also { cached = it }

    fun save(cookies: Map<String, String>, csrf: String = "") {
        val authCookies = cookies.filterKeys { it == KEY_SESSION_COOKIE || it == KEY_XSRF_COOKIE }
        if (!authCookies.containsKey(KEY_SESSION_COOKIE)) return
        val merged = get()?.cookies.orEmpty() + authCookies
        val token = csrf.ifBlank { get()?.csrf.orEmpty() }
        val serialized = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        prefs?.edit()
            ?.putString(KEY_STORED_COOKIES, serialized)
            ?.putString(KEY_CSRF, token)
            ?.apply()
        cached = CinuboSession(csrf = token, cookies = merged)
    }

    fun clear() {
        prefs?.edit()?.clear()?.apply()
        cached = null
    }

    private fun read(): CinuboSession? {
        val raw = prefs?.getString(KEY_STORED_COOKIES, null) ?: return null
        val cookies = raw.split("; ").mapNotNull { entry ->
            val eq = entry.indexOf('=')
            if (eq <= 0) null else entry.substring(0, eq) to entry.substring(eq + 1)
        }.toMap()
        if (cookies[KEY_SESSION_COOKIE].isNullOrBlank()) return null
        return CinuboSession(
            csrf = prefs?.getString(KEY_CSRF, "").orEmpty(),
            cookies = cookies,
        )
    }
}

fun cinuboHeaders(referer: String = "$CINUBO_BASE_URL/"): Map<String, String> = mapOf(
    "User-Agent" to CINUBO_USER_AGENT,
    "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
    "Referer" to referer,
)

fun cinuboAbsolutize(url: String): String {
    val trimmed = url.trim()
    return when {
        trimmed.startsWith("//") -> "https:$trimmed"
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("/") -> CINUBO_BASE_URL + trimmed
        trimmed.isEmpty() -> CINUBO_BASE_URL
        else -> "$CINUBO_BASE_URL/$trimmed"
    }
}

fun cinuboEncodeParams(params: Map<String, String>): String =
    params.entries.joinToString("&") { (key, value) ->
        "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8").replace("+", "%20")}"
    }

private val AUTH_USER_ID_REGEX = Regex("""(?:window\.userId\s*=\s*[1-9]\d*|data-verification-user-id="[1-9]\d*")""")

fun cinuboIsGuestPage(html: String): Boolean {
    if (AUTH_USER_ID_REGEX.containsMatchIn(html)) return false
    return html.contains("id=\"login-form\"") ||
        html.contains("window.turnstileSiteKey") ||
        html.contains("window.userId = null")
}

fun cinuboCheckUnauthenticated(text: String) {
    if (text.contains("Unauthenticated")) CinuboSessionStore.clear()
}

/**
 * Abre una sesión contra Cinubo reutilizando las cookies guardadas (si las hay):
 * obtiene el token CSRF y las cookies de Laravel de la misma respuesta. Sin esas
 * cookies la API responde 419 "CSRF token mismatch" o 401 "Unauthenticated".
 */
suspend fun cinuboFetchSession(overrideCookies: Map<String, String>? = null): CinuboSession {
    val stored = if (overrideCookies != null) null else CinuboSessionStore.get()
    val cookies = overrideCookies ?: stored?.cookies
    val response = app.get(
        CINUBO_BASE_URL,
        headers = cinuboHeaders() + ("Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"),
        cookies = cookies.orEmpty(),
    )
    val html = response.text
    val authenticated = !cinuboIsGuestPage(html)
    if (!authenticated) CinuboSessionStore.clear()
    val csrf = Jsoup.parse(html)
        .selectFirst("meta[name=csrf-token]")
        ?.attr("content")
        ?.takeIf { it.isNotBlank() }
        ?: CSRF_META_REGEX.find(html)?.groupValues?.get(1).orEmpty()
    val merged = (cookies.orEmpty() + response.cookies)
        .filterKeys { it == KEY_SESSION_COOKIE || it == KEY_XSRF_COOKIE }
    if (authenticated && merged.containsKey(KEY_SESSION_COOKIE)) {
        CinuboSessionStore.save(merged, csrf)
    }
    return CinuboSession(csrf = csrf, cookies = merged)
}

suspend fun cinuboConfirmSession(selector: String, session: CinuboSession): Boolean {
    val body = cinuboEncodeParams(mapOf("selector" to selector)).toRequestBody(FORM_MEDIA)
    val response = app.post(
        cinuboAbsolutize("/acceso/dispositivo/confirmar"),
        headers = cinuboHeaders() + mapOf(
            "Accept" to "application/json, text/plain, */*",
            "Content-Type" to FORM_MEDIA.toString(),
            "X-CSRF-TOKEN" to session.csrf,
            "X-Requested-With" to "XMLHttpRequest",
        ),
        cookies = session.cookies,
        requestBody = body,
    )
    val merged = (session.cookies + response.cookies)
        .filterKeys { it == KEY_SESSION_COOKIE || it == KEY_XSRF_COOKIE }
    if (!merged.containsKey(KEY_SESSION_COOKIE)) {
        cinuboCheckUnauthenticated(response.text)
        return false
    }
    CinuboSessionStore.save(merged, session.csrf)
    cinuboFetchSession(merged)
    return CinuboSessionStore.get()?.cookies?.containsKey(KEY_SESSION_COOKIE) == true
}

suspend fun cinuboGetJson(
    path: String,
    referer: String = "$CINUBO_BASE_URL/",
    session: CinuboSession? = null,
): String {
    val active = session ?: cinuboFetchSession()
    val response = app.get(
        cinuboAbsolutize(path),
        headers = cinuboHeaders(referer) + mapOf("Accept" to "application/json, text/plain, */*"),
        cookies = active.cookies,
    )
    cinuboCheckUnauthenticated(response.text)
    return response.text
}

suspend fun cinuboPostForm(
    path: String,
    params: Map<String, String>,
    referer: String = "$CINUBO_BASE_URL/",
    session: CinuboSession? = null,
): String {
    val active = session ?: cinuboFetchSession()
    val body = cinuboEncodeParams(params).toRequestBody(FORM_MEDIA)
    val response = app.post(
        cinuboAbsolutize(path),
        headers = cinuboHeaders(referer) + mapOf(
            "Accept" to "application/json, text/plain, */*",
            "Content-Type" to FORM_MEDIA.toString(),
            "X-CSRF-TOKEN" to active.csrf,
            "X-Requested-With" to "XMLHttpRequest",
        ),
        cookies = active.cookies,
        requestBody = body,
    )
    cinuboCheckUnauthenticated(response.text)
    return response.text
}

suspend fun cinuboPostJson(
    path: String,
    json: String,
    referer: String = "$CINUBO_BASE_URL/",
    session: CinuboSession? = null,
): String {
    val active = session ?: cinuboFetchSession()
    val response = app.post(
        cinuboAbsolutize(path),
        headers = cinuboHeaders(referer) + mapOf(
            "Accept" to "application/json, text/plain, */*",
            "Content-Type" to JSON_MEDIA.toString(),
            "X-CSRF-TOKEN" to active.csrf,
            "X-Requested-With" to "XMLHttpRequest",
        ),
        cookies = active.cookies,
        requestBody = json.toRequestBody(JSON_MEDIA),
    )
    cinuboCheckUnauthenticated(response.text)
    return response.text
}

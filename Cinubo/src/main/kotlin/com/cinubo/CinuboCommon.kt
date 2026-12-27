package com.cinubo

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

data class CinuboSession(
    val csrf: String,
    val cookies: Map<String, String>,
)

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

/**
 * Abre una sesión nueva contra Cinubo: obtiene el token CSRF y las cookies
 * (sesión de Laravel) de la misma respuesta. Sin esas cookies la API
 * responde 419 "CSRF token mismatch" y el estado del dispositivo sale vacío.
 */
suspend fun cinuboFetchSession(): CinuboSession {
    val response = app.get(
        CINUBO_BASE_URL,
        headers = cinuboHeaders() + ("Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"),
    )
    val html = response.text
    val csrf = Jsoup.parse(html)
        .selectFirst("meta[name=csrf-token]")
        ?.attr("content")
        ?.takeIf { it.isNotBlank() }
        ?: CSRF_META_REGEX.find(html)?.groupValues?.get(1).orEmpty()
    return CinuboSession(csrf = csrf, cookies = response.cookies)
}

suspend fun cinuboGetJson(
    path: String,
    referer: String = "$CINUBO_BASE_URL/",
    session: CinuboSession? = null,
): String {
    val active = session ?: cinuboFetchSession()
    return app.get(
        cinuboAbsolutize(path),
        headers = cinuboHeaders(referer) + mapOf("Accept" to "application/json, text/plain, */*"),
        cookies = active.cookies,
    ).text
}

suspend fun cinuboPostForm(
    path: String,
    params: Map<String, String>,
    referer: String = "$CINUBO_BASE_URL/",
    session: CinuboSession? = null,
): String {
    val active = session ?: cinuboFetchSession()
    val body = cinuboEncodeParams(params).toRequestBody(FORM_MEDIA)
    return app.post(
        cinuboAbsolutize(path),
        headers = cinuboHeaders(referer) + mapOf(
            "Accept" to "application/json, text/plain, */*",
            "Content-Type" to FORM_MEDIA.toString(),
            "X-CSRF-TOKEN" to active.csrf,
            "X-Requested-With" to "XMLHttpRequest",
        ),
        cookies = active.cookies,
        requestBody = body,
    ).text
}

suspend fun cinuboPostJson(
    path: String,
    json: String,
    referer: String = "$CINUBO_BASE_URL/",
    session: CinuboSession? = null,
): String {
    val active = session ?: cinuboFetchSession()
    return app.post(
        cinuboAbsolutize(path),
        headers = cinuboHeaders(referer) + mapOf(
            "Accept" to "application/json, text/plain, */*",
            "Content-Type" to JSON_MEDIA.toString(),
            "X-CSRF-TOKEN" to active.csrf,
            "X-Requested-With" to "XMLHttpRequest",
        ),
        cookies = active.cookies,
        requestBody = json.toRequestBody(JSON_MEDIA),
    ).text
}

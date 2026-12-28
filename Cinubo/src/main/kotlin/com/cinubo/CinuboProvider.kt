package com.cinubo

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.loadExtractor
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

private val GENRES: List<Pair<String, Int>> = listOf(
    "Acción" to 1,
    "Animación" to 3,
    "Aventura" to 2,
    "Bélica" to 18,
    "Ciencia ficción" to 15,
    "Comedia" to 4,
    "Crimen" to 5,
    "Documental" to 6,
    "Drama" to 7,
    "Familia" to 8,
    "Fantasía" to 9,
    "Historia" to 10,
    "Misterio" to 13,
    "Música" to 12,
    "Película de TV" to 16,
    "Romance" to 14,
    "Suspense" to 17,
    "Terror" to 11,
    "Western" to 19,
)

private val YEAR_REGEX = Regex("""\b((?:19|20)\d{2})\b""")
private val EPISODE_PATH_REGEX = Regex("""^/(?:s|a)/[^/]+/(\d+)x(\d+)$""")
private val M3U8_REGEX = Regex("""https?://[^"'\s<>\\]+?\.m3u8[^"'\s<>\\]*""")
private val PACKER_TAIL_REGEX = Regex(
    """\('(.*?)',(\d+),(\d+),'((?:[^']|\\')*)'\.split\('\|'\)\)\)""",
    RegexOption.DOT_MATCHES_ALL,
)
private const val EXTRACT_TIMEOUT_MS = 20_000L

private data class PlaybackItem(
    val url: String,
    val server: String,
    val quality: String,
    val language: String,
)

class CinuboProvider : MainAPI() {
    override var mainUrl = CINUBO_BASE_URL
    override var name = "Cinubo"
    override var lang = "es"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true

    override val mainPage: List<MainPageData> = buildList {
        add(MainPageData("Películas", "list|movie|recent"))
        add(MainPageData("Series", "list|serie|recent"))
        add(MainPageData("Animes", "list|anime|recent"))
        add(MainPageData("Actualizaciones", "list|movie|updated"))
        GENRES.forEach { (label, id) ->
            add(MainPageData("Películas · $label", "genre|movie|$id"))
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        return try {
            val parts = request.data.split("|")
            val params = LinkedHashMap<String, String>()
            params["page"] = page.toString()
            when (parts.firstOrNull()) {
                "genre" -> {
                    params["type"] = parts.getOrNull(1) ?: "movie"
                    params["g"] = parts.getOrNull(2) ?: return null
                }
                else -> {
                    params["type"] = parts.getOrNull(1) ?: "movie"
                    params["sort"] = parts.getOrNull(2) ?: "recent"
                }
            }
            val json = JSONObject(cinuboPostForm("/api/posts/list", params))
            val items = json.arrayOrEmpty("posts").values().mapNotNull { parseCatalogPost(it as? JSONObject ?: return@mapNotNull null) }
            if (items.isEmpty()) return null
            val hasNext = json.optJSONObject("pagination")?.optBoolean("has_more", false) ?: false
            newHomePageResponse(request, items, hasNext)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return try {
            val q = query.trim()
            if (q.isEmpty()) return emptyList()
            val json = JSONObject(
                cinuboPostForm("/api/search/posts", mapOf("query" to q, "page" to "1")),
            )
            json.arrayOrEmpty("posts").values().mapNotNull { parseCatalogPost(it as? JSONObject ?: return@mapNotNull null) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        return try {
            val normalized = cinuboAbsolutize(url)
            val path = java.net.URI(normalized).path
            val episodeMatch = EPISODE_PATH_REGEX.find(path)
            val seriesPath = if (episodeMatch != null) {
                normalized.substringBeforeLast("/")
            } else {
                normalized
            }
            val doc = fetchDoc(seriesPath) ?: return null
            val title = doc.selectFirst("h1.detail-title")?.text()?.trim()?.ifBlank { null }
                ?: doc.title().substringBefore(" | Cinubo").trim().ifBlank { null }
                ?: return null
            val poster: String? = extractImgSrc(doc.selectFirst("img.media-img"))
            val metaText = doc.selectFirst(".detail-metadata, .detail-mobile-poster")?.text() ?: ""
            val year = YEAR_REGEX.find(metaText)?.groupValues?.get(1)?.toIntOrNull()
            val isSeries = episodeMatch != null || path.startsWith("/s/") || path.startsWith("/a/")

            if (!isSeries) {
                return newMovieLoadResponse(title, normalized, TvType.Movie, normalized) {
                    this.posterUrl = poster
                    this.year = year
                }
            }

            val bySeason = LinkedHashMap<Int, MutableList<Episode>>()
            doc.select("a[href^=\"/s/\"], a[href^=\"/a/\"]").forEach { anchor ->
                val match = EPISODE_PATH_REGEX.find(anchor.attr("href")) ?: return@forEach
                val season = match.groupValues[1].toIntOrNull() ?: return@forEach
                val episode = match.groupValues[2].toIntOrNull() ?: return@forEach
                val episodeUrl = "$CINUBO_BASE_URL${anchor.attr("href")}"
                bySeason.getOrPut(season) { mutableListOf() }.add(
                    newEpisode(url = episodeUrl, initializer = {
                        this.name = "T$season · E$episode"
                        this.season = season
                        this.episode = episode
                    }),
                )
            }
            val episodes = bySeason.toSortedMap().values.flatten()
            newTvSeriesLoadResponse(title, normalized, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.year = year
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        return try {
            val pageUrl = cinuboAbsolutize(data)
            val doc = fetchDoc(pageUrl) ?: return false
            val items = doc.select("[data-link-playback]").mapNotNull { element ->
                val raw = element.attr("data-link-playback")
                val json = try {
                    JSONObject(raw)
                } catch (_: Exception) {
                    return@mapNotNull null
                }
                val tUrl = json.optString("url").ifBlank { return@mapNotNull null }
                val info = json.optJSONObject("info")
                PlaybackItem(
                    url = cinuboAbsolutize(tUrl),
                    server = info?.optString("server").orEmpty().ifBlank { "Cinubo" },
                    quality = info?.optString("quality").orEmpty(),
                    language = info?.optString("language").orEmpty(),
                )
            }.distinctBy { Triple(it.url, it.quality, it.language) }
            if (items.isEmpty()) return false

            val results = items.amap { item ->
                withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
                    try {
                        resolvePlayback(item, pageUrl, subtitleCallback, callback)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                } ?: false
            }
            results.any { it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun resolvePlayback(
        item: PlaybackItem,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val ownCookies = if (item.url.startsWith(CINUBO_BASE_URL)) {
            CinuboSessionStore.get()?.cookies
        } else {
            null
        }
        val response = app.get(
            item.url,
            headers = cinuboHeaders(pageUrl) + mapOf(
                "Accept" to "application/json, text/html, */*",
                "X-Requested-With" to "XMLHttpRequest",
            ),
            cookies = ownCookies.orEmpty(),
        ).text
        cinuboCheckUnauthenticated(response)
        if (response.isBlank()) return false
        val embedHtml = try {
            JSONObject(response).optString("e")
        } catch (_: Exception) {
            response
        }
        if (embedHtml.isBlank()) return false
        val embedUrl = Jsoup.parse(embedHtml, CINUBO_BASE_URL)
            .selectFirst("iframe[src]")
            ?.attr("src")
            ?.let { cinuboAbsolutize(it) }
            ?: return false
        if ("luplaylu.com/e/" in embedUrl) {
            val m3u8 = extractLuluStream(embedUrl)
            if (m3u8 != null) {
                val suffix = listOf(item.server, item.quality, item.language)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                callback(
                    createLabeledLink(
                        ExtractorLink(
                            source = "Cinubo",
                            name = "Cinubo · ${suffix.ifBlank { item.server }}",
                            url = m3u8,
                            referer = "https://luplaylu.com/",
                            quality = qualityValue(item.quality),
                            headers = mapOf("User-Agent" to CINUBO_USER_AGENT),
                            type = ExtractorLinkType.M3U8,
                        ),
                        "Cinubo · ${suffix.ifBlank { item.server }}",
                    ),
                )
                return true
            }
        }
        var found = false
        loadExtractor(embedUrl, "$CINUBO_BASE_URL/", subtitleCallback) { link ->
            found = true
            val suffix = listOf(item.server, item.quality, item.language)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            callback(createLabeledLink(link, "$suffix · ${link.name}"))
        }
        return found
    }

    private suspend fun extractLuluStream(embedUrl: String): String? {
        val html = app.get(
            embedUrl,
            headers = cinuboHeaders("$CINUBO_BASE_URL/") + ("Accept" to "text/html,application/xhtml+xml,*/*;q=0.8"),
        ).text
        if (html.isBlank()) return null
        val decoded = unpackPacker(html)
        val match = M3U8_REGEX.find(decoded)?.value ?: return null
        return match.replace("\\/", "/").replace("&amp;", "&")
    }

    private fun parseCatalogPost(json: JSONObject): SearchResponse? {
        val link = json.optString("link").ifBlank { return null }
        val title = json.optString("title").ifBlank { return null }
        val poster = json.optString("poster").ifBlank { null }
        val year = json.optString("item_date").take(4).toIntOrNull()
        val isSeries = when (json.optString("type")) {
            "serie", "anime" -> true
            else -> false
        }
        val url = "$CINUBO_BASE_URL${link}"
        return if (isSeries) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
            }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
        }
    }

    private suspend fun fetchDoc(url: String): Document? {
        return try {
            val active = CinuboSessionStore.get() ?: cinuboFetchSession()
            val html = app.get(
                cinuboAbsolutize(url),
                headers = cinuboHeaders() + ("Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"),
                cookies = active.cookies,
            ).text
            if (html.isBlank()) return null
            if (cinuboIsGuestPage(html)) {
                CinuboSessionStore.clear()
                return null
            }
            Jsoup.parse(html, CINUBO_BASE_URL)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun extractImgSrc(element: org.jsoup.nodes.Element?): String? {
        if (element == null) return null
        val src = (element.attr("data-src").takeIf { it.isNotBlank() }
            ?: element.attr("data-lazy-src").takeIf { it.isNotBlank() }
            ?: element.attr("src")).trim()
        if (src.isEmpty() || src.startsWith("data:")) return null
        return cinuboAbsolutize(src)
    }

    private fun qualityValue(label: String): Int = when {
        "2160" in label || "4K" in label.uppercase(Locale.ROOT) -> Qualities.P2160.value
        "1080" in label -> Qualities.P1080.value
        "720" in label -> Qualities.P720.value
        "480" in label -> Qualities.P480.value
        else -> Qualities.Unknown.value
    }
}

private fun JSONObject.arrayOrEmpty(key: String): JSONArray = optJSONArray(key) ?: JSONArray()

private fun JSONArray.values(): List<Any> = (0 until length()).map { get(it) }

private fun unpackPacker(script: String): String {
    val start = script.indexOf("eval(function(p,a,c,k,e,d)")
    if (start < 0) return script
    val match = PACKER_TAIL_REGEX.find(script.substring(start)) ?: return script
    val body = match.groupValues[1]
    val base = match.groupValues[2].toIntOrNull() ?: return script
    val count = match.groupValues[3].toIntOrNull() ?: return script
    val words = match.groupValues[4].split("|")
    val digits = "0123456789abcdefghijklmnopqrstuvwxyz"
    fun encode(index: Int): String {
        var n = index
        var out = ""
        while (n > 0) {
            val rem = n % base
            out = digits[rem] + out
            n /= base
        }
        return out.ifEmpty { "0" }
    }
    var result = body
    for (i in count - 1 downTo 0) {
        if (i < words.size && words[i].isNotEmpty()) {
            val token = Regex.escape(encode(i))
            result = result.replace(Regex("""\b$token\b""")) { words[i] }
        }
    }
    return result
}

@Suppress("DEPRECATION")
private fun createLabeledLink(original: ExtractorLink, displayName: String): ExtractorLink = ExtractorLink(
    source = original.source,
    name = displayName,
    url = original.url,
    referer = original.referer,
    quality = original.quality,
    headers = original.headers,
    extractorData = original.extractorData,
    type = original.type,
    audioTracks = original.audioTracks,
)

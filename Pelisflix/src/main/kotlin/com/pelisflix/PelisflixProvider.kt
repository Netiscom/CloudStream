package com.pelisflix

import android.util.Base64
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addScore
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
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
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder

private const val BASE_URL = "https://pelisflix.bio"

// Per-server extraction budget so one slow/dead host cannot starve the rest inside the
// global loadLinks timeout.
private const val EXTRACT_TIMEOUT_MS = 18_000L

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

private data class ServerEntry(
    val url: String,
    val languageId: String,
)

private data class AboutInfo(
    val cast: List<String>,
    val genres: List<String>,
)

class PelisflixProvider : MainAPI() {
    override var mainUrl = BASE_URL
    override var name = "Pelisflix"
    override var lang = "es"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true

    override val mainPage = listOf(
        MainPageData(name = "Películas", data = "$BASE_URL/peliculas/"),
        MainPageData(name = "Series", data = "$BASE_URL/series/"),
        MainPageData(name = "Ciencia ficción", data = "$BASE_URL/genero/ciencia-ficcion/"),
        MainPageData(name = "Acción", data = "$BASE_URL/genero/accion/"),
        MainPageData(name = "Fantasía", data = "$BASE_URL/genero/fantasia/"),
        MainPageData(name = "Populares", data = "$BASE_URL/peliculas/?orden=popular"),
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val doc = fetchDoc(buildPageUrl(request.data, page))
        val items = parseCards(doc)
        if (items.isEmpty()) return null
        return newHomePageResponse(request, items, hasNextPage(doc, page))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val url = "$BASE_URL/?s=" + URLEncoder.encode(q, "UTF-8")
        return parseCards(fetchDoc(url))
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = fetchDoc(url)
        val item = readCurrentItem(doc)
        return when {
            url.contains("/serie/") -> loadSeries(url, doc, item)
            url.contains("/pelicula/") -> loadMovie(url, doc, item)
            else -> null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val doc = fetchDoc(data)
        val servers = readServers(doc)
        if (servers.isEmpty()) return false

        val results = servers.amap { server ->
            withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
                try {
                    resolveServer(server, data, subtitleCallback, callback)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
            } ?: false
        }
        return results.any { it }
    }

    // ---------------------------------------------------------------------------------------
    // Listing / cards
    // ---------------------------------------------------------------------------------------

    private fun buildPageUrl(data: String, page: Int): String {
        if (page <= 1) return data
        val queryIndex = data.indexOf('?')
        return if (queryIndex >= 0) {
            val path = data.substring(0, queryIndex).trimEnd('/')
            val query = data.substring(queryIndex)
            "$path/page/$page/$query"
        } else {
            data.trimEnd('/') + "/page/$page/"
        }
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val next = page + 1
        return doc.select("nav.pagination a[href]").any { it.attr("href").contains("/page/$next/") }
    }

    private fun parseCards(root: Element): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        for (card in root.select("article.card")) {
            val anchor = card.selectFirst("h3 a[href]")
                ?: card.selectFirst("a.poster[href]")
                ?: continue
            val href = absolutize(anchor.attr("href"))
            val isSeries = href.contains("/serie/")
            val isMovie = href.contains("/pelicula/")
            if (!isSeries && !isMovie) continue

            val title = (card.selectFirst("h3 a")?.text()
                ?: anchor.attr("aria-label"))
                .replace(Regex("^Ver detalles de\\s*", RegexOption.IGNORE_CASE), "")
                .trim()
            if (title.isEmpty()) continue

            val poster = card.selectFirst("img[src]")?.attr("src")?.let { absolutize(it) }

            if (isSeries) {
                out.add(
                    newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                        this.posterUrl = poster
                    },
                )
            } else {
                out.add(
                    newMovieSearchResponse(title, href, TvType.Movie) {
                        this.posterUrl = poster
                    },
                )
            }
        }
        return out
    }

    private fun parseRelated(doc: Document): List<SearchResponse>? {
        val section = doc.selectFirst("#tab-related") ?: return null
        return parseCards(section).ifEmpty { null }
    }

    // ---------------------------------------------------------------------------------------
    // Detail pages
    // ---------------------------------------------------------------------------------------

    private suspend fun loadMovie(url: String, doc: Document, item: JSONObject?): LoadResponse? {
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: item?.optString("title")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null

        val metadata = doc.selectFirst(".metadata")
        val year = item?.optString("year")?.toIntOrNull() ?: extractYear(metadata?.text())
        val rating = metadata?.selectFirst(".rating")?.text()?.let { parseRating(it) }
            ?: item?.optString("rating")?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val duration = extractDuration(metadata?.text())
        val poster = readPoster(doc, item)
        val info = readAbout(doc)
        val plot = readPlot(doc)
        val recommendations = parseRelated(doc)

        return newMovieLoadResponse(title, url, TvType.Movie, dataUrl = url) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.duration = duration
            this.tags = info.genres
            addActors(info.cast)
            if (rating != null) addScore(rating.toString())
            this.recommendations = recommendations
        }
    }

    private suspend fun loadSeries(url: String, doc: Document, item: JSONObject?): LoadResponse? {
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: item?.optString("title")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null

        val metadata = doc.selectFirst(".metadata")
        val year = item?.optString("year")?.toIntOrNull() ?: extractYear(metadata?.text())
        val rating = metadata?.selectFirst(".rating")?.text()?.let { parseRating(it) }
            ?: item?.optString("rating")?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val poster = readPoster(doc, item)
        val info = readAbout(doc)
        val plot = readPlot(doc)
        val episodes = parseEpisodes(doc)
        val recommendations = parseRelated(doc)

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = info.genres
            addActors(info.cast)
            if (rating != null) addScore(rating.toString())
            this.recommendations = recommendations
        }
    }

    private fun readPoster(doc: Document, item: JSONObject?): String? {
        item?.optString("image")?.takeIf { it.isNotBlank() }?.let { return absolutize(it) }
        return doc.selectFirst(".poster img[src], .detail-poster img[src], img.poster[src]")
            ?.attr("src")?.let { absolutize(it) }
    }

    private fun readPlot(doc: Document): String? {
        val description = doc.selectFirst("p.description")?.text()?.trim().orEmpty()
        val about = doc.selectFirst("#tab-about p.muted")?.text()?.trim().orEmpty()
        val plot = description.ifBlank { about }
        if (plot.isBlank()) return null
        if (plot.startsWith("La sinopsis", ignoreCase = true)) return null
        return plot
    }

    private fun readAbout(doc: Document): AboutInfo {
        val section = doc.selectFirst("#tab-about") ?: return AboutInfo(emptyList(), emptyList())
        val cast = ArrayList<String>()
        val genres = ArrayList<String>()

        val dl = section.selectFirst("dl")
        if (dl != null) {
            val children = dl.children()
            var i = 0
            while (i < children.size) {
                val el = children[i]
                if (el.tagName() == "dt") {
                    val key = el.text().trim().lowercase()
                    val value = children.getOrNull(i + 1)?.takeIf { it.tagName() == "dd" }
                    if (value != null) {
                        when {
                            key.contains("reparto") -> cast.addAll(splitList(value.text()))
                            key.contains("direcci") -> Unit
                            key.contains("nero") -> genres.addAll(readGenreLinks(value))
                        }
                        i++
                    }
                }
                i++
            }
        }

        if (genres.isEmpty()) {
            genres.addAll(section.select("a.genre-link").map { it.text().trim() })
        }

        val cleanGenres = genres
            .filter { it.isNotBlank() }
            .filterNot { it.equals("Series", ignoreCase = true) || it.startsWith("Pel", ignoreCase = true) }
            .distinct()

        return AboutInfo(cast.distinct(), cleanGenres)
    }

    private fun readGenreLinks(dd: Element): List<String> {
        val links = dd.select("a.genre-link").map { it.text().trim() }
        return if (links.isNotEmpty()) links else splitList(dd.text())
    }

    private fun splitList(text: String): List<String> =
        text.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private fun parseEpisodes(doc: Document): List<Episode> {
        val out = ArrayList<Episode>()
        for (panel in doc.select("[data-season-panel]")) {
            val fallbackSeason = panel.attr("data-season-panel").toIntOrNull() ?: 1
            for (a in panel.select("a.episode[href]")) {
                val href = absolutize(a.attr("href"))
                val small = a.selectFirst("small")?.text()?.trim().orEmpty()
                val se = Regex("T(\\d+)\\s*[:.]\\s*E(\\d+)").find(small)
                val urlSe = Regex("(\\d+)x(\\d+)").find(href)
                val season = se?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: urlSe?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: fallbackSeason
                val episode = se?.groupValues?.getOrNull(2)?.toIntOrNull()
                    ?: urlSe?.groupValues?.getOrNull(2)?.toIntOrNull()
                    ?: (out.size + 1)
                val rawTitle = a.selectFirst("b")?.text()?.trim().orEmpty()
                val name = cleanEpisodeTitle(rawTitle, episode)
                val thumb = a.selectFirst("img[src]")?.attr("src")?.let { absolutize(it) }

                out.add(
                    newEpisode(url = href, initializer = {
                        this.name = name
                        this.season = season
                        this.episode = episode
                        this.posterUrl = thumb
                    }),
                )
            }
        }
        return out.distinctBy { it.data }
    }

    private fun cleanEpisodeTitle(raw: String, episodeNumber: Int): String {
        var title = raw.replace(Regex("^\\d+\\s*"), "")
        title = title.replace(Regex("^[^\\p{L}\\p{N}]+"), "").trim()
        return title.ifBlank { "Episodio $episodeNumber" }
    }

    // ---------------------------------------------------------------------------------------
    // Links
    // ---------------------------------------------------------------------------------------

    private fun readServers(doc: Document): List<ServerEntry> {
        val out = ArrayList<ServerEntry>()
        val seen = HashSet<String>()
        for (option in doc.select("#player-source option[data-language]")) {
            val url = option.attr("value").trim()
            if (!url.startsWith("http")) continue
            val language = option.attr("data-language").ifBlank { "1" }
            if (seen.add(url)) out.add(ServerEntry(url, language))
        }
        if (out.isEmpty()) {
            val src = doc.selectFirst("iframe#player-frame[src]")?.attr("src")?.trim()
            if (!src.isNullOrEmpty() && src.startsWith("http")) out.add(ServerEntry(src, "1"))
        }
        return out
    }

    private suspend fun resolveServer(
        server: ServerEntry,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val url = server.url
        val label = languageLabel(server.languageId)

        // Wrapped embed: https://nupload.my/iframe/?url=<encoded target> -> the real host (e.g. voe.sx).
        val embedded = queryParam(url, "url")
        if (!embedded.isNullOrBlank() && embedded.startsWith("http")) {
            return extract(embedded, url, label, subtitleCallback, callback)
        }

        // Wrapped player: https://nupload.my/watch/<id> -> obfuscated page that exposes an HLS master.
        if (url.contains("nupload.", ignoreCase = true) && url.contains("/watch/", ignoreCase = true)) {
            val hls = resolveNuploadHls(url, pageUrl) ?: return false
            callback(buildHlsLink("Nupload · $label", hls, url))
            return true
        }

        return extract(url, pageUrl, label, subtitleCallback, callback)
    }

    private suspend fun extract(
        url: String,
        referer: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        var found = false
        loadExtractor(url, referer, subtitleCallback) { link ->
            found = true
            callback(LabeledLink(link, "${link.name.ifBlank { "Servidor" }} · $label"))
        }
        return found
    }

    private suspend fun resolveNuploadHls(watchUrl: String, pageUrl: String): String? {
        val html = app.get(
            watchUrl,
            headers = mapOf(
                "Accept-Language" to "es-ES,es;q=0.9",
                "Referer" to pageUrl,
                "User-Agent" to USER_AGENT,
            ),
        ).text

        val decoded = decodeNuploadBase(html) ?: return null
        val token = decodeNuploadToken(html) ?: return null
        val master = "${decoded}?s=$token"

        return try {
            val resolved = app.get(
                master,
                allowRedirects = true,
                headers = mapOf(
                    "Referer" to watchUrl,
                    "User-Agent" to USER_AGENT,
                ),
            ).url
            resolved.takeIf { it.startsWith("http") } ?: master
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            master
        }
    }

    /**
     * The nupload watch page builds the stream base url with:
     *   var OUT = ""; ARR.forEach(function (v) { OUT += String.fromCharCode(parseInt(atob(v).replace(/\D/g,'')) - 4457660); });
     * Variable names are randomized, so resolve them by structure.
     */
    private fun decodeNuploadBase(html: String): String? {
        val build = Regex("""var\s+(\w+)\s*=\s*""\s*;\s*(\w+)\.forEach""").find(html) ?: return null
        val arrayVar = build.groupValues[2]
        val array = Regex("""var\s+${Regex.escape(arrayVar)}\s*=\s*\[([^\]]*)]""")
            .find(html)?.groupValues?.getOrNull(1) ?: return null

        val values = Regex("\"([^\"]+)\"").findAll(array).map { it.groupValues[1] }.toList()
        if (values.isEmpty()) return null

        val sb = StringBuilder()
        for (value in values) {
            val raw = try {
                String(Base64.decode(value, Base64.DEFAULT))
            } catch (e: Exception) {
                continue
            }
            val number = raw.filter { it.isDigit() }.toLongOrNull() ?: continue
            val code = (number - 4_457_660L).toInt()
            if (code in 0..0x10FFFF) sb.append(code.toChar())
        }
        return sb.toString().takeIf { it.startsWith("http") }
    }

    private fun decodeNuploadToken(html: String): String? {
        val tokenVar = Regex("""\+"\?s="\+\s*(\w+)""").find(html)?.groupValues?.getOrNull(1) ?: return null
        return Regex("""var\s+${Regex.escape(tokenVar)}\s*=\s*"([^"]+)""")
            .find(html)?.groupValues?.getOrNull(1)
    }

    @Suppress("DEPRECATION")
    private fun buildHlsLink(name: String, url: String, referer: String): ExtractorLink = ExtractorLink(
        source = "nupload",
        name = name,
        url = url,
        referer = referer,
        quality = Qualities.Unknown.value,
        headers = mapOf(
            "Referer" to referer,
            "Origin" to "https://nupload.my",
            "User-Agent" to USER_AGENT,
        ),
        type = ExtractorLinkType.M3U8,
    )

    private fun languageLabel(id: String): String = when (id.trim()) {
        "2" -> "Subtitulado"
        else -> "Castellano"
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private suspend fun fetchDoc(url: String): Document {
        val html = app.get(
            url,
            headers = mapOf(
                "Accept-Language" to "es-ES,es;q=0.9",
                "User-Agent" to USER_AGENT,
            ),
        ).text
        return Jsoup.parse(html, BASE_URL)
    }

    private fun readCurrentItem(doc: Document): JSONObject? {
        val raw = doc.selectFirst("script#pelisflix-current-item")?.data() ?: return null
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            null
        }
    }

    private fun absolutize(url: String): String {
        val trimmed = url.trim()
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("/") -> BASE_URL + trimmed
            trimmed.isEmpty() -> BASE_URL
            else -> "$BASE_URL/$trimmed"
        }
    }

    private fun queryParam(url: String, key: String): String? {
        val start = url.indexOf('?')
        if (start < 0) return null
        for (pair in url.substring(start + 1).split('&')) {
            val eq = pair.indexOf('=')
            if (eq < 0) continue
            if (pair.substring(0, eq).equals(key, ignoreCase = true)) {
                val value = pair.substring(eq + 1)
                return try {
                    URLDecoder.decode(value, "UTF-8")
                } catch (e: Exception) {
                    value
                }
            }
        }
        return null
    }

    private fun extractYear(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        return Regex("\\b(19|20)\\d{2}\\b").find(text)?.value?.toIntOrNull()
    }

    private fun extractDuration(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        return Regex("(\\d+)\\s*min", RegexOption.IGNORE_CASE).find(text)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun parseRating(text: String): Double? {
        val match = Regex("\\d+(?:[.,]\\d+)?").find(text)?.value ?: return null
        return match.replace(',', '.').toDoubleOrNull()
    }
}

@Suppress("DEPRECATION")
private class LabeledLink(original: ExtractorLink, displayName: String) : ExtractorLink(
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

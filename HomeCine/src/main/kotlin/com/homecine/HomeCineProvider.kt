package com.homecine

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
import java.net.URLEncoder
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private const val BASE_URL = "https://www3.homecine.to"

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

// Per-server extraction budget so one dead host cannot starve the remaining
// servers inside the global loadLinks timeout.
private const val EXTRACT_TIMEOUT_MS = 20_000L

private val YEAR_IN_TITLE = Regex("\\s*\\((?:19|20)\\d{2}\\)\\s*$")
private val GENERIC_NON_DETAIL_PATHS = setOf(
    "genre",
    "release-year",
    "country",
    "stars",
    "director",
    "episode",
    "series",
    "peliculas-nuevas",
    "cartelera",
    "page",
    "most-viewed",
    "mas-favoritas",
    "mas-rating",
    "wp-content",
    "wp-json",
    "feed",
)

// Full genre catalogue exposed by the site menu. The /genre/<slug> pages mix
// movies and series, so every entry is browsed twice through the post-type
// filters: /peliculas-nuevas?tax_category[]=<slug> and /series?tax_category[]=<slug>.
// Two labels repeat on purpose: homecine.to keeps separate taxonomies
// ("Comedia" and "Comedia (s)" are different terms with different content).
private val GENRE_ROWS: List<Pair<String, String>> = listOf(
    "Acción" to "accion",
    "Action & Adventure" to "action-adventure",
    "Animación" to "animacion",
    "Aventura" to "aventura",
    "Bélica" to "belica",
    "Biografía" to "biografia",
    "Ciencia ficción" to "ciencia-ficcion",
    "Comedia" to "peliculas-de-comedia",
    "Comedia (s)" to "comedia",
    "Crimen" to "crimen",
    "Deporte" to "deporte",
    "Drama" to "drama",
    "Familia" to "familia",
    "Fantasía" to "fantasia",
    "Guerra" to "guerra",
    "Historia" to "historia",
    "Misterio" to "misterio",
    "Música" to "musica",
    "Película de TV" to "pelicula-de-tv",
    "Romance" to "romance",
    "Sci-Fi & Fantasy" to "sci-fi-fantasy",
    "Soap" to "soap",
    "Suspense" to "suspense",
    "Talk" to "talk",
    "Terror" to "terror",
    "War & Politics" to "war-politics",
    "Western" to "western",
)

// These taxonomies only exist for TV series; the movie filter for them is empty
// (verified against the site), so no "Películas:" row is generated for them.
private val SERIES_ONLY_GENRES = setOf("sci-fi-fantasy", "soap", "talk", "war-politics")

// Years the site itself lists in its release-year filter. The range is sparse
// (several decades only have a handful of years), so it is kept explicit.
private val RELEASE_YEARS: List<Int> =
    (2026 downTo 1950) + (1947 downTo 1939) + listOf(1937, 1933, 1931, 1930, 1922)

private data class ServerEntry(
    val url: String,
    val label: String,
)

private data class AboutInfo(
    val cast: List<String>,
    val genres: List<String>,
)

class HomeCineProvider : MainAPI() {
    override var mainUrl = BASE_URL
    override var name = "HomeCine"
    override var lang = "es"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true

    override val mainPage = buildList {
        add(MainPageData(name = "Películas", data = "$BASE_URL/peliculas-nuevas/"))
        add(MainPageData(name = "Series", data = "$BASE_URL/series/"))
        GENRE_ROWS.forEach { (label, slug) ->
            if (slug !in SERIES_ONLY_GENRES) {
                add(
                    MainPageData(
                        name = "Películas: $label",
                        data = "$BASE_URL/peliculas-nuevas?tax_category%5B%5D=$slug",
                    ),
                )
            }
            add(
                MainPageData(
                    name = "Series: $label",
                    data = "$BASE_URL/series?tax_category%5B%5D=$slug",
                ),
            )
        }
        RELEASE_YEARS.forEach { year ->
            add(MainPageData(name = "Año $year", data = "$BASE_URL/release-year/$year"))
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        return try {
            val doc = fetchDoc(buildPageUrl(request.data, page)) ?: return null
            val items = parseCards(doc)
            if (items.isEmpty()) return null
            newHomePageResponse(request, items, hasNextPage(doc, page))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return try {
            val q = query.trim()
            if (q.isEmpty()) return emptyList()
            val url = "$BASE_URL/?s=" + URLEncoder.encode(q, "UTF-8")
            val doc = fetchDoc(url) ?: return emptyList()
            parseCards(doc)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        return try {
            val doc = fetchDoc(url) ?: return null
            val isSeries = url.contains("/series/", ignoreCase = true) || doc.selectFirst("#seasons") != null
            if (isSeries) loadSeries(url, doc) else loadMovie(url, doc)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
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
            val doc = fetchDoc(data) ?: return false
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
            results.any { it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    // ---------------------------------------------------------------------------------------
    // Listing / cards
    // ---------------------------------------------------------------------------------------

    private fun buildPageUrl(data: String, page: Int): String {
        if (page <= 1) return data
        // Filter pages carry a query string, and the site expects the page segment
        // before it: /peliculas-nuevas/page/2?tax_category[]=accion
        val queryStart = data.indexOf('?')
        val path = if (queryStart >= 0) data.substring(0, queryStart) else data
        val query = if (queryStart >= 0) data.substring(queryStart) else ""
        val clean = path.replace(Regex("/page/\\d+/?$"), "/").trimEnd('/')
        return "$clean/page/$page$query"
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val next = page + 1
        return doc.select("ul.pagination a[href], nav.pagination a[href], .pagination a[href]").any { element ->
            element.attr("href").contains("/page/$next")
        }
    }

    private fun parseCards(root: Element): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        for (card in root.select("div.movies-list div[data-movie-id], div[data-movie-id].ml-item")) {
            val anchor = card.selectFirst("a.ml-mask[href]")
                ?: card.selectFirst("a[href]")
                ?: continue
            val href = absolutize(anchor.attr("href"))
            val isSeries = href.contains("/series/", ignoreCase = true)
            if (!isSeries && !isMovieDetail(href)) continue

            val title = (card.selectFirst("h2")?.text()
                ?: card.selectFirst(".qtip-title")?.text()
                ?: anchor.attr("oldtitle").ifBlank { anchor.attr("title") })
                .replace(YEAR_IN_TITLE, "")
                .trim()
            if (title.isEmpty()) continue

            val poster = card.selectFirst("img[data-original]")?.attr("data-original")
                ?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("img[data-src]")?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("img[src]")?.attr("src")?.takeIf { it.isNotBlank() }

            if (isSeries) {
                out.add(
                    newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                        this.posterUrl = poster?.let { absolutize(it) }
                    },
                )
            } else {
                out.add(
                    newMovieSearchResponse(title, href, TvType.Movie) {
                        this.posterUrl = poster?.let { absolutize(it) }
                    },
                )
            }
        }
        return out.distinctBy { it.url }
    }

    private fun isMovieDetail(href: String): Boolean {
        val path = href.removePrefix(BASE_URL).trim('/')
        if (path.isEmpty() || path.contains('?')) return false
        val firstSegment = path.substringBefore('/')
        return firstSegment.isNotEmpty() && firstSegment !in GENERIC_NON_DETAIL_PATHS
    }

    // ---------------------------------------------------------------------------------------
    // Detail pages
    // ---------------------------------------------------------------------------------------

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val title = readTitle(doc) ?: return null
        val poster = readPoster(doc)
        val plot = readPlot(doc)
        val year = readYear(doc)
        val duration = readDuration(doc)
        val rating = readRating(doc)
        val about = readAbout(doc)

        return newMovieLoadResponse(title, url, TvType.Movie, dataUrl = url) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.duration = duration
            this.tags = about.genres
            addActors(about.cast)
            if (rating != null) addScore(rating.toString())
        }
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val title = readTitle(doc) ?: return null
        val poster = readPoster(doc)
        val plot = readPlot(doc)
        val year = readYear(doc)
        val rating = readRating(doc)
        val about = readAbout(doc)
        val episodes = parseEpisodes(doc)

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = about.genres
            addActors(about.cast)
            if (rating != null) addScore(rating.toString())
        }
    }

    private fun readTitle(doc: Document): String? {
        val raw = doc.selectFirst(".mvic-desc [itemprop='name']")?.text()
            ?: doc.selectFirst(".mvic-desc h1, .mvic-desc h3")?.text()
            ?: doc.selectFirst("h1[itemprop='name']")?.text()
            ?: return null
        val title = raw.replace(YEAR_IN_TITLE, "").trim()
        return title.ifEmpty { null }
    }

    private fun readPoster(doc: Document): String? {
        val raw = doc.selectFirst(".mvic-thumb img[itemprop='image']")?.attr("src")
            ?: doc.selectFirst(".mvic-thumb img[src]")?.attr("src")
            ?: doc.selectFirst("meta[property='og:image']")?.attr("content")
            ?: return null
        return absolutize(raw)
    }

    private fun readPlot(doc: Document): String? {
        val description = doc.selectFirst("div[itemprop='description'] .f-desc")
            ?: doc.selectFirst("div[itemprop='description']")
            ?: return null
        val plot = description.text().trim()
        return plot.ifBlank { null }
    }

    private fun readYear(doc: Document): Int? {
        val text = doc.selectFirst(".mvic-info a[href*='/release-year/']")?.text()
            ?: doc.selectFirst("a[href*='/release-year/']")?.text()
            ?: return null
        return Regex("(?:19|20)\\d{2}").find(text)?.value?.toIntOrNull()
    }

    private fun readDuration(doc: Document): Int? {
        val text = doc.selectFirst("[itemprop='duration']")?.text() ?: return null
        return Regex("(\\d+)\\s*min", RegexOption.IGNORE_CASE).find(text)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun readRating(doc: Document): Double? {
        val text = doc.selectFirst("span.imdb-r, .imdb_r [itemprop='ratingValue']")?.text() ?: return null
        return Regex("\\d+(?:[.,]\\d+)?").find(text)?.value?.replace(',', '.')?.toDoubleOrNull()
    }

    private fun readAbout(doc: Document): AboutInfo {
        val section = doc.selectFirst(".mvic-info") ?: return AboutInfo(emptyList(), emptyList())
        val genres = section.select("a[href*='/genre/']")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val cast = section.select("a[href*='/stars/']")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return AboutInfo(cast, genres)
    }

    private fun parseEpisodes(doc: Document): List<Episode> {
        val out = ArrayList<Episode>()
        val seasons = doc.select("#seasons .tvseason")

        if (seasons.isNotEmpty()) {
            for ((index, season) in seasons.withIndex()) {
                val seasonLabel = season.selectFirst(".les-title")?.text()?.trim().orEmpty()
                val seasonNumber = Regex("(\\d+)").find(seasonLabel)?.value?.toIntOrNull()
                    ?: (index + 1)

                for (anchor in season.select(".les-content a[href]")) {
                    val href = absolutize(anchor.attr("href"))
                    if (!href.contains("/episode/", ignoreCase = true)) continue

                    val text = anchor.text().trim()
                    val episodeNumber = extractEpisodeNumber(href, text)
                    val name = text
                        .replace(Regex("^Episode\\s+", RegexOption.IGNORE_CASE), "Episodio ")
                        .ifBlank { "Episodio $episodeNumber" }

                    out.add(
                        newEpisode(url = href, initializer = {
                            this.name = name
                            this.season = seasonNumber
                            this.episode = episodeNumber
                        }),
                    )
                }
            }
        } else {
            for (anchor in doc.select("a[href*='/episode/']")) {
                val href = absolutize(anchor.attr("href"))
                val text = anchor.text().trim()
                val episodeNumber = extractEpisodeNumber(href, text)
                val seasonNumber = Regex(
                    "(?:temporada|season)-(\\d+)-(?:capitulo|episodio|episode)-\\d+",
                    RegexOption.IGNORE_CASE,
                ).find(href)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1

                out.add(
                    newEpisode(url = href, initializer = {
                        this.name = text.ifBlank { "Episodio $episodeNumber" }
                        this.season = seasonNumber
                        this.episode = episodeNumber
                    }),
                )
            }
        }

        return out.distinctBy { it.data }
    }

    private fun extractEpisodeNumber(href: String, text: String): Int {
        Regex("(\\d+)").find(text)?.value?.toIntOrNull()?.let { return it }
        return Regex(
            "(?:temporada|season)-(\\d+)-(?:capitulo|episodio|episode)-(\\d+)",
            RegexOption.IGNORE_CASE,
        ).find(href)?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
    }

    // ---------------------------------------------------------------------------------------
    // Links
    // ---------------------------------------------------------------------------------------

    private fun readServers(doc: Document): List<ServerEntry> {
        val labels = HashMap<String, String>()
        for (anchor in doc.select(".player_nav .les-content a[href^='#']")) {
            val id = anchor.attr("href").removePrefix("#")
            val text = anchor.text().trim()
            if (id.isNotEmpty() && text.isNotEmpty()) labels[id] = text
        }

        val out = ArrayList<ServerEntry>()
        val seen = HashSet<String>()
        for (tab in doc.select("#player2 div[id^='tab'], div[id^='tab']")) {
            val iframe = tab.selectFirst("iframe[src], iframe[data-src], iframe[data-lazy-src]") ?: continue
            val src = (iframe.attr("data-src").takeIf { it.isNotBlank() }
                ?: iframe.attr("data-lazy-src").takeIf { it.isNotBlank() }
                ?: iframe.attr("src")).trim()
            if (src.isEmpty() || src == "about:blank") continue

            val absolute = absolutize(src)
            if (absolute.contains("youtube.com", true) || absolute.contains("youtu.be", true)) continue
            if (!seen.add(absolute)) continue

            out.add(ServerEntry(absolute, labels[tab.id()] ?: "Servidor"))
        }
        return out
    }

    private suspend fun resolveServer(
        server: ServerEntry,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val label = server.label.ifBlank { "Servidor" }
        val cleanUrl = server.url.substringBefore('?')
        if (cleanUrl.endsWith(".mp4", ignoreCase = true) || cleanUrl.endsWith(".m3u8", ignoreCase = true)) {
            callback(buildDirectLink(server.url, label, pageUrl))
            return true
        }

        var found = false
        try {
            loadExtractor(server.url, pageUrl, subtitleCallback) { link ->
                found = true
                callback(createLabeledLink(link, "${link.name.ifBlank { "Servidor" }} · $label"))
            }
            if (!found && server.url.contains("homecine.", true)) {
                val embedDoc = fetchDoc(server.url)
                val innerIframe = embedDoc?.selectFirst("iframe[src], iframe[data-src]")
                val innerSrc = (innerIframe?.attr("data-src")?.takeIf { it.isNotBlank() }
                    ?: innerIframe?.attr("src"))?.trim()
                if (!innerSrc.isNullOrEmpty() && innerSrc != "about:blank") {
                    val targetUrl = absolutize(innerSrc)
                    loadExtractor(targetUrl, server.url, subtitleCallback) { link ->
                        found = true
                        callback(createLabeledLink(link, "${link.name.ifBlank { "Servidor" }} · $label"))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            found = false
        }
        return found
    }

    @Suppress("DEPRECATION")
    private fun buildDirectLink(url: String, label: String, referer: String): ExtractorLink = ExtractorLink(
        source = "homecine",
        name = "HomeCine · $label",
        url = url,
        referer = referer,
        quality = Qualities.Unknown.value,
        headers = mapOf(
            "User-Agent" to USER_AGENT,
            "Referer" to referer,
        ),
        type = if (url.contains(".m3u8", ignoreCase = true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO,
    )

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private suspend fun fetchDoc(url: String): Document? {
        return try {
            val absoluteUrl = absolutize(url)
            val html = app.get(
                absoluteUrl,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                    "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                ),
            ).text
            if (html.isBlank()) return null
            Jsoup.parse(html, BASE_URL)
        } catch (e: CancellationException) {
            throw e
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

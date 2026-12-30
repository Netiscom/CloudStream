package com.hdfull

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
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

private const val DEFAULT_BASE_URL = "https://hdfull.lifestyle"

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private val YEAR_REGEX = Regex("""\b((?:19|20)\d{2})\b""")
private val ISO_DURATION_REGEX = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""", RegexOption.IGNORE_CASE)
private val EPISODE_URL_REGEX = Regex("""/series/([^/]+)/temporada/(\d+)/episodio/(\d+)""", RegexOption.IGNORE_CASE)
private val SEASON_URL_REGEX = Regex("""/series/[^/]+/temporada/(\d+)/?$""", RegexOption.IGNORE_CASE)
private val EP_PREFIX_REGEX = Regex("""^\d+\.\s*""")
private val VOD_PATH_REGEX = Regex("""/vod-[a-z-]+/v\d+/[^"'\s<>]+\.mp4(?:\?[^"'\s<>]*)?""", RegexOption.IGNORE_CASE)

private val MOVIE_CATEGORIES: List<Pair<String, String>> = listOf(
    "Anime" to "anime",
    "Documentales" to "documentales",
    "Terror" to "terror",
    "AcciÃ³n" to "accion",
    "En familia" to "ver-en-familia",
    "EspaÃ±olas" to "espanolas",
    "RomÃ¡nticas" to "romanticas",
    "Navidad" to "navidad",
    "Comedia" to "comedia",
    "Del oeste" to "oeste",
    "Ciencia ficciÃ³n" to "ciencia-ficcion",
    "Zombies" to "zombies",
    "Basadas en hechos reales" to "hechos-reales",
    "Cristianas" to "cristianas",
    "Comedia espaÃ±ola" to "espanolas-comedia",
    "AnimaciÃ³n" to "animacion",
    "Perros" to "perros",
    "Cine clÃ¡sico" to "cine-clasico",
    "Halloween" to "halloween",
    "Vampiros" to "vampiros",
    "Aventuras" to "aventuras",
    "Suspense" to "suspense",
    "Guerra" to "guerra",
    "Tiburones" to "tiburones",
)

private val SERIES_CATEGORIES: List<Pair<String, String>> = listOf(
    "Turcas" to "turcas",
    "EspaÃ±olas" to "espanolas",
    "Telenovelas" to "telenovelas",
    "Coreanas" to "coreanas",
    "PolicÃ­acas" to "policiacas",
    "HistÃ³ricas" to "historicas",
    "De Ã©poca" to "epoca",
    "De los 90" to "anos-90",
    "Infantiles" to "infantiles",
    "Juveniles" to "juveniles",
    "RomÃ¡nticas" to "romanticas",
    "Antiguas" to "antiguas",
    "Animadas" to "animadas",
    "De abogados" to "abogados",
    "Francesas" to "francesas",
    "Vampiros" to "vampiros",
    "Terror" to "terror",
    "Ciencia ficciÃ³n" to "ciencia-ficcion",
    "De los 80" to "anos-80",
    "Zombies" to "zombies",
    "Misterio" to "misterio",
    "Comedia" to "comedia",
    "Mafia" to "mafia",
    "Turcas de amor" to "turcas-amor",
)

private val MOVIE_CATEGORY_SLUGS = MOVIE_CATEGORIES.map { it.second }.toSet()
private val SERIES_CATEGORY_SLUGS = SERIES_CATEGORIES.map { it.second }.toSet()

private data class LdMetadata(
    val title: String?,
    val description: String?,
    val posterUrl: String?,
    val backgroundPosterUrl: String?,
    val year: Int?,
    val durationMinutes: Int?,
    val rating: Double?,
    val genres: List<String>,
    val actors: List<String>,
    val contentUrl: String?,
)

class HdFullProvider(
    private val settings: HdFullSettings? = null,
) : MainAPI() {
    override var mainUrl: String
        get() = settings?.getBaseUrl() ?: DEFAULT_BASE_URL
        set(_) {}
    override var name = "HDFull"
    override var lang = "es"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true
    override val hasQuickSearch = true

    private val host: String
        get() = mainUrl.removePrefix("https://").removePrefix("http://").substringBefore('/')

    override val mainPage = buildList {
        add(MainPageData(name = "PelÃ­culas", data = "list:/peliculas"))
        add(MainPageData(name = "Series", data = "list:/series"))
        add(MainPageData(name = "Novedades", data = "list:/nuevo"))
        MOVIE_CATEGORIES.forEach { (label, slug) ->
            add(MainPageData(name = "PelÃ­culas: $label", data = "list:/peliculas/$slug"))
        }
        SERIES_CATEGORIES.forEach { (label, slug) ->
            add(MainPageData(name = "Series: $label", data = "list:/series/$slug"))
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        return try {
            val path = request.data.removePrefix("list:")
            val url = if (page <= 1) "$mainUrl$path" else "$mainUrl$path/page/$page"
            val doc = fetchDoc(url) ?: return null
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
            val payload = JSONObject()
                .put("host", host)
                .put("locale", "es")
                .put("searchTerm", q)
                .toString()
            val body = app.post(
                "$mainUrl/search-route",
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "application/json, text/plain, */*",
                    "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                    "Content-Type" to "application/json",
                    "Origin" to mainUrl,
                    "Referer" to "$mainUrl/",
                ),
                requestBody = payload.toRequestBody("application/json; charset=utf-8".toMediaType()),
            ).text
            if (body.isBlank()) return emptyList()
            val json = JSONObject(body)
            val arr = json.optJSONArray("data") ?: return emptyList()
            val out = ArrayList<SearchResponse>()
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val slug = item.optString("slug").trim()
                if (slug.isEmpty()) continue
                val isSeries = item.optString("type").equals("serie", ignoreCase = true)
                val href = "$mainUrl/" + (if (isSeries) "series" else "peliculas") + "/" + slug
                if (!seen.add(href)) continue
                val title = item.optString("title").trim()
                    .ifEmpty { item.optString("title_with_prefix").trim() }
                if (title.isEmpty()) continue
                val poster = searchPoster(item.optString("poster_path"))
                val year = YEAR_REGEX.find(item.optString("release_date"))
                    ?.groupValues?.get(1)?.toIntOrNull()
                if (isSeries) {
                    out.add(
                        newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                            this.posterUrl = poster
                            this.year = year
                        },
                    )
                } else {
                    out.add(
                        newMovieSearchResponse(title, href, TvType.Movie) {
                            this.posterUrl = poster
                            this.year = year
                        },
                    )
                }
            }
            out
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        return try {
            val doc = fetchDoc(url) ?: return null
            val isSeries = url.contains("/series/", ignoreCase = true) ||
                doc.select("script[type=application/ld+json]").any { it.data().contains("\"TVSeries\"") }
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
            val pageUrl = data
            val doc = fetchDoc(pageUrl) ?: return false
            val html = doc.outerHtml()
            val videoUrl = extractVideoUrl(doc, html) ?: return false

            val clean = videoUrl.substringBefore('?')
            if (clean.endsWith(".mp4", ignoreCase = true) || clean.endsWith(".m3u8", ignoreCase = true)) {
                val quality = extractQuality(videoUrl)
                val label = if (quality != null) "HDFull Â· ${quality}p" else "HDFull"
                callback(
                    ExtractorLink(
                        source = "HDFull",
                        name = label,
                        url = videoUrl,
                        referer = pageUrl,
                        quality = quality ?: Qualities.Unknown.value,
                        headers = mapOf(
                            "User-Agent" to USER_AGENT,
                            "Referer" to pageUrl,
                            "Accept" to "*/*",
                        ),
                        type = if (clean.endsWith(".m3u8", ignoreCase = true)) {
                            ExtractorLinkType.M3U8
                        } else {
                            ExtractorLinkType.VIDEO
                        },
                    ),
                )
                return true
            }

            var found = false
            try {
                loadExtractor(videoUrl, pageUrl, subtitleCallback) { link ->
                    found = true
                    callback(createLabeledLink(link, link.name.ifBlank { "HDFull" }))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                found = false
            }
            found
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    // ---------------------------------------------------------------------------------------
    // Listing / cards
    // ---------------------------------------------------------------------------------------

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val next = page + 1
        val nav = doc.selectFirst("nav[aria-label=Pagination]") ?: return false
        return nav.select("a[href]").any { a ->
            a.attr("href").trimEnd('/').endsWith("/page/$next")
        }
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        for (card in doc.select("a.m-card[href]")) {
            val rawHref = card.attr("href").trim()
            val href = absolutize(rawHref)
            val isSeries = href.contains("/series/", ignoreCase = true)
            val isMovie = href.contains("/peliculas/", ignoreCase = true)
            if (!isSeries && !isMovie) continue

            val slug = href.substringAfterLast('/').lowercase(Locale.ROOT)
            if (isSeries && slug in SERIES_CATEGORY_SLUGS) continue
            if (isMovie && slug in MOVIE_CATEGORY_SLUGS) continue

            val title = (card.selectFirst("div.m-card__media > div > span")?.text()
                ?: card.selectFirst("img")?.attr("alt").orEmpty()).trim()
            if (title.isEmpty()) continue
            if (!seen.add(href)) continue

            val poster = extractImgSrc(card.selectFirst("img"))
            val meta = card.attr("data-meta")
            val year = YEAR_REGEX.find(meta)?.groupValues?.get(1)?.toIntOrNull()

            if (isSeries) {
                out.add(
                    newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                        this.posterUrl = poster
                        this.year = year
                    },
                )
            } else {
                out.add(
                    newMovieSearchResponse(title, href, TvType.Movie) {
                        this.posterUrl = poster
                        this.year = year
                    },
                )
            }
        }
        return out
    }

    // ---------------------------------------------------------------------------------------
    // Details (JSON-LD)
    // ---------------------------------------------------------------------------------------

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val ld = parseJsonLd(doc)
        val title = ld.title ?: readFallbackTitle(doc) ?: return null
        val recommendations = parseCards(doc).filter { it.url != url }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = ld.posterUrl
            this.backgroundPosterUrl = ld.backgroundPosterUrl
            this.plot = ld.description
            this.year = ld.year
            this.duration = ld.durationMinutes
            this.tags = ld.genres.takeIf { it.isNotEmpty() }
            this.recommendations = recommendations.takeIf { it.isNotEmpty() }
            if (ld.rating != null) addScore(ld.rating.toString())
            if (ld.actors.isNotEmpty()) addActors(ld.actors)
        }
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val ld = parseJsonLd(doc)
        val title = ld.title ?: readFallbackTitle(doc) ?: return null
        val recommendations = parseCards(doc).filter { it.url != url }
        val seasons = readSeasonUrls(doc, url)
        val episodes = if (seasons.isEmpty()) emptyList() else fetchEpisodes(seasons)

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = ld.posterUrl
            this.backgroundPosterUrl = ld.backgroundPosterUrl
            this.plot = ld.description
            this.year = ld.year
            this.tags = ld.genres.takeIf { it.isNotEmpty() }
            this.recommendations = recommendations.takeIf { it.isNotEmpty() }
            if (ld.rating != null) addScore(ld.rating.toString())
            if (ld.actors.isNotEmpty()) addActors(ld.actors)
        }
    }

    private fun readFallbackTitle(doc: Document): String? {
        val h1: Element? = doc.selectFirst("h1")
        return h1?.text()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun readSeasonUrls(doc: Document, seriesUrl: String): List<String> {
        val base = seriesUrl.substringBefore('?').trimEnd('/')
        val out = LinkedHashSet<String>()
        for (a in doc.select("a[href]")) {
            val href = absolutize(a.attr("href")).substringBefore('?')
            val match = SEASON_URL_REGEX.find(href) ?: continue
            if (!href.contains("/series/", ignoreCase = true)) continue
            // Keep only season links that belong to this series.
            if (!href.startsWith(base + "/temporada/", ignoreCase = true)) continue
            if (match.groupValues[1].isNotEmpty()) out.add(href)
        }
        return out.sortedBy { SEASON_URL_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
    }

    private suspend fun fetchEpisodes(seasonUrls: List<String>): List<Episode> {
        val lists = seasonUrls.amap { seasonUrl ->
            val doc = fetchDoc(seasonUrl) ?: return@amap emptyList<Episode>()
            parseEpisodeCards(doc)
        }
        return lists.flatten().sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
    }

    private fun parseEpisodeCards(doc: Document): List<Episode> {
        val out = ArrayList<Episode>()
        val seen = HashSet<String>()
        for (card in doc.select("a.m-post[href]")) {
            val href = absolutize(card.attr("href"))
            val match = EPISODE_URL_REGEX.find(href) ?: continue
            if (!seen.add(href)) continue
            val season = match.groupValues[2].toIntOrNull() ?: continue
            val episode = match.groupValues[3].toIntOrNull() ?: continue
            val titleText = card.selectFirst(".m-post__title")?.text()?.trim().orEmpty()
            val name = titleText.replace(EP_PREFIX_REGEX, "").trim().ifEmpty { "Episodio $episode" }
            val description = card.selectFirst(".m-clamp2")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            val poster = extractImgSrc(card.selectFirst("img"))
            out.add(
                newEpisode(href) {
                    this.name = name
                    this.season = season
                    this.episode = episode
                    this.description = description
                    this.posterUrl = poster
                },
            )
        }
        return out
    }

    private fun parseJsonLd(doc: Document): LdMetadata {
        var title: String? = null
        var description: String? = null
        var posterUrl: String? = null
        var backgroundPosterUrl: String? = null
        var year: Int? = null
        var durationMinutes: Int? = null
        var rating: Double? = null
        val genres = ArrayList<String>()
        val actors = ArrayList<String>()
        var contentUrl: String? = null

        for (script in doc.select("script[type=application/ld+json]")) {
            val raw = script.data().trim()
            if (raw.isEmpty()) continue
            val obj = try {
                JSONObject(raw)
            } catch (_: Exception) {
                continue
            }
            when (obj.optString("@type")) {
                "VideoObject" -> {
                    if (contentUrl == null) {
                        contentUrl = obj.optString("contentUrl").takeIf { it.isNotBlank() }
                    }
                    if (title == null) title = obj.optString("name").takeIf { it.isNotBlank() }
                    if (description == null) description = obj.optString("description").takeIf { it.isNotBlank() }
                    if (durationMinutes == null) durationMinutes = parseIsoDuration(obj.optString("duration"))
                    readImage(obj, "thumbnailUrl")?.let { img ->
                        posterUrl = posterUrl ?: img
                    }
                }
                "Movie", "TVSeries" -> {
                    title = obj.optString("name").takeIf { it.isNotBlank() } ?: title
                    description = obj.optString("description").takeIf { it.isNotBlank() } ?: description
                    if (year == null) {
                        year = YEAR_REGEX.find(obj.optString("datePublished"))?.groupValues?.get(1)?.toIntOrNull()
                    }
                    if (durationMinutes == null) durationMinutes = parseIsoDuration(obj.optString("duration"))
                    readImage(obj, "image")?.let { img ->
                        posterUrl = posterUrl ?: img
                        backgroundPosterUrl = backgroundPosterUrl ?: img
                    }
                    obj.optJSONArray("genre")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val g = arr.optString(i).trim()
                            if (g.isNotEmpty()) genres.add(g)
                        }
                    }
                    obj.optJSONArray("actor")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val name = arr.optJSONObject(i)?.optString("name")?.trim()
                            if (!name.isNullOrEmpty()) actors.add(name)
                        }
                    }
                    obj.optJSONObject("aggregateRating")?.let { agg ->
                        val r = agg.optString("ratingValue").replace(',', '.').toDoubleOrNull()
                        if (r != null && r > 0.0) rating = r
                    }
                }
            }
        }

        if (contentUrl == null) {
            val hiddenVideo = doc.selectFirst("video[src]")?.attr("src")?.trim()
            if (!hiddenVideo.isNullOrEmpty() && !hiddenVideo.startsWith("data:")) {
                contentUrl = absolutize(hiddenVideo)
            }
        }

        return LdMetadata(
            title = title,
            description = description,
            posterUrl = posterUrl,
            backgroundPosterUrl = backgroundPosterUrl,
            year = year,
            durationMinutes = durationMinutes,
            rating = rating,
            genres = genres.distinct(),
            actors = actors.distinct(),
            contentUrl = contentUrl,
        )
    }

    private fun readImage(obj: JSONObject, key: String): String? {
        val value = obj.opt(key) ?: return null
        return when (value) {
            is String -> value.trim().takeIf { it.isNotEmpty() }
            is JSONObject -> value.optString("url").trim().takeIf { it.isNotEmpty() }
            is org.json.JSONArray -> {
                for (i in 0 until value.length()) {
                    val v = value.opt(i)
                    val url = when (v) {
                        is String -> v
                        is JSONObject -> v.optString("url")
                        else -> ""
                    }
                    if (url.isNotBlank()) return url.trim()
                }
                null
            }
            else -> null
        }
    }

    private fun parseIsoDuration(raw: String): Int? {
        if (raw.isBlank()) return null
        val match = ISO_DURATION_REGEX.find(raw) ?: return null
        val hours = match.groupValues[1].toIntOrNull() ?: 0
        val minutes = match.groupValues[2].toIntOrNull() ?: 0
        val seconds = match.groupValues[3].toIntOrNull() ?: 0
        val total = hours * 60 + minutes + if (seconds >= 30) 1 else 0
        return total.takeIf { it > 0 }
    }

    // ---------------------------------------------------------------------------------------
    // Video URL extraction
    // ---------------------------------------------------------------------------------------

    private fun extractVideoUrl(doc: Document, html: String): String? {
        // 1. Hidden movie player <video src="...">.
        for (video in doc.select("video[src]")) {
            val src = video.attr("src").trim()
            if (src.isNotEmpty() && !src.startsWith("data:") && !src.startsWith("blob:")) {
                return absolutize(src)
            }
        }

        // 2. JSON-LD VideoObject contentUrl.
        parseJsonLd(doc).contentUrl?.let { return it }

        // 3. ModernPlayer astro-island props: "videoUrl".
        for (island in doc.select("astro-island[props]")) {
            val props = island.attr("props")
            if (!props.contains("ModernPlayer") && !props.contains("videoUrl")) continue
            val decoded = Parser.unescapeEntities(props, false)
            val match = Regex(""""videoUrl"\s*:\s*\[\s*\d+\s*,\s*"([^"]+)"\s*\]""").find(decoded)
                ?: Regex(""""videoUrl"\s*:\s*"([^"]+)"""").find(decoded)
            val url = match?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            if (url != null) return absolutize(url)
        }

        // 4. Raw VOD URL in the HTML (HTML-escaped &amp; decoded by Jsoup).
        val text = Parser.unescapeEntities(html, false)
        VOD_PATH_REGEX.find(text)?.value?.let { path ->
            return absolutize(path)
        }

        // 5. Open Graph video.
        doc.select("meta[property]").firstOrNull {
            val prop = it.attr("property")
            prop == "og:video:url" || prop == "og:video"
        }?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }?.let { return absolutize(it) }

        return null
    }

    private fun extractQuality(url: String): Int? {
        val q = Regex("""[?&]q=(\d{3,4})""").find(url)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return q.takeIf { it > 0 }
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private suspend fun fetchDoc(url: String): Document? {
        return try {
            val target = absolutize(url)
            val res = app.get(
                target,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                    "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                    "Referer" to "$mainUrl/",
                ),
            )
            val html = res.text
            if (html.isBlank()) return null
            val doc = Jsoup.parse(html, mainUrl)
            if (doc.select("a.m-card[href]").isNotEmpty() ||
                doc.select("script[type=application/ld+json]").isNotEmpty() ||
                doc.select("video[src]").isNotEmpty()
            ) return doc
            // Respuesta sin contenido esperado (bloqueo/cf o dominio incorrecto): probar dominio por defecto.
            if (mainUrl != DEFAULT_BASE_URL) {
                val fallbackUrl = target.replace(mainUrl, DEFAULT_BASE_URL)
                if (fallbackUrl != target) {
                    val fb = app.get(
                        fallbackUrl,
                        headers = mapOf(
                            "User-Agent" to USER_AGENT,
                            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                            "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                            "Referer" to "$DEFAULT_BASE_URL/",
                        ),
                    ).text
                    if (fb.isNotBlank()) {
                        val fbDoc = Jsoup.parse(fb, DEFAULT_BASE_URL)
                        if (fbDoc.select("a.m-card[href]").isNotEmpty() ||
                            fbDoc.select("script[type=application/ld+json]").isNotEmpty() ||
                            fbDoc.select("video[src]").isNotEmpty()
                        ) return fbDoc
                    }
                }
            }
            doc
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Fallback al dominio por defecto si el configurado falla (dominio caído/mal escrito).
            if (mainUrl != DEFAULT_BASE_URL) {
                return try {
                    val fallbackUrl = absolutize(url).replace(mainUrl, DEFAULT_BASE_URL)
                    val fb = app.get(
                        fallbackUrl,
                        headers = mapOf(
                            "User-Agent" to USER_AGENT,
                            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                            "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                            "Referer" to "$DEFAULT_BASE_URL/",
                        ),
                    ).text
                    if (fb.isBlank()) null else Jsoup.parse(fb, DEFAULT_BASE_URL)
                } catch (_: Exception) {
                    null
                }
            }
            null
        }
    }

    private fun extractImgSrc(img: Element?): String? {
        if (img == null) return null
        val src = (img.attr("data-src").takeIf { it.isNotBlank() }
            ?: img.attr("data-lazy-src").takeIf { it.isNotBlank() }
            ?: img.attr("src")).trim()
        if (src.isEmpty() || src.startsWith("data:")) return null
        return absolutize(src)
    }

    private fun searchPoster(raw: String): String? {
        val path = raw.trim()
        if (path.isEmpty()) return null
        return when {
            path.startsWith("http://") || path.startsWith("https://") -> path
            else -> "https://image.tmdb.org/t/p/w342/${path.trimStart('/')}"
        }
    }

    private fun absolutize(url: String): String {
        val trimmed = url.trim()
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("/") -> mainUrl + trimmed
            trimmed.isEmpty() -> mainUrl
            else -> "$mainUrl/$trimmed"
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


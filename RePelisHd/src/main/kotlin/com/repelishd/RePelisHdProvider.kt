package com.repelishd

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
import com.lagradost.cloudstream3.utils.loadExtractor
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private const val BASE_URL = "https://repelis-hd.online"
private const val PLAYER_ORIGIN = "https://playlatinsrc.co"
private const val PLAYER_API_URL = "$PLAYER_ORIGIN/api/embed-links"

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private const val EXTRACT_TIMEOUT_MS = 20_000L

private val YEAR_REGEX = Regex("""\b((?:19|20)\d{2})\b""")
private val ISO_DURATION_REGEX = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?""", RegexOption.IGNORE_CASE)
private val EMBED_BODY_REGEX = Regex("""body:\s*JSON\.stringify\(\s*(\{.*?\})\s*\)""", RegexOption.DOT_MATCHES_ALL)
private val FIELD_TYPE_REGEX = Regex("""type:\s*['"]([^'"]+)['"]""")
private val FIELD_ID_REGEX = Regex("""id:\s*['"]([^'"]+)['"]""")
private val FIELD_TOKEN_REGEX = Regex("""token:\s*['"]([^'"]+)['"]""")
private val IMDB_ID_REGEX = Regex("""(tt\d{6,10})""")
private val EP_DATA_REGEX = Regex("""^(https://[^|]+)\|s=(\d+)\|e=(\d+)$""")

private val GENRES: List<Pair<String, String>> = listOf(
    "Acción" to "accion",
    "Acción y aventura" to "accion-y-aventura",
    "Animación" to "animacion",
    "Anime" to "anime",
    "Aventura" to "aventura",
    "Bélica" to "belica",
    "Ciencia ficción" to "ciencia-ficcion",
    "Ciencia ficción y fantasía" to "ciencia-ficcion-y-fantasia",
    "Comedia" to "comedia",
    "Crimen" to "crimen",
    "Documental" to "documental",
    "Drama" to "drama",
    "Familia" to "familia",
    "Fantasía" to "fantasia",
    "Guerra y política" to "guerra-y-politica",
    "Historia" to "historia",
    "Infantil" to "infantil",
    "Misterio" to "misterio",
    "Música" to "musica",
    "Película de TV" to "pelicula-de-tv",
    "Romance" to "romance",
    "Suspense" to "suspense",
    "Telenovela" to "telenovela",
    "Telerrealidad" to "telerrealidad",
    "Terror" to "terror",
    "Western" to "western",
)

private val YEAR_ROWS: List<Triple<String, String, String>> = listOf(
    Triple("Año 2026", "2026", "2026"),
    Triple("Año 2025", "2025", "2025"),
    Triple("Año 2024", "2024", "2024"),
    Triple("Año 2023", "2023", "2023"),
    Triple("Año 2022", "2022", "2022"),
    Triple("Año 2021", "2021", "2021"),
    Triple("Año 2020", "2020", "2020"),
    Triple("Años 2010–2019", "2010", "2019"),
    Triple("Años 2000–2009", "2000", "2009"),
    Triple("Años 1990–1999", "1990", "1999"),
    Triple("Clásicos (hasta 1989)", "1950", "1989"),
)

private data class EmbedSource(
    val url: String,
    val version: String,
    val name: String,
)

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
    val embedUrl: String?,
)

class RePelisHdProvider(
    private val filterPrefs: RePelisHdFilterPrefs,
) : MainAPI() {
    override var mainUrl = BASE_URL
    override var name = "RePelisHD"
    override var lang = "es"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true

    override val mainPage = buildList {
        add(MainPageData(name = "Películas (Recientes)", data = "row:reciente"))
        add(MainPageData(name = "Películas (Populares)", data = "row:popular"))
        add(MainPageData(name = "Últimos estrenos", data = "row:nuevo"))
        add(MainPageData(name = "Mejor valoradas (≥8)", data = "row:top8"))
        add(MainPageData(name = "Mejor valoradas (≥7)", data = "row:top7"))
        add(MainPageData(name = "Recién añadidas", data = "row:nuovo"))
        add(MainPageData(name = "Cine español", data = "row:espana"))
        add(MainPageData(name = "En cines", data = "path:/cine"))
        add(MainPageData(name = "Lo más visto", data = "path:/top-espana"))
        add(MainPageData(name = "Series", data = "row:tv"))
        GENRES.forEach { (label, slug) ->
            add(MainPageData(name = "Género: $label", data = "genre:$slug"))
        }
        YEAR_ROWS.forEach { (label, von, bis) ->
            add(MainPageData(name = label, data = "year:$von:$bis"))
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        return try {
            val state = filterPrefs.read()
            val data = request.data
            if (data.startsWith("path:")) {
                if (page > 1) return null
                val path = data.removePrefix("path:")
                val doc = fetchDoc("$BASE_URL$path") ?: return null
                val items = parseCards(doc, requiredAudioBadge = state.audio.takeIf { it.isNotBlank() })
                if (items.isEmpty()) return null
                return newHomePageResponse(request, items, hasNext = false)
            }

            val url = buildExplorarUrl(data, state, page)
            val doc = fetchDoc(url) ?: return null
            val items = parseCards(doc, requiredAudioBadge = null)
            if (items.isEmpty()) return null
            val hasNext = hasNextPage(doc, page)
            newHomePageResponse(request, items, hasNext)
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
            val state = filterPrefs.read()
            val params = LinkedHashMap<String, String>()
            params["q"] = q
            if (state.audio.isNotBlank()) params["ver"] = state.audio
            val doc = fetchDoc("$BASE_URL/explorar?${encodeParams(params)}") ?: return emptyList()
            parseCards(doc, requiredAudioBadge = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        return try {
            val doc = fetchDoc(url) ?: return null
            val isSeries = url.contains("/ver-serie/", ignoreCase = true)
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
            val state = filterPrefs.read()
            val targetAudio = state.audio.lowercase(Locale.ROOT)
            val epMatch = EP_DATA_REGEX.find(data)
            val sources: List<EmbedSource> = if (epMatch != null) {
                val baseEmbed = epMatch.groupValues[1]
                val season = epMatch.groupValues[2].toIntOrNull() ?: return false
                val episode = epMatch.groupValues[3].toIntOrNull() ?: return false
                fetchTvEpisodeSources(baseEmbed, season, episode, targetAudio)
            } else {
                fetchMovieSources(data, targetAudio)
            }
            if (sources.isEmpty()) return false

            val results = sources.amap { source ->
                withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
                    try {
                        resolveSource(source, subtitleCallback, callback)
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
    // URL building (combines row presets + FilterState from openSettings)
    // ---------------------------------------------------------------------------------------

    private fun buildExplorarUrl(rowData: String, state: FilterState, page: Int): String {
        val params = LinkedHashMap<String, String>()
        if (state.audio.isNotBlank()) params["ver"] = state.audio

        var allowUserSort = true
        var allowUserRating = true
        var allowUserYears = true
        var allowUserCountry = true

        when {
            rowData == "row:reciente" -> {
                params["t"] = "movie"
                params["sort"] = "reciente"
                allowUserSort = false
            }
            rowData == "row:popular" -> {
                params["t"] = "movie"
                params["sort"] = "popular"
                allowUserSort = false
            }
            rowData == "row:nuevo" -> {
                params["t"] = "movie"
                params["sort"] = "nuevo"
                allowUserSort = false
            }
            rowData == "row:top8" -> {
                params["t"] = "movie"
                params["v"] = "8"
                params["sort"] = "valoracion"
                allowUserSort = false
                allowUserRating = false
            }
            rowData == "row:top7" -> {
                params["t"] = "movie"
                params["v"] = "7"
                params["sort"] = "valoracion"
                allowUserSort = false
                allowUserRating = false
            }
            rowData == "row:nuovo" -> {
                params["nov"] = "nuovo"
                allowUserSort = false
            }
            rowData == "row:espana" -> {
                params["t"] = "movie"
                params["l"] = "espana"
                allowUserCountry = false
            }
            rowData == "row:tv" -> {
                params["t"] = "tv"
            }
            rowData.startsWith("genre:") -> {
                params["t"] = "movie"
                params["g"] = rowData.removePrefix("genre:")
            }
            rowData.startsWith("year:") -> {
                val parts = rowData.split(":")
                if (parts.size == 3) {
                    params["t"] = "movie"
                    params["von"] = parts[1]
                    params["bis"] = parts[2]
                    allowUserYears = false
                }
            }
        }

        if (allowUserSort && state.sort.isNotBlank()) params["sort"] = state.sort
        if (allowUserRating && state.minRating.isNotBlank()) params["v"] = state.minRating
        if (allowUserYears) {
            state.yearRange()?.let { (von, bis) ->
                params["von"] = von
                params["bis"] = bis
            }
        }
        if (allowUserCountry && state.country.isNotBlank()) params["l"] = state.country
        if (page > 1) params["page"] = page.toString()

        return "$BASE_URL/explorar?${encodeParams(params)}"
    }

    private fun encodeParams(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    // ---------------------------------------------------------------------------------------
    // Listing / cards
    // ---------------------------------------------------------------------------------------

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val next = page + 1
        return doc.select("div.carica a[href]").any { a ->
            val href = a.attr("href")
            href.contains("page=$next") && !href.contains("page=$next" + "0")
        }
    }

    private fun parseCards(doc: Document, requiredAudioBadge: String?): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        val badgeClass = when (requiredAudioBadge?.lowercase(Locale.ROOT)) {
            "castellano" -> "vers-castellano"
            "latino" -> "vers-latino"
            "subtitulado" -> "vers-subtitulado"
            else -> null
        }

        for (card in doc.select("a.cv[href]")) {
            val rawHref = card.attr("href").trim()
            val isSeries = rawHref.contains("/ver-serie/", ignoreCase = true)
            val isMovie = rawHref.contains("/ver-pelicula/", ignoreCase = true)
            if (!isSeries && !isMovie) continue

            if (badgeClass != null && card.selectFirst("b.$badgeClass") == null) continue

            val href = absolutize(rawHref)
            if (!seen.add(href)) continue

            val titleEl: Element? = card.selectFirst("div.cv-t")
            val imgEl: Element? = card.selectFirst("img")
            val title = (titleEl?.text()
                ?: card.attr("title").ifBlank { imgEl?.attr("alt").orEmpty() }).trim()
            if (title.isEmpty()) continue

            val poster = extractImgSrc(imgEl)
            val metaText = card.selectFirst("div.cv-m")?.text().orEmpty()
            val year = YEAR_REGEX.find(metaText)?.groupValues?.get(1)?.toIntOrNull()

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
    // Details (JSON-LD + playlatinsrc TV API)
    // ---------------------------------------------------------------------------------------

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val ld = parseJsonLd(doc)
        val title = ld.title ?: readFallbackTitle(doc) ?: return null
        val recommendations = parseCards(doc, requiredAudioBadge = null)
            .filter { it.url != url }
        val dataUrl = ld.embedUrl ?: url

        return newMovieLoadResponse(title, url, TvType.Movie, dataUrl) {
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
        val recommendations = parseCards(doc, requiredAudioBadge = null)
            .filter { it.url != url }
        val state = filterPrefs.read()
        val baseEmbed = ld.embedUrl?.substringBefore('?')
        val episodes = if (!baseEmbed.isNullOrBlank() && baseEmbed.contains("playlatinsrc.co", true)) {
            fetchTvEpisodes(baseEmbed, state.audio.ifBlank { FilterState.DEFAULT_AUDIO })
        } else {
            emptyList()
        }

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
        return h1?.ownText()?.trim()?.takeIf { it.isNotEmpty() }
            ?: h1?.text()?.replace(Regex("""\s*online\s+HD\s*$""", RegexOption.IGNORE_CASE), "")?.trim()?.takeIf { it.isNotEmpty() }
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
        var embedUrl: String? = null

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
                    if (embedUrl == null) {
                        embedUrl = obj.optString("embedUrl").takeIf { it.isNotBlank() }
                    }
                    if (title == null) {
                        title = obj.optString("name").takeIf { it.isNotBlank() }
                    }
                    if (description == null) {
                        description = obj.optString("description").takeIf { it.isNotBlank() }
                    }
                    if (durationMinutes == null) {
                        durationMinutes = parseIsoDuration(obj.optString("duration"))
                    }
                    val thumbs = obj.optJSONArray("thumbnailUrl")
                    if (thumbs != null) {
                        val list = jsonStringList(thumbs)
                        backgroundPosterUrl = backgroundPosterUrl ?: list.firstOrNull { it.contains("/w1280/") }
                        posterUrl = posterUrl ?: list.firstOrNull { it.contains("/w500/") } ?: list.lastOrNull()
                    }
                }
                "Movie", "TVSeries" -> {
                    title = obj.optString("name").takeIf { it.isNotBlank() } ?: title
                    description = obj.optString("description").takeIf { it.isNotBlank() } ?: description
                    if (year == null) {
                        year = YEAR_REGEX.find(obj.optString("datePublished"))?.groupValues?.get(1)?.toIntOrNull()
                    }
                    if (durationMinutes == null) {
                        durationMinutes = parseIsoDuration(obj.optString("duration"))
                    }
                    val imgArr = obj.optJSONArray("image")
                    if (imgArr != null) {
                        val list = jsonStringList(imgArr)
                        posterUrl = posterUrl ?: list.firstOrNull { it.contains("/w500/") } ?: list.firstOrNull()
                        backgroundPosterUrl = backgroundPosterUrl ?: list.firstOrNull { it.contains("/w1280/") }
                    } else {
                        val imgStr = obj.optString("image").takeIf { it.isNotBlank() }
                        posterUrl = posterUrl ?: imgStr
                    }
                    obj.optJSONArray("genre")?.let { genres.addAll(jsonStringList(it)) }
                    obj.optJSONArray("actor")?.let { actorArr ->
                        for (i in 0 until actorArr.length()) {
                            val name = actorArr.optJSONObject(i)?.optString("name")?.trim()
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

        if (embedUrl == null) {
            val iframe: Element? = doc.selectFirst("div.player iframe[src]")
            embedUrl = iframe?.attr("src")?.trim()?.takeIf { it.contains("playlatinsrc.co", true) }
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
            embedUrl = embedUrl,
        )
    }

    private fun parseIsoDuration(raw: String): Int? {
        if (raw.isBlank()) return null
        val match = ISO_DURATION_REGEX.find(raw) ?: return null
        val hours = match.groupValues[1].toIntOrNull() ?: 0
        val minutes = match.groupValues[2].toIntOrNull() ?: 0
        val total = hours * 60 + minutes
        return total.takeIf { it > 0 }
    }

    private fun jsonStringList(arr: JSONArray): List<String> {
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.optString(i).trim()
            if (v.isNotEmpty()) out.add(v)
        }
        return out
    }

    // ---------------------------------------------------------------------------------------
    // playlatinsrc.co API (movies & TV series)
    // ---------------------------------------------------------------------------------------

    private suspend fun callEmbedLinksApi(embedPageUrl: String): JSONObject? {
        return try {
            val html = app.get(
                embedPageUrl,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "es-ES,es;q=0.9",
                    "Referer" to "$BASE_URL/",
                ),
            ).text
            val bodyMatch = EMBED_BODY_REGEX.find(html) ?: return null
            val rawObj = bodyMatch.groupValues[1]
            val type = FIELD_TYPE_REGEX.find(rawObj)?.groupValues?.get(1) ?: return null
            val id = FIELD_ID_REGEX.find(rawObj)?.groupValues?.get(1) ?: return null
            val token = FIELD_TOKEN_REGEX.find(rawObj)?.groupValues?.get(1) ?: return null

            val payload = JSONObject()
                .put("type", type)
                .put("id", id)
                .put("token", token)
                .toString()

            val respText = app.post(
                PLAYER_API_URL,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Content-Type" to "application/json",
                    "Accept" to "application/json, text/plain, */*",
                    "Origin" to PLAYER_ORIGIN,
                    "Referer" to embedPageUrl,
                ),
                requestBody = payload.toRequestBody("application/json; charset=utf-8".toMediaType()),
            ).text
            if (respText.isBlank()) return null
            val json = JSONObject(respText)
            if (!json.optBoolean("ok", false)) return null
            json
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun fetchMovieSources(data: String, targetAudio: String): List<EmbedSource> {
        val baseEmbed = when {
            data.contains("playlatinsrc.co", true) -> data.substringBefore('?')
            else -> {
                val doc = fetchDoc(data) ?: return emptyList()
                val ld = parseJsonLd(doc)
                val imdb = ld.embedUrl ?: IMDB_ID_REGEX.find(doc.html())?.groupValues?.get(1)?.let { "$PLAYER_ORIGIN/movie/$it" }
                imdb?.substringBefore('?') ?: return emptyList()
            }
        }
        val langParam = targetAudio.ifBlank { FilterState.DEFAULT_AUDIO }
        val apiJson = callEmbedLinksApi("$baseEmbed?lang=$langParam") ?: return emptyList()
        val arr = apiJson.optJSONArray("sources") ?: return emptyList()
        val out = ArrayList<EmbedSource>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val url = s.optString("url").trim()
            if (url.isEmpty()) continue
            val version = s.optString("version").lowercase(Locale.ROOT).trim()
            if (targetAudio.isNotBlank() && version.isNotEmpty() && version != targetAudio) continue
            out.add(
                EmbedSource(
                    url = url,
                    version = version.ifBlank { langParam },
                    name = s.optString("name").trim(),
                ),
            )
        }
        return out
    }

    private suspend fun fetchTvEpisodes(baseEmbed: String, langParam: String): List<Episode> {
        val apiJson = callEmbedLinksApi("$baseEmbed?lang=$langParam") ?: return emptyList()
        val tv = apiJson.optJSONObject("tv") ?: return emptyList()
        val seasons = tv.optJSONArray("seasons") ?: return emptyList()
        val out = ArrayList<Episode>()
        for (i in 0 until seasons.length()) {
            val seasonObj = seasons.optJSONObject(i) ?: continue
            val seasonNum = seasonObj.optInt("season_number", 1)
            val eps = seasonObj.optJSONArray("episodes") ?: continue
            for (j in 0 until eps.length()) {
                val epObj = eps.optJSONObject(j) ?: continue
                val epNum = epObj.optInt("episode_number", j + 1)
                val epTitle = epObj.optString("title").trim().ifEmpty { "Episodio $epNum" }
                val epDesc = epObj.optString("description").trim().takeIf { it.isNotEmpty() }
                val epData = "$baseEmbed|s=$seasonNum|e=$epNum"
                out.add(
                    newEpisode(epData) {
                        this.name = epTitle
                        this.season = seasonNum
                        this.episode = epNum
                        this.description = epDesc
                    },
                )
            }
        }
        return out
    }

    private suspend fun fetchTvEpisodeSources(
        baseEmbed: String,
        season: Int,
        episode: Int,
        targetAudio: String,
    ): List<EmbedSource> {
        val langParam = targetAudio.ifBlank { FilterState.DEFAULT_AUDIO }
        val apiJson = callEmbedLinksApi("$baseEmbed?lang=$langParam") ?: return emptyList()
        val tv = apiJson.optJSONObject("tv") ?: return emptyList()
        val tvVersion = tv.optString("version").lowercase(Locale.ROOT).trim().ifBlank { langParam }
        val seasons = tv.optJSONArray("seasons") ?: return emptyList()
        for (i in 0 until seasons.length()) {
            val seasonObj = seasons.optJSONObject(i) ?: continue
            if (seasonObj.optInt("season_number", -1) != season) continue
            val eps = seasonObj.optJSONArray("episodes") ?: continue
            for (j in 0 until eps.length()) {
                val epObj = eps.optJSONObject(j) ?: continue
                if (epObj.optInt("episode_number", -1) != episode) continue
                val srcArr = epObj.optJSONArray("sources") ?: return emptyList()
                val out = ArrayList<EmbedSource>()
                for (k in 0 until srcArr.length()) {
                    val s = srcArr.optJSONObject(k) ?: continue
                    val url = s.optString("url").trim()
                    if (url.isEmpty()) continue
                    val version = s.optString("version").lowercase(Locale.ROOT).trim().ifBlank { tvVersion }
                    out.add(EmbedSource(url, version, s.optString("name").trim()))
                }
                return out
            }
        }
        return emptyList()
    }

    private suspend fun resolveSource(
        source: EmbedSource,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val langLabel = when (source.version.lowercase(Locale.ROOT)) {
            "castellano" -> "Castellano"
            "latino" -> "Latino"
            "subtitulado" -> "Subtitulado"
            else -> source.version.replaceFirstChar { it.titlecase(Locale.ROOT) }.ifBlank { "ES" }
        }
        var found = false
        try {
            loadExtractor(source.url, "$PLAYER_ORIGIN/", subtitleCallback) { link ->
                found = true
                val baseName = link.name.ifBlank { source.name.ifBlank { "Servidor" } }
                callback(createLabeledLink(link, "$baseName · $langLabel"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            found = false
        }
        return found
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private suspend fun fetchDoc(url: String): Document? {
        return try {
            val html = app.get(
                absolutize(url),
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                    "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                    "Referer" to "$BASE_URL/",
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

    private fun extractImgSrc(img: Element?): String? {
        if (img == null) return null
        val src = (img.attr("data-src").takeIf { it.isNotBlank() }
            ?: img.attr("data-lazy-src").takeIf { it.isNotBlank() }
            ?: img.attr("src")).trim()
        if (src.isEmpty() || src.startsWith("data:")) return null
        return absolutize(src)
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

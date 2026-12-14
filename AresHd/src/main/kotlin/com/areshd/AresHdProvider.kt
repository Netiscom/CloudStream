package com.areshd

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
import com.lagradost.cloudstream3.addDate
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private const val BASE_URL = "https://areshd.com"

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

// Per-server extraction budget so one slow/dead host (e.g. netu connect reset) cannot
// starve the remaining servers/languages inside the global 120s loadLinks timeout.
private const val EXTRACT_TIMEOUT_MS = 20_000L

private data class ServerEntry(
    val result: String,
    val label: String,
    val server: String,
    val quality: String,
)

private val NEXT_DATA_REGEX =
    Regex("""<script[^>]*id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
private val PLAYER_URL_REGEX =
    Regex("""var\s+url\s*=\s*['"]([^'"]+)['"]""")
private val IFRAME_SRC_REGEX =
    Regex("""<iframe[^>]+src=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
private val LOCATION_HREF_REGEX =
    Regex("""(?:location\.href|window\.location)\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)

private val LANGUAGE_KEYS = listOf(
    "latino" to "Latino",
    "spanish" to "Español",
    "english" to "Subtitulado",
)

private val GENRES = listOf(
    "accion" to "Acción",
    "aventura" to "Aventura",
    "animacion" to "Animación",
    "ciencia-ficcion" to "Ciencia ficción",
    "crimen" to "Crimen",
    "drama" to "Drama",
    "familia" to "Familia",
    "fantasia" to "Fantasía",
    "misterio" to "Misterio",
    "romance" to "Romance",
    "suspense" to "Suspense",
    "terror" to "Terror",
)

class AresHdProvider : MainAPI() {
    override var mainUrl = BASE_URL
    override var name = "AresHd"
    override var lang = "es"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true

    override val mainPage = buildList {
        add(MainPageData(name = "Películas", data = "$BASE_URL/peliculas"))
        add(MainPageData(name = "Series", data = "$BASE_URL/series"))
        GENRES.forEach { (slug, label) ->
            add(MainPageData(name = label, data = "$BASE_URL/genero/$slug"))
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        return try {
            val pageUrl = if (page <= 1) request.data else "${request.data}/pagina/$page"
            val html = fetch(pageUrl)
            if (html.isEmpty()) return null
            val props = pageProps(html) ?: return null
            val items = parseList(props)
            if (items.isEmpty()) return null
            val pages = props.optInt("pages", 0)
            val hasNext = pages == 0 || page < pages
            newHomePageResponse(request, items, hasNext)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return try {
            val q = query.trim().replace(Regex("\\s+"), "+")
            if (q.isEmpty()) return emptyList()
            val html = fetch("$BASE_URL/search/$q")
            if (html.isEmpty()) return emptyList()
            val props = pageProps(html) ?: return emptyList()
            parseList(props)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        return try {
            val html = fetch(url)
            if (html.isEmpty()) return null
            val props = pageProps(html) ?: return null
            when {
                url.contains("/pelicula/") -> loadMovie(url, props)
                url.contains("/serie/") -> loadSeries(url, props)
                else -> null
            }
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
            val html = fetch(data)
            if (html.isEmpty()) return false
            val props = pageProps(html) ?: return false
            val videos = props.optJSONObject("thisMovie")?.optJSONObject("videos")
                ?: props.optJSONObject("episode")?.optJSONObject("videos")
                ?: return false

            val entries = ArrayList<ServerEntry>()
            for ((key, label) in LANGUAGE_KEYS) {
                val servers = videos.optJSONArray(key) ?: continue
                for (i in 0 until servers.length()) {
                    val source = servers.optJSONObject(i) ?: continue
                    val result = source.optString("result").trim()
                    if (result.isEmpty()) continue
                    entries.add(
                        ServerEntry(
                            result = result,
                            label = label,
                            server = source.optString("cyberlocker"),
                            quality = source.optString("quality"),
                        ),
                    )
                }
            }
            if (entries.isEmpty()) return false

            val results = entries.amap { entry ->
                withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
                    val finalUrl = resolvePlayer(entry.result) ?: return@withTimeoutOrNull false
                    if (isBlocked(finalUrl)) return@withTimeoutOrNull false
                    try {
                        loadExtractor(finalUrl, "$BASE_URL/", subtitleCallback) { link ->
                            val baseName = link.name.ifBlank { entry.server.ifBlank { "Servidor" } }
                            callback(createLabeledLink(link, "$baseName · ${entry.label}${qualitySuffix(entry.quality)}"))
                        }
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

    private suspend fun loadMovie(url: String, props: JSONObject): LoadResponse? {
        val movie = props.optJSONObject("thisMovie") ?: return null
        val title = movie.optJSONObject("titles")?.optString("name")?.trim().orEmpty()
        if (title.isEmpty()) return null

        val poster = movie.optJSONObject("images")?.optString("poster")?.takeIf { it.isNotBlank() }
        val plot = movie.optString("overview").takeIf { it.isNotBlank() }
        val year = movie.optString("releaseDate").take(4).toIntOrNull()
        val duration = movie.optInt("runtime", 0).takeIf { it > 0 }
        val tags = readNames(movie, "genres")
        val actors = readCast(movie)
        val rate = readRate(movie)

        return newMovieLoadResponse(title, url, TvType.Movie, dataUrl = url) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.duration = duration
            this.tags = tags
            addActors(actors)
            if (rate != null) addScore(rate.toString())
        }
    }

    private suspend fun loadSeries(url: String, props: JSONObject): LoadResponse? {
        val serie = props.optJSONObject("thisSerie") ?: return null
        val title = serie.optJSONObject("titles")?.optString("name")?.trim().orEmpty()
        if (title.isEmpty()) return null

        val poster = serie.optJSONObject("images")?.optString("poster")?.takeIf { it.isNotBlank() }
        val plot = serie.optString("overview").takeIf { it.isNotBlank() }
        val year = serie.optString("releaseDate").take(4).toIntOrNull()
        val tags = readNames(serie, "genres")
        val actors = readCast(serie)
        val rate = readRate(serie)

        val episodes = ArrayList<Episode>()
        val seasons = serie.optJSONArray("seasons")
        if (seasons != null) {
            for (si in 0 until seasons.length()) {
                val season = seasons.optJSONObject(si) ?: continue
                val seasonNumber = season.optInt("number", si + 1)
                val eps = season.optJSONArray("episodes") ?: continue
                for (ei in 0 until eps.length()) {
                    val ep = eps.optJSONObject(ei) ?: continue
                    val slug = ep.optJSONObject("slug") ?: continue
                    val baseName = slug.optString("name").trim()
                    if (baseName.isEmpty()) continue
                    val s = slug.optString("season").ifBlank { seasonNumber.toString() }
                    val e = slug.optString("episode").ifBlank { ep.optInt("number", ei + 1).toString() }
                    val epNumber = ep.optInt("number", e.toIntOrNull() ?: (ei + 1))
                    val epTitle = ep.optString("title").trim().ifBlank { "Temporada $s Episodio $e" }
                    val epImage = ep.optString("image").takeIf { it.isNotBlank() }
                    val release = ep.optString("releaseDate").takeIf { it.isNotBlank() }
                    val epUrl = "$BASE_URL/episodio/$baseName-temporada-$s-episodio-$e"
                    episodes.add(
                        newEpisode(
                            url = epUrl,
                            initializer = {
                                this.name = epTitle
                                this.season = seasonNumber
                                this.episode = epNumber
                                this.posterUrl = epImage
                                if (release != null) this.addDate(release)
                            },
                        ),
                    )
                }
            }
        }

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = tags
            addActors(actors)
            if (rate != null) addScore(rate.toString())
        }
    }

    private fun parseList(props: JSONObject): List<SearchResponse> {
        val movies = props.optJSONArray("movies") ?: return emptyList()
        val out = ArrayList<SearchResponse>(movies.length())
        for (i in 0 until movies.length()) {
            val item = movies.optJSONObject(i) ?: continue
            val title = item.optJSONObject("titles")?.optString("name")?.trim().orEmpty()
            val slugName = item.optJSONObject("slug")?.optString("name")?.trim().orEmpty()
            if (title.isEmpty() || slugName.isEmpty()) continue

            val poster = item.optJSONObject("images")?.optString("poster")?.takeIf { it.isNotBlank() }
            val urlSlug = item.optJSONObject("url")?.optString("slug").orEmpty()
            if (urlSlug.startsWith("series/")) {
                out.add(
                    newTvSeriesSearchResponse(title, "$BASE_URL/serie/$slugName", TvType.TvSeries) {
                        this.posterUrl = poster
                    },
                )
            } else {
                out.add(
                    newMovieSearchResponse(title, "$BASE_URL/pelicula/$slugName", TvType.Movie) {
                        this.posterUrl = poster
                    },
                )
            }
        }
        return out
    }

    private fun pageProps(html: String): JSONObject? {
        val raw = NEXT_DATA_REGEX.find(html)?.groupValues?.getOrNull(1) ?: return null
        return try {
            JSONObject(raw).getJSONObject("props").getJSONObject("pageProps")
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun fetch(url: String, referer: String? = null): String {
        return try {
            val absoluteUrl = absolutize(url)
            val headers = buildMap {
                put("User-Agent", USER_AGENT)
                put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                put("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
                if (referer != null) put("Referer", referer)
            }
            app.get(absoluteUrl, headers = headers).text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
    }

    private suspend fun resolvePlayer(result: String): String? {
        val absoluteResult = absolutize(result)
        if (!absoluteResult.contains("player.php", true) && !absoluteResult.contains("player.areshd.com", true)) {
            return absoluteResult
        }
        return try {
            val html = fetch(absoluteResult, referer = "$BASE_URL/")
            if (html.isEmpty()) return null
            val match = PLAYER_URL_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?: IFRAME_SRC_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?: LOCATION_HREF_REGEX.find(html)?.groupValues?.getOrNull(1)
            val extractedUrl = match?.replace("\\/", "/")?.trim() ?: return null
            absolutize(extractedUrl)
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

    private fun isBlocked(url: String): Boolean =
        url.contains("cinestart.", true) || url.contains("okru.cx", true)

    private fun readNames(obj: JSONObject, arrayKey: String): List<String> {
        val arr = obj.optJSONArray(arrayKey) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val name = arr.optJSONObject(i)?.optString("name")?.trim().orEmpty()
            if (name.isNotEmpty()) out.add(name)
        }
        return out
    }

    private fun readCast(obj: JSONObject): List<String> {
        val arr = obj.optJSONObject("cast")?.optJSONArray("acting") ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val name = arr.optJSONObject(i)?.optString("name")?.trim().orEmpty()
            if (name.isNotEmpty()) out.add(name)
        }
        return out
    }

    private fun readRate(obj: JSONObject): Double? {
        val average = obj.optJSONObject("rate")?.optDouble("average", 0.0) ?: return null
        return average.takeIf { it > 0.0 && !it.isNaN() }
    }

    private fun qualitySuffix(raw: String): String {
        val q = raw.trim().uppercase()
        return when {
            q.isEmpty() -> ""
            q.contains("4K") || q.contains("2160") -> " · 4K"
            q.contains("FULL_HD") || q.contains("1080") || q == "FHD" -> " · 1080p"
            q.contains("HD") || q.contains("720") -> " · 720p"
            q.contains("SD") || q.contains("480") || q.contains("360") -> " · 480p"
            else -> " · ${raw.trim()}"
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

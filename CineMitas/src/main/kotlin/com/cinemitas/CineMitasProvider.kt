package com.cinemitas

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
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private const val BASE_URL = "https://cinemitas.org"
private const val PELIS_CAST_SLUG = "peliculas-castellano"
private const val SERIES_CAST_SLUG = "series-castellano"

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

// Per-server extraction budget so one slow/dead host cannot starve the remaining
// servers inside the global loadLinks timeout.
private const val EXTRACT_TIMEOUT_MS = 20_000L

private val YEAR_REGEX = Regex("""\b((?:19|20)\d{2})\b""")
private val YEAR_IN_TITLE_REGEX = Regex("""\s*\((?:19|20)\d{2}\)\s*$""")
private val RUNTIME_REGEX = Regex("""(\d+)""")
private val PAGE_OF_REGEX = Regex("""P[aá]gina\s+(\d+)\s+de\s+(\d+)""", RegexOption.IGNORE_CASE)
private val NONCE_REGEX = Regex(""""nonce"\s*:\s*"([^"]+)"""")
private val GO_TO_PLAYER_REGEX = Regex("""go_to_player\s*\([^)]*?['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
private val NUMERANDO_REGEX = Regex("""(\d+)\s*-\s*(\d+)""")
private val SUB_WORD_REGEX = Regex("""\bsub\b""")

// Confirmed live against https://cinemitas.org/genre/peliculas-castellano+<slug>/
// (excludes slugs that return 0 movies such as sci-fi-fantasy and kids).
private val MOVIE_GENRES: List<Pair<String, String>> = listOf(
    "Acción" to "accion",
    "Action & Adventure" to "action-adventure",
    "Animación" to "animacion",
    "Aventura" to "aventura",
    "Bélica" to "belica",
    "Biografía" to "biografia",
    "Ciencia ficción" to "ciencia-ficcion",
    "Comedia" to "comedia",
    "Crime" to "crime",
    "Crimen" to "crimen",
    "Disney+" to "disney",
    "Documental" to "documental",
    "Drama" to "drama",
    "Familia" to "familia",
    "Fantasía" to "fantasia",
    "Historia" to "historia",
    "MARVEL" to "marvel",
    "Misterio" to "misterio",
    "Música" to "musica",
    "Película de TV" to "pelicula-de-tv",
    "Reality" to "reality",
    "Romance" to "romance",
    "Suspense" to "suspense",
    "Terror" to "terror",
    "Thriller" to "thriller",
    "War & Politics" to "war-politics",
    "Western" to "western",
)

// Confirmed live against https://cinemitas.org/genre/series-castellano+<slug>/
// (excludes slugs that return 0 series such as accion, aventura, belica, etc.).
private val SERIES_GENRES: List<Pair<String, String>> = listOf(
    "Action & Adventure" to "action-adventure",
    "Animación" to "animacion",
    "Ciencia ficción" to "ciencia-ficcion",
    "Comedia" to "comedia",
    "Crimen" to "crimen",
    "Documental" to "documental",
    "Drama" to "drama",
    "Familia" to "familia",
    "Fantasía" to "fantasia",
    "MARVEL" to "marvel",
    "Misterio" to "misterio",
    "Película de TV" to "pelicula-de-tv",
    "Reality" to "reality",
    "Romance" to "romance",
    "Sci-Fi & Fantasy" to "sci-fi-fantasy",
    "Soap" to "soap",
    "Terror" to "terror",
    "Thriller" to "thriller",
    "War & Politics" to "war-politics",
    "Western" to "western",
    "Disney+" to "disney",
)

private val VALID_GENRE_SLUGS: Set<String> =
    (MOVIE_GENRES.map { it.second } + SERIES_GENRES.map { it.second }).toSet()

private val BLOCKED_HOSTS = listOf(
    "/ul.",
    "/1fichier.",
    "/ddownload.",
    "/clk.",
    "/rapidgator",
    "/katfile",
    "/nitro",
    "/viewsb.",
    "/www.fembed.",
    "/fembed.",
    "/auvexiug.",
    "/audinifer.",
)

private data class PlayerOption(
    val optId: String,
    val type: String,
    val post: String,
    val nume: String,
    val langLabel: String,
)

class CineMitasProvider : MainAPI() {
    override var mainUrl = BASE_URL
    override var name = "CineMitas"
    override var lang = "es"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true

    @Volatile
    private var cachedSearchNonce: String? = null

    override val mainPage = buildList {
        add(MainPageData(name = "Películas (Castellano)", data = "$BASE_URL/genre/$PELIS_CAST_SLUG/"))
        add(MainPageData(name = "Series (Castellano)", data = "$BASE_URL/genre/$SERIES_CAST_SLUG/"))
        MOVIE_GENRES.forEach { (label, slug) ->
            add(
                MainPageData(
                    name = "Películas: $label",
                    data = "$BASE_URL/genre/$PELIS_CAST_SLUG+$slug/",
                ),
            )
        }
        SERIES_GENRES.forEach { (label, slug) ->
            add(
                MainPageData(
                    name = "Series: $label",
                    data = "$BASE_URL/genre/$SERIES_CAST_SLUG+$slug/",
                ),
            )
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        return try {
            val doc = fetchDoc(buildPageUrl(request.data, page)) ?: return null
            val expectedType = when {
                request.data.contains("/genre/$SERIES_CAST_SLUG") -> TvType.TvSeries
                request.data.contains("/genre/$PELIS_CAST_SLUG") -> TvType.Movie
                else -> null
            }
            val items = parseCards(doc, expectedType)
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
            val encoded = URLEncoder.encode(q, "UTF-8")

            var nonce = cachedSearchNonce ?: refreshSearchNonce() ?: return emptyList()
            var json = fetchSearchJson(encoded, nonce)
            if (json == null || json.has("error")) {
                nonce = refreshSearchNonce() ?: return emptyList()
                json = fetchSearchJson(encoded, nonce) ?: return emptyList()
            }
            if (json.has("error")) return emptyList()

            val out = ArrayList<SearchResponse>()
            val seen = HashSet<String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = json.optJSONObject(key) ?: continue
                val rawUrl = obj.optString("url").trim()
                if (rawUrl.isEmpty()) continue
                val href = absolutize(rawUrl)
                if (!seen.add(href)) continue
                val isSeries = href.contains("/tvshows/", ignoreCase = true)
                val isMovie = href.contains("/movies/", ignoreCase = true)
                if (!isSeries && !isMovie) continue

                val title = obj.optString("title").replace(YEAR_IN_TITLE_REGEX, "").trim()
                if (title.isEmpty()) continue
                val poster = upgradePoster(obj.optString("img"))
                val extra = obj.optJSONObject("extra")
                val year = extra?.optString("date")?.let { YEAR_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }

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
            val isSeries = url.contains("/tvshows/", ignoreCase = true) || doc.selectFirst("div.se-c") != null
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
            val options = readSpanishPlayerOptions(doc)
            if (options.isEmpty()) return false

            val results = options.amap { option ->
                withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
                    try {
                        resolveOption(doc, option, data, subtitleCallback, callback)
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
        val clean = data.replace(Regex("/page/\\d+/?$"), "/").trimEnd('/')
        return "$clean/page/$page/"
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val next = page + 1
        val pag = doc.selectFirst("div.pagination") ?: return false
        if (pag.select("a[href]").any { it.attr("href").contains("/page/$next") }) {
            return true
        }
        val match = PAGE_OF_REGEX.find(pag.text())
        if (match != null) {
            val current = match.groupValues[1].toIntOrNull() ?: page
            val total = match.groupValues[2].toIntOrNull() ?: page
            return current < total
        }
        return false
    }

    private fun parseCards(doc: Document, expectedType: TvType?): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        val cards = doc.select("div.items article, article.item")
        for (card in cards) {
            val anchor = card.selectFirst("div.data h3 a[href]")
                ?: card.selectFirst("div.poster a[href]")
                ?: card.selectFirst("a[href]")
                ?: continue
            val href = absolutize(anchor.attr("href"))
            val isSeries = href.contains("/tvshows/", ignoreCase = true)
            val isMovie = href.contains("/movies/", ignoreCase = true)
            if (!isSeries && !isMovie) continue

            val type = if (isSeries) TvType.TvSeries else TvType.Movie
            if (expectedType != null && type != expectedType) continue
            if (!seen.add(href)) continue

            val img = card.selectFirst("div.poster img") ?: card.selectFirst("img")
            val title = (card.selectFirst("div.data h3 a")?.text()
                ?: img?.attr("alt")
                ?: anchor.text())
                .replace(YEAR_IN_TITLE_REGEX, "")
                .trim()
            if (title.isEmpty()) continue

            val poster = extractImgSrc(img)
            val year = card.selectFirst("div.metadata span:not(.imdb)")?.text()?.let {
                YEAR_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull()
            } ?: card.selectFirst("div.data span")?.text()?.let {
                YEAR_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull()
            }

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
    // Search (DooPlay REST + Base64-encoded dtGonza nonce)
    // ---------------------------------------------------------------------------------------

    private suspend fun refreshSearchNonce(): String? {
        return try {
            val html = fetchText("$BASE_URL/genre/$PELIS_CAST_SLUG/")
            if (html.isEmpty()) return null
            val doc = Jsoup.parse(html, BASE_URL)
            val extraSrc = doc.selectFirst("script#live_search-js-extra")?.attr("src").orEmpty()
            val prefix = "base64,"
            val idx = extraSrc.indexOf(prefix)
            val decoded = if (idx >= 0) {
                val b64 = extraSrc.substring(idx + prefix.length).trim()
                String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
            } else {
                html
            }
            val nonce = NONCE_REGEX.find(decoded)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            cachedSearchNonce = nonce
            nonce
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun fetchSearchJson(encodedQuery: String, nonce: String): JSONObject? {
        return try {
            val url = "$BASE_URL/wp-json/dooplay/search/?keyword=$encodedQuery&nonce=${URLEncoder.encode(nonce, "UTF-8")}"
            val body = app.get(
                url,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "application/json, text/plain, */*",
                    "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                    "Referer" to "$BASE_URL/genre/$PELIS_CAST_SLUG/",
                ),
            ).text
            if (body.isBlank() || isCloudflareChallenge(body)) return null
            JSONObject(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------------------------------
    // Details (movie / series)
    // ---------------------------------------------------------------------------------------

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val title = readDetailTitle(doc) ?: return null
        val poster = readDetailPoster(doc)
        val plot = readPlot(doc)
        val year = readYear(doc)
        val runtime = readRuntime(doc)
        val rating = readRating(doc)
        val genres = readGenres(doc)
        val actors = readActors(doc)

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.duration = runtime
            this.tags = genres.takeIf { it.isNotEmpty() }
            if (rating != null) addScore(rating.toString())
            if (actors.isNotEmpty()) addActors(actors)
        }
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val title = readDetailTitle(doc) ?: return null
        val poster = readDetailPoster(doc)
        val plot = readPlot(doc)
        val year = readYear(doc)
        val rating = readRating(doc)
        val genres = readGenres(doc)
        val actors = readActors(doc)
        val episodes = readEpisodes(doc)

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = genres.takeIf { it.isNotEmpty() }
            if (rating != null) addScore(rating.toString())
            if (actors.isNotEmpty()) addActors(actors)
        }
    }

    private fun readDetailTitle(doc: Document): String? {
        return (doc.selectFirst("div.sheader div.data h1")?.text()
            ?: doc.selectFirst("h1")?.text())
            ?.replace(YEAR_IN_TITLE_REGEX, "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun readDetailPoster(doc: Document): String? {
        val ogImage = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
        if (!ogImage.isNullOrEmpty()) return absolutize(ogImage)
        return extractImgSrc(doc.selectFirst("div.sheader div.poster img") ?: doc.selectFirst("div.poster img"))
    }

    private fun readPlot(doc: Document): String? {
        val paragraphs = doc.select("div.wp-content p")
        for (p in paragraphs) {
            val text = p.text().trim()
            if (text.length < 30) continue
            val lower = text.lowercase(Locale.ROOT)
            if (lower.startsWith("ver ") && lower.contains("cinemitas")) continue
            if (lower.startsWith("dirección:") || lower.startsWith("direccion:")) continue
            if (lower.startsWith("escritura:") || lower.startsWith("creación original:") || lower.startsWith("creacion original:")) continue
            if (lower.startsWith("estrellas:")) continue
            return text
        }
        return doc.selectFirst("div.extra span.tagline")?.text()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun readYear(doc: Document): Int? {
        val dateText = doc.selectFirst("div.extra span.date, span[itemprop=dateCreated], span.date")?.text()
        if (!dateText.isNullOrBlank()) {
            YEAR_REGEX.find(dateText)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        }
        return null
    }

    private fun readRuntime(doc: Document): Int? {
        val text = doc.selectFirst("span.runtime, span[itemprop=duration]")?.text() ?: return null
        return RUNTIME_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun readRating(doc: Document): Double? {
        val text = doc.selectFirst("span[itemprop=ratingValue], span.dt_rating_vgs")?.text()?.trim() ?: return null
        return text.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0.0 }
    }

    private fun readGenres(doc: Document): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (a in doc.select("div.sgeneros a[href*='/genre/']")) {
            val href = a.attr("href").trimEnd('/')
            val slug = href.substringAfterLast('/').lowercase(Locale.ROOT)
            if (slug !in VALID_GENRE_SLUGS) continue
            val label = a.text().trim()
            if (label.isNotEmpty() && seen.add(label)) {
                out.add(label)
            }
        }
        return out
    }

    private fun readActors(doc: Document): List<String> {
        return doc.select("div.person[itemprop=actor] div.name a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun readEpisodes(doc: Document): List<Episode> {
        val out = ArrayList<Episode>()
        val seasonBlocks = doc.select("div#seasons div.se-c, div.se-c")
        for (block in seasonBlocks) {
            val seasonNum = block.selectFirst("span.se-t")?.text()?.trim()?.toIntOrNull() ?: 1
            for (li in block.select("ul.episodios li")) {
                val link = li.selectFirst("div.episodiotitle a[href], a[href]") ?: continue
                val epUrl = absolutize(link.attr("href"))
                val numerando = li.selectFirst("div.numerando")?.text().orEmpty()
                val numMatch = NUMERANDO_REGEX.find(numerando)
                val parsedSeason = numMatch?.groupValues?.get(1)?.toIntOrNull() ?: seasonNum
                val parsedEpisode = numMatch?.groupValues?.get(2)?.toIntOrNull()
                val epName = link.text().trim().ifEmpty { "Episodio ${parsedEpisode ?: ""}".trim() }
                val epThumb = extractImgSrc(li.selectFirst("div.imagen img") ?: li.selectFirst("img"))

                out.add(
                    newEpisode(epUrl) {
                        this.name = epName
                        this.season = parsedSeason
                        this.episode = parsedEpisode
                        this.posterUrl = epThumb
                    },
                )
            }
        }
        return out
    }

    // ---------------------------------------------------------------------------------------
    // Links (strictly Castellano / Español via DooPlay AJAX)
    // ---------------------------------------------------------------------------------------

    private fun readSpanishPlayerOptions(doc: Document): List<PlayerOption> {
        val out = ArrayList<PlayerOption>()
        for (li in doc.select("li[id^=player-option-]")) {
            val nume = li.attr("data-nume").trim()
            if (nume.isEmpty() || nume.equals("trailer", ignoreCase = true)) continue
            val type = li.attr("data-type").trim()
            val post = li.attr("data-post").trim()
            if (type.isEmpty() || post.isEmpty()) continue

            val optId = li.id().removePrefix("player-option-").trim()
            val titleText = (li.selectFirst("span.title")?.text() ?: li.text()).trim()
            val label = classifySpanishLabel(titleText) ?: continue

            out.add(PlayerOption(optId, type, post, nume, label))
        }
        return out
    }

    private fun classifySpanishLabel(raw: String): String? {
        val lower = raw.lowercase(Locale.ROOT)
        // Strictly reject Latino and Subtitled options.
        if (lower.contains("latino") ||
            lower.contains("subtitul") ||
            lower.contains("sub español") ||
            lower.contains("sub espanol") ||
            lower.contains("vose") ||
            SUB_WORD_REGEX.containsMatchIn(lower)
        ) {
            return null
        }
        return when {
            lower.contains("castellano") || lower.contains("cast") -> "Castellano"
            lower.contains("español") || lower.contains("espanol") -> "Español"
            else -> null
        }
    }

    private suspend fun resolveOption(
        pageDoc: Document,
        option: PlayerOption,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val candidateUrls = ArrayList<String>()

        // 1. Query DooPlay AJAX endpoint.
        val ajaxEmbed = fetchDooPlayerEmbed(option, pageUrl)
        if (!ajaxEmbed.isNullOrBlank()) {
            candidateUrls.add(ajaxEmbed)
        }

        // 2. Fallback to embedded source-player iframe (including /links. interstitials).
        if (option.optId.isNotEmpty()) {
            val sourceIframe: Element? = pageDoc.selectFirst(
                "div#source-player-${option.optId} iframe[src], div#source-player-${option.optId} iframe[data-src]",
            )
            val sourceUrl = if (sourceIframe != null) {
                (sourceIframe.attr("data-src").takeIf { s -> s.isNotBlank() }
                    ?: sourceIframe.attr("src")).trim()
            } else {
                ""
            }
            if (sourceUrl.isNotEmpty() && sourceUrl != "about:blank") {
                val absSource = absolutize(sourceUrl)
                if (absSource.contains("/links.", ignoreCase = true)) {
                    candidateUrls.addAll(extractLinksPage(absSource, pageUrl))
                } else if (absSource !in candidateUrls) {
                    candidateUrls.add(absSource)
                }
            }
        }

        var found = false
        val seen = HashSet<String>()
        for (rawUrl in candidateUrls) {
            val normalized = normalizeEmbedUrl(rawUrl) ?: continue
            if (!seen.add(normalized)) continue
            if (isBlockedHost(normalized)) continue
            if (normalized.contains("youtube.com", true) || normalized.contains("youtu.be", true)) continue

            val clean = normalized.substringBefore('?')
            if (clean.endsWith(".mp4", ignoreCase = true) || clean.endsWith(".m3u8", ignoreCase = true)) {
                callback(buildDirectLink(normalized, option.langLabel, pageUrl))
                found = true
                continue
            }

            try {
                loadExtractor(normalized, pageUrl, subtitleCallback) { link ->
                    found = true
                    val baseName = link.name.ifBlank { "Servidor" }
                    callback(createLabeledLink(link, "$baseName · ${option.langLabel}"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Keep trying remaining candidate URLs for this option.
            }
        }
        return found
    }

    private suspend fun fetchDooPlayerEmbed(option: PlayerOption, referer: String): String? {
        return try {
            val body = app.post(
                "$BASE_URL/wp-admin/admin-ajax.php",
                data = mapOf(
                    "action" to "doo_player_ajax",
                    "post" to option.post,
                    "nume" to option.nume,
                    "type" to option.type,
                ),
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "application/json, text/javascript, */*; q=0.01",
                    "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                    "X-Requested-With" to "XMLHttpRequest",
                    "Referer" to referer,
                ),
            ).text
            if (body.isBlank() || isCloudflareChallenge(body)) return null
            val json = JSONObject(body)
            val embed = json.optString("embed_url").trim()
            if (embed.isEmpty()) return null
            // If embed_url is an HTML iframe snippet, pull its src attribute.
            if (embed.startsWith("<")) {
                val iframe = Jsoup.parseBodyFragment(embed).selectFirst("iframe[src], iframe[data-src]")
                val src = iframe?.attr("data-src")?.takeIf { it.isNotBlank() } ?: iframe?.attr("src")
                src?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                embed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun extractLinksPage(linksUrl: String, referer: String): List<String> {
        val html = fetchText(linksUrl, referer)
        if (html.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        GO_TO_PLAYER_REGEX.findAll(html).forEach { match ->
            match.groupValues[1].trim().takeIf { it.isNotEmpty() }?.let(out::add)
        }
        val doc = Jsoup.parse(html, linksUrl)
        for (a in doc.select("a[href]")) {
            val href = a.attr("href").trim()
            if (href.startsWith("http")) out.add(href)
        }
        return out
    }

    private fun normalizeEmbedUrl(raw: String): String? {
        var url = raw.replace("\\/", "/").trim()
        if (url.isEmpty() || url == "about:blank") return null
        url = absolutize(url)
        // Preserve case of video IDs; only remap legacy mirror prefixes.
        url = url
            .replace("/player.cuevana.ac/f/", "/waaw.to/watch_video.php?v=")
            .replace("/player.cuevana3.one/f/", "/waaw.to/watch_video.php?v=")
        if (url.startsWith("https://cvid.lat/", ignoreCase = true) || url.startsWith("http://cvid.lat/", ignoreCase = true)) {
            url = url.replaceFirst(Regex("cvid\\.lat/", RegexOption.IGNORE_CASE), "waaw.to/")
        }
        return url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun isBlockedHost(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return BLOCKED_HOSTS.any { lower.contains(it) }
    }

    @Suppress("DEPRECATION")
    private fun buildDirectLink(url: String, label: String, referer: String): ExtractorLink = ExtractorLink(
        source = "cinemitas",
        name = "CineMitas · $label",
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
        val html = fetchText(url)
        if (html.isEmpty()) return null
        return Jsoup.parse(html, BASE_URL)
    }

    private suspend fun fetchText(url: String, referer: String = BASE_URL): String {
        return try {
            val html = app.get(
                absolutize(url),
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                    "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8",
                    "Referer" to referer,
                ),
            ).text
            if (html.isBlank() || isCloudflareChallenge(html)) "" else html
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
    }

    private fun isCloudflareChallenge(body: String): Boolean =
        body.contains("<title>Just a moment...</title>", ignoreCase = true)

    private fun extractImgSrc(img: Element?): String? {
        if (img == null) return null
        val src = (img.attr("data-src").takeIf { it.isNotBlank() }
            ?: img.attr("data-lazy-src").takeIf { it.isNotBlank() }
            ?: img.attr("src")).trim()
        if (src.isEmpty() || src.startsWith("data:")) return null
        return absolutize(src)
    }

    private fun upgradePoster(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return absolutize(trimmed.replace("/w92/", "/w342/"))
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

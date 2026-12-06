package com.nartodrama

import android.net.Uri
import android.util.Base64
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import kotlin.random.Random

class NartoDramaProvider : MainAPI() {
    override var name = "NartoDrama"
    override var mainUrl = "https://narto-drama.com"
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)
    override var lang = "en"
    override val hasMainPage = true

    private val uiLang = "en-US"

    private val deadHosts = listOf("hcdn3.hakunaymatata.com", "shortmax-stream.narto-drama.com")

    private val jsonHeaders = mapOf(
        "Accept" to "application/json, text/javascript, */*; q=0.01",
        "X-Requested-With" to "XMLHttpRequest"
    )

    private val htmlHeaders = mapOf(
        "Accept-Language" to "en-US,en;q=0.9",
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    )

    @Volatile
    private var ndCkValue: String = generateNdCk()

    data class SearchItem(
        @JsonProperty("id") val id: Long? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("poster_url") val posterUrl: String? = null,
        @JsonProperty("url") val url: String? = null,
    )

    data class SearchResp(
        @JsonProperty("ok") val ok: Boolean? = null,
        @JsonProperty("items") val items: List<SearchItem>? = null,
    )

    private fun generateNdCk(): String {
        val ts = System.currentTimeMillis().toString(36)
        val alphabet = "0123456789abcdefghijklmnopqrstuvwxyz"
        val rand = buildString(8) {
            repeat(8) { append(alphabet[Random.nextInt(alphabet.length)]) }
        }
        return "$ts$rand"
    }

    private fun isBrowserGate(body: String): Boolean =
        body.length < 4096 && (
            body.contains("Checking your browser...") ||
            body.contains("nd_ck=") ||
            body.contains("<title>Loading</title>")
        )

    private fun withLang(rawUrl: String): String {
        val full = fixUrl(rawUrl.substringBefore("#"))
        val uri = Uri.parse(full)
        val builder = uri.buildUpon().clearQuery()
        uri.queryParameterNames
            .filter { it != "lang" }
            .forEach { key ->
                uri.getQueryParameters(key).forEach { value ->
                    builder.appendQueryParameter(key, value)
                }
            }
        builder.appendQueryParameter("lang", uiLang)
        return builder.build().toString()
    }

    private fun cleanSeriesUrl(path: String): String = withLang(path)

    private suspend fun searchJson(query: String): List<SearchResponse> {
        val resp = try {
            fetch(
                "$mainUrl/search?q=${java.net.URLEncoder.encode(query.trim(), "UTF-8")}&lang=$uiLang",
                headers = jsonHeaders
            ).parsedSafe<SearchResp>()
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        return resp.items.orEmpty().mapNotNull { item ->
            val title = item.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val path = item.url ?: return@mapNotNull null
            newTvSeriesSearchResponse(title, cleanSeriesUrl(path), TvType.TvSeries) {
                this.posterUrl = item.posterUrl?.let { fixUrlNull(it) }
            }
        }.distinctBy { it.url }
    }

    private suspend fun catalogue(path: String): List<SearchResponse> {
        val doc = fetch(withLang("$mainUrl$path")).document
        return doc.select("article.card").mapNotNull { card ->
            val title = card.attr("data-movie-title")
                .ifBlank { card.selectFirst("h3.title")?.text().orEmpty() }
                .trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val href = card.attr("data-watch-url")
                .ifBlank { card.selectFirst("a.card-link-overlay")?.attr("href").orEmpty() }
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            newTvSeriesSearchResponse(title, cleanSeriesUrl(href), TvType.TvSeries) {
                this.posterUrl = fixUrlNull(card.selectFirst("img.poster")?.attr("src"))
            }
        }.distinctBy { it.url }
    }

    private fun extractJsArray(html: String, varName: String): JSONArray? {
        val match = Regex("""\b${Regex.escape(varName)}\s*=\s*\[""").find(html) ?: return null
        val start = html.indexOf('[', match.range.first)
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (p in start until html.length) {
            val c = html[p]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) {
                            return try {
                                JSONArray(html.substring(start, p + 1))
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() && it != "null" }

    private fun refreshTokenPayload(token: String): JSONObject? = try {
        val part = token.substringBefore('.')
        val bytes = Base64.decode(part, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val s = String(bytes, Charsets.ISO_8859_1)
        val end = s.lastIndexOf('}')
        if (end >= 0) JSONObject(s.substring(0, end + 1)) else null
    } catch (_: Exception) {
        null
    }

    private data class Pending(val url: String, val label: String, val hls: Boolean?)

    private suspend fun isStreamReachable(
        url: String,
        referer: String,
        fallback: MutableList<Pending>?
    ): Boolean {
        val rangeCode = try {
            app.get(
                url,
                referer = referer,
                headers = htmlHeaders + mapOf("Range" to "bytes=0-1"),
                timeout = 8L
            ).code
        } catch (_: Exception) {
            -1
        }

        if (rangeCode in 200..299) return true
        if (rangeCode == 404 || rangeCode == 410) return false

        val plainCode = try {
            app.get(
                url,
                referer = referer,
                headers = htmlHeaders,
                timeout = 8L
            ).code
        } catch (_: Exception) {
            -1
        }

        if (plainCode in 200..299) return true
        if (plainCode == 404 || plainCode == 410) return false

        fallback?.add(Pending(url, "", null))
        return false
    }

    private suspend fun fetch(
        url: String,
        referer: String? = null,
        headers: Map<String, String> = emptyMap()
    ): com.lagradost.nicehttp.NiceResponse {
        var last: com.lagradost.nicehttp.NiceResponse? = null
        for (attempt in 0..3) {
            try {
                val cookieStr = "nd_ck=$ndCkValue; nd_lang=$uiLang"
                val reqHeaders = buildMap {
                    putAll(htmlHeaders)
                    put("Cookie", cookieStr)
                    putAll(headers)
                }
                val r = app.get(url, referer = referer, headers = reqHeaders)
                if (r.code == 200 && isBrowserGate(r.text)) {
                    ndCkValue = generateNdCk()
                    last = r
                    continue
                }
                if (r.code != 429 && r.code !in 500..599) return r
                last = r
            } catch (e: Exception) {
                if (attempt == 3) throw e
            }
            kotlinx.coroutines.delay(1500L * (attempt + 1))
        }
        return last!!
    }

    override suspend fun search(query: String): List<SearchResponse> = searchJson(query)

    override val mainPage = mainPageOf(
        "/tag/love-after-marriage" to "Love After Marriage",
        "/tag/ancient" to "Ancient",
        "/tag/revenge" to "Revenge",
        "/tag/hidden-identity" to "Hidden Identity",
        "/tag/flash-marriage" to "Flash Marriage",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList<SearchResponse>(), false)
        var items = try {
            catalogue(request.data)
        } catch (_: Exception) {
            emptyList()
        }
        if (items.isEmpty()) items = searchJson(request.name)
        return newHomePageResponse(request.name, items, false)
    }

    override suspend fun load(url: String): LoadResponse? {
        val targetUrl = withLang(url)
        val doc: Document = fetch(targetUrl).document
        val slug = Regex("/detail/watch/([^/?#]+)").find(targetUrl)?.groupValues?.get(1) ?: return null

        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?.replace(Regex("""\s+-\s+Free Streaming.*$"""), "")?.trim()
            ?: return null
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.let { fixUrlNull(it) }
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
        val tagList = doc.select("a[href*='/tag/']")
            .map { it.text().trim().removePrefix("#") }
            .filter { it.isNotBlank() }
            .distinct()

        val epRegex = Regex("""/detail/watch/${Regex.escape(slug)}/(\d+)""")
        val numbers = doc.select("a[href]")
            .mapNotNull { epRegex.find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull() }
            .distinct()
            .sorted()

        if (numbers.size <= 1) {
            val n = numbers.firstOrNull() ?: 1
            return newMovieLoadResponse(title, targetUrl, TvType.Movie, "$mainUrl/detail/watch/$slug/$n?lang=$uiLang") {
                this.posterUrl = poster
                this.plot = plot
                this.tags = tagList
            }
        }

        val episodes = numbers.map { n ->
            newEpisode("$mainUrl/detail/watch/$slug/$n?lang=$uiLang") {
                this.name = "Episode $n"
                this.episode = n
            }
        }
        return newTvSeriesLoadResponse(title, targetUrl, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = tagList
        }
    }

    private suspend fun emit(
        url: String,
        referer: String,
        isHlsHint: Boolean?,
        probe: Boolean,
        fallback: MutableList<Pending>?,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val u = fixUrl(url)
        val isHls = isHlsHint
            ?: (u.contains(".m3u8") || u.contains("/e/m/") || Regex("""[?&]mh=1(&|$)""").containsMatchIn(u))
        if (probe && !isStreamReachable(u, referer, fallback)) {
            return false
        }
        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = u,
                type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = referer
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }

    private suspend fun emitSubs(
        item: JSONObject?,
        subSeen: HashSet<String>,
        subtitleCallback: (SubtitleFile) -> Unit
    ) {
        item?.optJSONArray("multi_subtitles")?.let { subs ->
            for (i in 0 until subs.length()) {
                val s = subs.optJSONObject(i) ?: continue
                val u = s.str("subtitle_url") ?: continue
                if (!subSeen.add(u)) continue
                subtitleCallback(
                    newSubtitleFile(
                        s.str("label") ?: s.str("language_code") ?: "Subtitle",
                        fixUrl(u)
                    )
                )
            }
        }
        item?.str("subtitle_url")?.let { u ->
            if (subSeen.add(u)) subtitleCallback(newSubtitleFile("Subtitle", fixUrl(u)))
        }
    }

    private suspend fun emitSources(
        item: JSONObject?,
        fallbackPlay: String?,
        referer: String,
        probe: Boolean,
        seen: HashSet<String>,
        subSeen: HashSet<String>,
        fallback: MutableList<Pending>?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false

        val direct = item?.str("direct_play_url")
        val directLocal = item?.optBoolean("direct_play_is_local") == true
        val directHls = if (item != null && item.has("direct_play_is_hls")) item.optBoolean("direct_play_is_hls") else null

        if (direct != null && directLocal && deadHosts.none { direct.contains(it) } && seen.add(direct)) {
            if (emit(direct, referer, directHls, probe, fallback, callback)) found = true
        }

        val play = item?.str("play_url") ?: fallbackPlay
        if (!play.isNullOrBlank() && deadHosts.none { play.contains(it) } && seen.add(play)) {
            if (emit(play, referer, null, probe, fallback, callback)) found = true
        }

        item?.optJSONArray("multi_resolutions")?.let { res ->
            for (i in 0 until res.length()) {
                val r = res.optJSONObject(i) ?: continue
                val u = r.str("stream_url") ?: continue
                if (deadHosts.any { u.contains(it) }) continue
                if (!seen.add(u)) continue
                if (emit(u, referer, null, probe, fallback, callback)) found = true
            }
        }

        if (direct != null && deadHosts.none { direct.contains(it) } && seen.add(direct)) {
            if (emit(direct, referer, directHls, probe, fallback, callback)) found = true
        }

        if (found) emitSubs(item, subSeen, subtitleCallback)
        return found
    }

    private suspend fun refreshSource(html: String, slug: String, epNum: Int, pageUrl: String): JSONObject? {
        val token = Regex("""refreshSourceContextToken\s*=\s*["']([^"']+)["']""").find(html)?.groupValues?.get(1)
            ?: return null
        if (refreshTokenPayload(token)?.optInt("dont_refresh_source") == 1) return null

        val useEdge = Regex("""refreshSourceUseEdge\s*=\s*(true|false)""").find(html)?.groupValues?.get(1) == "true"
        val edgeBase = Regex("""refreshSourceEdgeBase\s*=\s*["']([^"']*)["']""").find(html)
            ?.groupValues?.get(1)?.replace("\\/", "/")?.trimEnd('/')

        val base = if (useEdge && !edgeBase.isNullOrBlank()) edgeBase else mainUrl
        val url = "$base/e/rs/detail/watch/$slug/$epNum/refresh-source?lang=$uiLang&rs_ctx=$token&force=1"
        return try {
            val resp = app.get(
                url,
                headers = htmlHeaders + mapOf(
                    "Accept" to "application/json",
                    "Referer" to pageUrl,
                    "Origin" to mainUrl,
                    "Cookie" to "nd_ck=$ndCkValue; nd_lang=$uiLang"
                )
            )
            if (resp.code !in 200..299) null else {
                val json = JSONObject(resp.text)
                json.optJSONObject("data") ?: json.optJSONObject("item") ?: json
            }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val targetUrl = withLang(data)
        val html = fetch(targetUrl, referer = mainUrl).text
        val slug = Regex("""/detail/watch/([^/?#]+)""").find(targetUrl)?.groupValues?.get(1) ?: return false
        val epNum = Regex("""/detail/watch/[^/]+/(\d+)""").find(targetUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 1

        val arr = extractJsArray(html, "episodeItemsRaw")
        var item: JSONObject? = null
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val n = if (o.has("route_episode_number")) o.optInt("route_episode_number") else o.optInt("number")
                if (n == epNum) {
                    item = o
                    break
                }
            }
            if (item == null && arr.length() > 0) item = arr.optJSONObject(0)
        }

        val seen = HashSet<String>()
        val subSeen = HashSet<String>()
        val initial = Regex("""initialSourceUrl\s*=\s*["']([^"']*)["']""")
            .find(html)?.groupValues?.get(1)?.replace("\\/", "/")

        val fallback = mutableListOf<Pending>()
        var found = emitSources(item, initial, mainUrl, true, seen, subSeen, fallback, subtitleCallback, callback)

        if (!found) {
            val fresh = refreshSource(html, slug, epNum, targetUrl)
            if (fresh != null) {
                found = emitSources(fresh, null, mainUrl, true, seen, subSeen, fallback, subtitleCallback, callback)
            }
        }

        if (!found && fallback.isNotEmpty()) {
            for (c in fallback.distinctBy { it.url }) {
                if (emit(c.url, mainUrl, c.hls, false, null, callback)) found = true
            }
            if (found) emitSubs(item, subSeen, subtitleCallback)
        }
        return found
    }
}

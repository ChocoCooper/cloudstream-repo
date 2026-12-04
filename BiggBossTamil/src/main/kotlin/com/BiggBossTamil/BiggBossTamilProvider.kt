package com.BiggBossTamil

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

class BiggBossTamilProvider : MainAPI() {

    override var mainUrl = "https://tamilcl.duckdns.org"
    override var name = "BiggBossTamil"
    override var lang = "ta"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Live)

    // Computed on each use, so a changed mainUrl is picked up
    private val streamUrl: String
        get() = "$mainUrl/mystream/index.m3u8"

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val channel = newLiveSearchResponse(MEDIA_TITLE, streamUrl, TvType.Live) {
            posterUrl = VERTICAL_POSTER
        }

        return newHomePageResponse(
            list = HomePageList("Tamil Live", listOf(channel)),
            hasNext = false
        )
    }

    override suspend fun load(url: String): LoadResponse {
        // newLiveStreamLoadResponse + TvType.Live is what tells CloudStream
        // (and therefore ExoPlayer) that this source is a live stream.
        return newLiveStreamLoadResponse(MEDIA_TITLE, url, url) {
            posterUrl = VERTICAL_POSTER
            backgroundPosterUrl = HORIZONTAL_POSTER
            plot = "Watch BiggBoss Season 10 Tamil [24x7] livestream."
            tags = listOf("Tamil", "Live")
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // ------------------------------------------------------------------
        // The upstream CDN caches /mystream/index.m3u8 aggressively.
        // Diagnostic runs 15 s apart returned the *same*
        // #EXT-X-MEDIA-SEQUENCE (35368 three times in a row), which means
        // the player never sees new segments — "forward" lands inside a
        // stale 24-hour DVR window and "rewind" fetches segments that are
        // about to be evicted from the CDN cache.
        //
        // Defeating the cache is done entirely in this provider:
        //   1. append a millisecond query string so the CDN cache key
        //      misses on every call to loadLinks();
        //   2. send no-cache / no-store / must-revalidate so any
        //      intermediate proxy revalidates instead of serving stale.
        //
        // isLive is already implied by the LiveStreamLoadResponse built
        // above; the ExtractorLink builder in this CloudStream version
        // does not expose an isLive field, so we do not set it.
        // ------------------------------------------------------------------
        val freshUrl = withCacheBuster(data)

        callback(
            newExtractorLink(
                source = name,
                name = MEDIA_TITLE,
                url = freshUrl,
                type = ExtractorLinkType.M3U8
            ) {
                referer = STREAM_REFERER
                headers = STREAM_HEADERS
                quality = Qualities.Unknown.value
            }
        )
        return true
    }

    /**
     * Appends a millisecond timestamp so every call to loadLinks() produces
     * a URL whose cache key has never been seen by the CDN.
     */
    private fun withCacheBuster(url: String): String {
        val sep = if (url.contains("?")) "&" else "?"
        return "$url${sep}_t=${System.currentTimeMillis()}"
    }

    companion object {
        // Shown on the home card, media page and playback source
        private const val MEDIA_TITLE = "BiggBoss Tamil Live"

        private const val STREAM_REFERER = "https://tamiltoonz.blogspot.com/"

        private const val VERTICAL_POSTER =
            "https://encrypted-tbn0.gstatic.com/images?q=tbn:" +
                "ANd9GcTzAx1jFv6_D0nNaxf84GBU7jN8FtG1pcQ5KeP-S5klvlmpDH5qHXUTLmc&s=10"

        private const val HORIZONTAL_POSTER =
            "https://img1.hotstarext.com/image/upload/f_auto/sources/r1/cms/prod/" +
                "8627/1789128498627-h"

        /**
         * Sent with every playlist fetch by ExoPlayer.
         *
         * The upstream CDN returns 403 when the referer is dropped, so it must
         * stay. The no-cache pair tell any HTTP cache between the player and
         * the CDN to revalidate — this is what makes the millisecond query
         * string in withCacheBuster() take effect end-to-end.
         */
        private val STREAM_HEADERS = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Safari/537.36",
            "Accept" to "*/*",
            "Cache-Control" to "no-cache, no-store, must-revalidate",
            "Pragma" to "no-cache"
        )
    }
}
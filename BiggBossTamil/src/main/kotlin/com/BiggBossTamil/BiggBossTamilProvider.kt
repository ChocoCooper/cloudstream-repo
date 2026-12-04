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
        callback(
            newExtractorLink(
                source = name,
                name = MEDIA_TITLE,
                url = data,
                type = ExtractorLinkType.M3U8
            ) {
                referer = STREAM_REFERER
                headers = STREAM_HEADERS
                quality = Qualities.Unknown.value
            }
        )
        return true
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

        private val STREAM_HEADERS = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Safari/537.36",
            "Accept" to "*/*"
        )
    }
}
package com.BiggBossTamil

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class BiggBossTamilPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(BiggBossTamilProvider())
    }
}
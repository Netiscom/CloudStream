package com.cinubo

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CinuboPlugin : Plugin() {
    override fun load(context: Context) {
        openSettings = { ctx -> CinuboAuth.showSettings(ctx) }
        registerMainAPI(CinuboProvider())
    }
}

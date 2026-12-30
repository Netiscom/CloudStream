package com.hdfull

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HdFullPlugin : Plugin() {
    override fun load(context: Context) {
        val settings = HdFullSettings(context)
        openSettings = { ctx -> settings.showSettingsDialog(ctx) }
        registerMainAPI(HdFullProvider(settings))
    }
}

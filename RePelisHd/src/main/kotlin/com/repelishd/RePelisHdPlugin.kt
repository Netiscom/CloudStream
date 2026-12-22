package com.repelishd

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class RePelisHdPlugin : Plugin() {
    override fun load(context: Context) {
        val filterPrefs = RePelisHdFilterPrefs(context)
        openSettings = { ctx -> filterPrefs.showSettingsDialog(ctx) }
        registerMainAPI(RePelisHdProvider(filterPrefs))
    }
}

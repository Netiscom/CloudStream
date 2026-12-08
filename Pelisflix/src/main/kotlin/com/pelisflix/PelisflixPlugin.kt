package com.pelisflix

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PelisflixPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(PelisflixProvider())
    }
}

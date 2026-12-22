package com.cinemitas

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CineMitasPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(CineMitasProvider())
    }
}

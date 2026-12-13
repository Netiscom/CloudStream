package com.homecine

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HomeCinePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(HomeCineProvider())
    }
}

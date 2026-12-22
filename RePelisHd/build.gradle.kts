dependencies {
    // Provided by the CloudStream runtime; compileOnly so it is not bundled into the .cs3.
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.1")
}

// Use an integer for version numbers
version = 1

cloudstream {
    description = "RePelisHD: peliculas y series en castellano (con filtros configurables de audio, orden, nota, ano y pais)."
    authors = listOf("RePelisHD")

    /**
     * Status int as one of the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta-only
     **/
    status = 1

    tvTypes = listOf("Movie", "TvSeries")

    requiresResources = false
    language = "es"

    iconUrl = "https://repelis-hd.online/favicon.ico"
}

android {
    namespace = "com.repelishd"
}

dependencies {
    // Provided by the CloudStream runtime; compileOnly so it is not bundled into the .cs3.
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.1")
}

// Use an integer for version numbers
version = 1

cloudstream {
    description = "Pelisflix: peliculas y series en espanol (castellano y subtitulado)."
    authors = listOf("Pelisflix")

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

    iconUrl = "https://pelisflix.bio/favicon.ico"
}

android {
    namespace = "com.pelisflix"
}

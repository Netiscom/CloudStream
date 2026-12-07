dependencies {
}

// Use an integer for version numbers
version = 1

cloudstream {
    description = "AresHd: peliculas y series en espanol (latino, castellano y subtitulado)."
    authors = listOf("AresHd")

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

    iconUrl = "https://areshd.com/favicon.ico"
}

android {
    namespace = "com.areshd"
}

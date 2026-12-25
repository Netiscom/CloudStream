dependencies {
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.1")
}

version = 1

cloudstream {
    description = "Cinubo: películas, series y animes en español con acceso mediante código de dispositivo (QR)."
    authors = listOf("Cinubo")

    status = 1

    tvTypes = listOf("Movie", "TvSeries")

    requiresResources = false
    language = "es"

    iconUrl = "https://cinubo.com/favicon.ico"
}

android {
    namespace = "com.cinubo"
}

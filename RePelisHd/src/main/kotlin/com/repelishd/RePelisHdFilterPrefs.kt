package com.repelishd

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences

data class FilterState(
    val audio: String = DEFAULT_AUDIO,
    val sort: String = DEFAULT_SORT,
    val minRating: String = "",
    val yearPreset: String = "",
    val country: String = "",
) {
    fun yearRange(): Pair<String, String>? = YEAR_PRESETS.firstOrNull { it.key == yearPreset }?.range

    fun audioLabel(): String = AUDIO_OPTIONS.firstOrNull { it.second == audio }?.first ?: "Castellano"
    fun sortLabel(): String = SORT_OPTIONS.firstOrNull { it.second == sort }?.first ?: "Más populares"
    fun ratingLabel(): String = RATING_OPTIONS.firstOrNull { it.second == minRating }?.first ?: "Cualquiera"
    fun yearLabel(): String = YEAR_PRESETS.firstOrNull { it.key == yearPreset }?.label ?: "Cualquiera"
    fun countryLabel(): String = COUNTRY_OPTIONS.firstOrNull { it.second == country }?.first ?: "Todos"

    companion object {
        const val DEFAULT_AUDIO = "castellano"
        const val DEFAULT_SORT = "popular"
    }
}

data class YearPreset(
    val key: String,
    val label: String,
    val range: Pair<String, String>?,
)

val AUDIO_OPTIONS: List<Pair<String, String>> = listOf(
    "Castellano" to "castellano",
    "Latino" to "latino",
    "Subtitulado" to "subtitulado",
    "Todos los audios" to "",
)

val SORT_OPTIONS: List<Pair<String, String>> = listOf(
    "Más populares" to "popular",
    "Añadidos recientemente" to "reciente",
    "Últimos estrenos" to "nuevo",
    "Mejor valorados" to "valoracion",
    "Año (más recientes)" to "anio",
    "Títulos A–Z" to "titulo",
)

val RATING_OPTIONS: List<Pair<String, String>> = listOf(
    "Cualquiera" to "",
    "Desde 9" to "9",
    "Desde 8" to "8",
    "Desde 7" to "7",
    "Desde 6" to "6",
    "Desde 5" to "5",
)

val YEAR_PRESETS: List<YearPreset> = listOf(
    YearPreset("", "Cualquiera", null),
    YearPreset("2025-2026", "2025 – 2026", "2025" to "2026"),
    YearPreset("2020-2026", "2020 – 2026", "2020" to "2026"),
    YearPreset("2010-2019", "2010 – 2019", "2010" to "2019"),
    YearPreset("2000-2009", "2000 – 2009", "2000" to "2009"),
    YearPreset("1990-1999", "1990 – 1999", "1990" to "1999"),
    YearPreset("classic", "Clásicos (hasta 1989)", "1950" to "1989"),
)

val COUNTRY_OPTIONS: List<Pair<String, String>> = listOf(
    "Todos los países" to "",
    "España" to "espana",
    "EE. UU." to "estados-unidos",
    "Reino Unido" to "reino-unido",
    "Francia" to "francia",
    "Alemania" to "alemania",
    "Italia" to "italia",
    "Japón" to "japon",
    "Corea del Sur" to "corea-del-sur",
    "Canadá" to "canada",
    "Australia" to "australia",
    "México" to "mexico",
    "Argentina" to "argentina",
    "Colombia" to "colombia",
    "Chile" to "chile",
    "Brasil" to "brasil",
    "India" to "india",
    "China" to "china",
    "Hong Kong" to "hong-kong",
    "Suecia" to "suecia",
    "Noruega" to "noruega",
    "Dinamarca" to "dinamarca",
    "Irlanda" to "irlanda",
    "Países Bajos" to "paises-bajos",
    "Bélgica" to "belgica",
    "Polonia" to "polonia",
    "Turquía" to "turquia",
)

private const val PREFS_NAME = "repelishd_filters"
private const val KEY_AUDIO = "audio"
private const val KEY_SORT = "sort"
private const val KEY_RATING = "min_rating"
private const val KEY_YEAR = "year_preset"
private const val KEY_COUNTRY = "country"

class RePelisHdFilterPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(): FilterState = FilterState(
        audio = prefs.getString(KEY_AUDIO, FilterState.DEFAULT_AUDIO) ?: FilterState.DEFAULT_AUDIO,
        sort = prefs.getString(KEY_SORT, FilterState.DEFAULT_SORT) ?: FilterState.DEFAULT_SORT,
        minRating = prefs.getString(KEY_RATING, "") ?: "",
        yearPreset = prefs.getString(KEY_YEAR, "") ?: "",
        country = prefs.getString(KEY_COUNTRY, "") ?: "",
    )

    private fun save(state: FilterState) {
        prefs.edit()
            .putString(KEY_AUDIO, state.audio)
            .putString(KEY_SORT, state.sort)
            .putString(KEY_RATING, state.minRating)
            .putString(KEY_YEAR, state.yearPreset)
            .putString(KEY_COUNTRY, state.country)
            .apply()
    }

    private fun reset() {
        save(FilterState())
    }

    fun showSettingsDialog(context: Context) {
        val state = read()
        val items = arrayOf(
            "Audio: ${state.audioLabel()}",
            "Orden por defecto: ${state.sortLabel()}",
            "Valoración mínima: ${state.ratingLabel()}",
            "Años: ${state.yearLabel()}",
            "País: ${state.countryLabel()}",
        )

        AlertDialog.Builder(context)
            .setTitle("Filtros de RePelisHD")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showOptionPicker(
                        context,
                        title = "Audio",
                        options = AUDIO_OPTIONS,
                        currentValue = state.audio,
                    ) { value -> save(state.copy(audio = value)) }

                    1 -> showOptionPicker(
                        context,
                        title = "Orden por defecto",
                        options = SORT_OPTIONS,
                        currentValue = state.sort,
                    ) { value -> save(state.copy(sort = value)) }

                    2 -> showOptionPicker(
                        context,
                        title = "Valoración mínima",
                        options = RATING_OPTIONS,
                        currentValue = state.minRating,
                    ) { value -> save(state.copy(minRating = value)) }

                    3 -> showOptionPicker(
                        context,
                        title = "Rango de años",
                        options = YEAR_PRESETS.map { it.label to it.key },
                        currentValue = state.yearPreset,
                    ) { value -> save(state.copy(yearPreset = value)) }

                    4 -> showOptionPicker(
                        context,
                        title = "País",
                        options = COUNTRY_OPTIONS,
                        currentValue = state.country,
                    ) { value -> save(state.copy(country = value)) }
                }
            }
            .setNeutralButton("Restablecer") { _, _ ->
                reset()
            }
            .setPositiveButton("Cerrar", null)
            .show()
    }

    private fun showOptionPicker(
        context: Context,
        title: String,
        options: List<Pair<String, String>>,
        currentValue: String,
        onSelected: (String) -> Unit,
    ) {
        val labels = options.map { it.first }.toTypedArray()
        val checked = options.indexOfFirst { it.second == currentValue }.coerceAtLeast(0)
        AlertDialog.Builder(context)
            .setTitle(title)
            .setSingleChoiceItems(labels, checked) { dialog, index ->
                onSelected(options[index].second)
                dialog.dismiss()
                showSettingsDialog(context)
            }
            .setNegativeButton("Volver") { _, _ ->
                showSettingsDialog(context)
            }
            .show()
    }
}

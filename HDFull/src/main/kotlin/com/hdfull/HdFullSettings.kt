package com.hdfull

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.widget.EditText

class HdFullSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getBaseUrl(): String = normalize(prefs.getString(KEY_DOMAIN, DEFAULT_DOMAIN).orEmpty())

    fun showSettingsDialog(context: Context) {
        val input = EditText(context).apply {
            setText(getBaseUrl())
            hint = DEFAULT_DOMAIN
            setSingleLine(true)
        }
        AlertDialog.Builder(context)
            .setTitle("Dominio de HDFull")
            .setMessage("Escribe el dominio activo (ej: https://hdfull.lifestyle)")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                prefs.edit().putString(KEY_DOMAIN, normalize(input.text.toString())).apply()
            }
            .setNeutralButton("Restablecer") { _, _ ->
                prefs.edit().putString(KEY_DOMAIN, DEFAULT_DOMAIN).apply()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun normalize(value: String): String {
        var v = value.trim()
        if (v.isEmpty()) return DEFAULT_DOMAIN
        if (!v.startsWith("http://") && !v.startsWith("https://")) v = "https://$v"
        return v.trimEnd('/')
    }

    companion object {
        private const val PREFS_NAME = "hdfull_settings"
        private const val KEY_DOMAIN = "domain"
        const val DEFAULT_DOMAIN = "https://hdfull.lifestyle"
    }
}

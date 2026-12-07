package com.kencana.app

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate

/**
 * Pilihan tema aplikasi: System Default / Light / Dark.
 * Disimpan di SharedPreferences "kencana_settings" (kunci "theme_mode") dan diterapkan
 * lewat AppCompatDelegate (Light = MODE_NIGHT_NO, Dark = MODE_NIGHT_YES,
 * System = MODE_NIGHT_FOLLOW_SYSTEM) ke semua activity (lihat KencanaActivity).
 */
object ThemeManager {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2

    private const val PREFS = "kencana_settings"
    private const val KEY = "theme_mode"

    fun mode(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY, SYSTEM)

    /** Simpan pilihan lalu terapkan; activity yang terbuka dibuat ulang otomatis. */
    fun setMode(context: Context, mode: Int) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY, mode).apply()
        applyMode(mode)
    }

    /** Dipanggil saat aplikasi mulai (KencanaApp) dan saat pilihan berubah. */
    fun applyMode(mode: Int) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    /** True jika activity ini sedang tampil gelap (membaca konfigurasi yang benar-benar aktif). */
    fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
}
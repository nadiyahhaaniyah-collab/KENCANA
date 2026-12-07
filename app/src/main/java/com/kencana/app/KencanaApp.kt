package com.kencana.app

import android.app.Application

/** Application KENCANA: menerapkan pilihan tema yang tersimpan sebelum activity pertama dibuat. */
class KencanaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeManager.applyMode(ThemeManager.mode(this))
    }
}
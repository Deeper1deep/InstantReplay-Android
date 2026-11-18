package com.deeper1deep.instantreplay

import android.app.Application
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.i18n.Lang
import com.deeper1deep.instantreplay.util.AppLog

class InstantReplayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        Lang.current = Prefs(this).language
        // Housekeeping off the main thread: leftovers of interrupted edits/exports (never anything in use or recent).
        Thread({
            runCatching {
                val r = com.deeper1deep.instantreplay.data.TempCleaner.clean(
                    java.io.File(filesDir, "replays"), listOf(java.io.File(cacheDir, "preview"), java.io.File(cacheDir, "borders")),
                )
                if (r.deleted + r.restored > 0) AppLog.i("app", "temp cleanup: ${r.deleted} removed, ${r.restored} restored, ${r.freedBytes} bytes freed")
            }
        }, "ir-cleanup").apply { isDaemon = true; start() }
    }
}

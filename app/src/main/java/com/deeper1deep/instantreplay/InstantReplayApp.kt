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
    }
}

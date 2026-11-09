package com.deeper1deep.instantreplay.i18n

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** The two app languages. English is the default; Arabic is opt-in from Settings and switches the layout to RTL. */
object Lang {
    const val EN = "en"
    const val AR = "ar"

    @Volatile var current: String = EN

    fun locale(code: String = current): Locale = Locale(if (code == AR) "ar" else "en")

    /** Context whose resources and layout direction follow the chosen app language. */
    fun wrap(base: Context): Context {
        val loc = locale()
        Locale.setDefault(loc)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(loc)
        cfg.setLayoutDirection(loc)
        return base.createConfigurationContext(cfg)
    }
}

/** Translates an English UI string (identity when English is selected or no translation exists). */
fun tr(en: String): String = if (Lang.current == Lang.AR) ArabicStrings.map[en] ?: en else en

/** Same, for format strings: `tr("%d clips", n)`. Western digits are kept in both languages. */
fun tr(en: String, vararg args: Any?): String = String.format(Locale.ENGLISH, tr(en), *args)

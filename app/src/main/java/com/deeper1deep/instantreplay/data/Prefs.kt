package com.deeper1deep.instantreplay.data

import android.content.Context

enum class Quality(val label: String, val shortSide: Int) {
    P480("480p", 480), P720("720p", 720), P1080("1080p", 1080), AUTO("Auto", 0)
}

enum class Compression(val label: String, val bitsPerPixel: Double) {
    LOW("Low (small files)", 0.06), BALANCED("Balanced", 0.10), HIGH("High (best quality)", 0.16)
}

/** Simple SharedPreferences-backed settings. Cheap to construct; always reads fresh values. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var bufferMinutes: Int
        get() = sp.getInt("buffer_min", 3)
        set(v) = sp.edit().putInt("buffer_min", v).apply()

    var quality: Quality
        get() = runCatching { Quality.valueOf(sp.getString("quality", Quality.AUTO.name)!!) }.getOrDefault(Quality.AUTO)
        set(v) = sp.edit().putString("quality", v.name).apply()

    var fps: Int
        get() = sp.getInt("fps", 30)
        set(v) = sp.edit().putInt("fps", v).apply()

    var compression: Compression
        get() = runCatching { Compression.valueOf(sp.getString("compression", Compression.BALANCED.name)!!) }
            .getOrDefault(Compression.BALANCED)
        set(v) = sp.edit().putString("compression", v.name).apply()

    var audioEnabled: Boolean
        get() = sp.getBoolean("audio", true)
        set(v) = sp.edit().putBoolean("audio", v).apply()

    /** Maximum disk space the rolling buffer may use, in MB. */
    var maxBufferMb: Int
        get() = sp.getInt("max_buffer_mb", 1500)
        set(v) = sp.edit().putInt("max_buffer_mb", v).apply()

    var copyToGallery: Boolean
        get() = sp.getBoolean("copy_gallery", false)
        set(v) = sp.edit().putBoolean("copy_gallery", v).apply()

    var overlayEnabled: Boolean
        get() = sp.getBoolean("overlay", true)
        set(v) = sp.edit().putBoolean("overlay", v).apply()

    var overlaySizeDp: Int
        get() = sp.getInt("overlay_size", 52)
        set(v) = sp.edit().putInt("overlay_size", v).apply()

    var overlayAlpha: Float
        get() = sp.getFloat("overlay_alpha", 0.85f)
        set(v) = sp.edit().putFloat("overlay_alpha", v).apply()

    var overlayVisible: Boolean
        get() = sp.getBoolean("overlay_visible", true)
        set(v) = sp.edit().putBoolean("overlay_visible", v).apply()

    var overlayX: Int
        get() = sp.getInt("overlay_x", 0)
        set(v) = sp.edit().putInt("overlay_x", v).apply()

    var overlayY: Int
        get() = sp.getInt("overlay_y", 300)
        set(v) = sp.edit().putInt("overlay_y", v).apply()

    /** Android 14+: ask the system to record ONE app (the floating button is then not part of the video). */
    var singleAppCapture: Boolean
        get() = sp.getBoolean("single_app", true)
        set(v) = sp.edit().putBoolean("single_app", v).apply()

    /** Crop the status bar out of saved clips (the floating button lives in that band). */
    var cropStatusBar: Boolean
        get() = sp.getBoolean("crop_status", true)
        set(v) = sp.edit().putBoolean("crop_status", v).apply()

    /** Low-end device mode: caps resolution/fps/bitrate. */
    var lightMode: Boolean
        get() = sp.getBoolean("light_mode", false)
        set(v) = sp.edit().putBoolean("light_mode", v).apply()

    /** App language: "en" (default) or "ar". */
    var language: String
        get() = sp.getString("language", "en")?.takeIf { it == "en" || it == "ar" } ?: "en"
        set(v) = sp.edit().putString("language", v).apply()

    /** Keep recording this many seconds after a quick save and include them in the clip (0 = off). */
    var postRollSeconds: Int
        get() = sp.getInt("post_roll", 0).takeIf { it in POST_ROLL_CHOICES } ?: 0
        set(v) = sp.edit().putInt("post_roll", v).apply()

    /** The selected save duration (single source of truth for the overlay highlight and every save action). */
    var saveSeconds: Int
        get() = SaveChoice.normalize(sp.getInt("save_seconds", SaveChoice.DEFAULT))
        set(v) = sp.edit().putInt("save_seconds", SaveChoice.normalize(v)).apply()

    /** Optional: detect and trim black borders around the picture of saved clips (default OFF = behaviour unchanged). */
    var autoCropBorders: Boolean
        get() = sp.getBoolean("auto_crop_borders", false)
        set(v) = sp.edit().putBoolean("auto_crop_borders", v).apply()

    /** When cropping automatically, keep the original and save the cropped version as a new clip (default). */
    var cropKeepOriginal: Boolean
        get() = sp.getBoolean("crop_keep_original", true)
        set(v) = sp.edit().putBoolean("crop_keep_original", v).apply()

    var shakeToSave: Boolean
        get() = sp.getBoolean("shake_save", false)
        set(v) = sp.edit().putBoolean("shake_save", v).apply()

    /** 0 = low, 1 = medium, 2 = high sensitivity. */
    var shakeLevel: Int
        get() = sp.getInt("shake_level", 1).coerceIn(0, 2)
        set(v) = sp.edit().putInt("shake_level", v).apply()

    var tagWithApp: Boolean
        get() = sp.getBoolean("tag_app", false)
        set(v) = sp.edit().putBoolean("tag_app", v).apply()

    /** Plain-text snapshot of the settings, included in exported diagnostic logs. */
    fun summary(): String = "buffer=${bufferMinutes}min quality=${quality} fps=$fps compression=${compression} audio=$audioEnabled maxBufferMb=$maxBufferMb " +
        "overlay=$overlayEnabled singleApp=$singleAppCapture cropStatusBar=$cropStatusBar lightMode=$lightMode gallery=$copyToGallery lang=$language postRoll=$postRollSeconds shake=$shakeToSave/$shakeLevel tagApp=$tagWithApp saveSeconds=$saveSeconds autoCrop=$autoCropBorders/keep=$cropKeepOriginal"

    companion object {
        val BUFFER_CHOICES = listOf(1, 3, 5, 10, 15)
        val POST_ROLL_CHOICES = listOf(0, 5, 10, 20)
        val FPS_CHOICES = listOf(24, 30, 60)
    }
}

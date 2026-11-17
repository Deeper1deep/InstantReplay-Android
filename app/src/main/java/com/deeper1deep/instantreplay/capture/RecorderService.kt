package com.deeper1deep.instantreplay.capture

import com.deeper1deep.instantreplay.i18n.tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.deeper1deep.instantreplay.MainActivity
import com.deeper1deep.instantreplay.R
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.data.RecorderState
import com.deeper1deep.instantreplay.data.ReplayLibrary
import com.deeper1deep.instantreplay.overlay.OverlayService
import com.deeper1deep.instantreplay.util.AppLog
import java.util.concurrent.Executors

class RecorderService : Service() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(com.deeper1deep.instantreplay.i18n.Lang.wrap(newBase)) }

    private var engine: RollingEngine? = null
    private lateinit var store: SegmentStore
    private lateinit var prefs: Prefs
    private var startElapsedMs = 0L
    private lateinit var library: ReplayLibrary
    private val saver = Executors.newSingleThreadExecutor()
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            updateStatus()
            ticker.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        library = ReplayLibrary(this)
        store = SegmentStore(library.bufferDir)
        createChannels()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_SAVE -> saveReplay(intent.getIntExtra(EXTRA_SECONDS, 30), intent.getIntExtra(EXTRA_POST, -1))
            ACTION_STOP -> stopAll()
            else -> if (engine == null) stopSelf()
        }
        return START_NOT_STICKY // a projection token cannot be reused after the process dies
    }

    private fun startRecording(intent: Intent) {
        if (engine != null) return
        AppLog.i("Recorder", "start requested")
        startInForeground(buildNotification(tr("Starting...")))
        val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (data == null) { stopAll(); return }
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val projection = mpm.getMediaProjection(code, data)
            store.clearAll()
            val e = RollingEngine(this, projection, store, prefs,
                onFatal = { msg -> ticker.post { fail(msg) } },
                onSegment = { })
            val dm = resources.displayMetrics
            val wantAudio = prefs.audioEnabled &&
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            e.start(dm, wantAudio)
            engine = e
            startElapsedMs = android.os.SystemClock.elapsedRealtime()
            RecorderState.update {
                it.copy(recording = true, cycleSeconds = 0, startedAtMs = System.currentTimeMillis(),
                    audioActive = e.audioRunning, message = if (prefs.audioEnabled && !e.audioRunning)
                        tr("Recording without audio (permission missing or blocked by the app)") else null)
            }
            if (prefs.overlayEnabled && prefs.overlayVisible && android.provider.Settings.canDrawOverlays(this)) {
                startService(Intent(this, OverlayService::class.java))
            }
            ticker.post(tick)
            startShakeDetection()
        } catch (t: Throwable) {
            AppLog.e("Recorder", "start failed", t)
            fail(tr("Could not start recording: %s", t.message))
        }
    }

    private var lowSpaceWarned = false
    private var statusTicks = 0
    /** Warns once, well before recording would have to stop for lack of storage; re-arms when space is freed. */
    private fun checkSpaceEarly() {
        if (++statusTicks % 15 != 0) return
        val free = library.bufferDir.usableSpace
        val warnAt = RollingEngine.MIN_FREE_BYTES * 3
        if (free < warnAt && !lowSpaceWarned) {
            lowSpaceWarned = true
            AppLog.w("Recorder", "low storage warning: ${free / (1024 * 1024)} MB free")
            notifyEvent(tr("Storage is getting low"), tr("Free up some space, or recording will stop to protect your phone."))
        } else if (free >= warnAt * 2) lowSpaceWarned = false
    }

    private fun updateStatus() {
        val e = engine ?: return
        checkSpaceEarly()
        val segs = store.completed()
        val seconds = if (segs.isEmpty()) 0 else
            ((System.currentTimeMillis() - segs.first().startMs) / 1000L).toInt()
        val capped = minOf(seconds, prefs.bufferMinutes * 60)
        // Black-screen hint: no frames for a while usually means a protected (FLAG_SECURE/DRM) window.
        val stale = e.lastFrameMs != 0L && System.currentTimeMillis() - e.lastFrameMs > 15_000
        val cycle = com.deeper1deep.instantreplay.data.BufferClock.cycleSeconds(android.os.SystemClock.elapsedRealtime() - startElapsedMs, prefs.bufferMinutes)
        RecorderState.update { it.copy(bufferedSeconds = capped, cycleSeconds = cycle, blackScreenHint = stale) }
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(tr("Buffering last %s", formatSecs(capped))))
    }

    private val pendingSaves = java.util.concurrent.atomic.AtomicInteger(0)

    /** [postOverride] ≥ 0 forces that many seconds after the press (the 15 s option uses 5); -1 = use the Settings value. */
    private fun saveReplay(seconds: Int, postOverride: Int = -1) {
        if (engine == null) {
            notifyEvent(tr("Not recording"), tr("Start recording first")); return
        }
        val post = if (postOverride >= 0) postOverride else prefs.postRollSeconds
        val pressMs = System.currentTimeMillis()        // the real moment of the tap, before anything is queued
        // Plan and lock NOW, so a save queued behind another one still keeps the footage from its own press.
        val plan = ReplayPlanner.plan(store.completed(), seconds)
        if (plan == null) {
            RecorderState.update { it.copy(message = tr("Nothing buffered yet - wait a few seconds")) }
            notifyEvent(tr("Nothing to save"), tr("Wait a few seconds after starting"))
            return
        }
        store.lock(plan.segments)
        pendingSaves.incrementAndGet()
        RecorderState.update { it.copy(saving = true, message = if (post > 0) tr("Capturing %s more seconds…", post) else it.message) }
        saver.execute {
            try {
                if (post > 0) {
                    val target = pressMs + post * 1000L
                    val deadline = System.currentTimeMillis() + post * 1000L + 12_000L
                    while (engine != null && System.currentTimeMillis() < deadline &&
                        (store.completed().maxOfOrNull { it.endMs } ?: 0L) < target) Thread.sleep(300)
                    val file = java.io.File(library.dir, ReplaySaver.fileName())
                    when (val r = RangeExporter.export(this, store, pressMs - seconds * 1000L, target, file, applyCrop = true)) {
                        is ExportResultUi.Ok -> onSaved(r.file, r.startMs, r.endMs, if (r.cutByGeometry) tr(" (only the part since the orientation change)") else "", "+${post}s")
                        is ExportResultUi.Failed -> {
                            RecorderState.update { it.copy(saving = false, message = tr("Save failed")) }
                            notifyEvent(tr("Save failed"), tr(r.reason))
                        }
                    }
                } else {
                    var out = ReplaySaver.save(plan, java.io.File(library.dir, ReplaySaver.fileName()))
                    if (out != null) {
                        val g = plan.segments.last()
                        out = RangeExporter.cropIfNeeded(this, out, portrait = if (g.width > 0) g.height >= g.width else null)
                    }
                    if (out != null) {
                        val note = if (plan.cutByGeometry) tr(" (only the part since the orientation change)") else ""
                        onSaved(out, plan.segments.first().startMs + plan.trimStartMs, plan.segments.last().endMs, note, "${plan.segments.size} segments")
                    } else {
                        RecorderState.update { it.copy(saving = false, message = tr("Save failed")) }
                        notifyEvent(tr("Save failed"), tr("No data could be written"))
                    }
                }
            } catch (t: Throwable) {
                AppLog.e("Recorder", "save failed", t)
                RecorderState.update { it.copy(saving = false, message = tr("Save failed: %s", t.message)) }
                notifyEvent(tr("Save failed"), t.message ?: tr("Unknown error"))
            } finally {
                store.unlock(plan.segments)
                if (pendingSaves.decrementAndGet() == 0) RecorderState.update { it.copy(saving = false) }
            }
        }
    }

    private val cropper = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun onSaved(out: java.io.File, startMs: Long, endMs: Long, note: String, info: String) {
        AppLog.i("Recorder", "saved ${out.name} (${out.length() / 1024} KB, $info)$note")
        RecorderState.update { it.copy(saving = false, message = tr("Replay saved: %s%s", out.name, note)) }
        notifyEvent(tr("Replay saved"), out.name)
        val autoCrop = prefs.autoCropBorders
        val keep = prefs.cropKeepOriginal
        val gallery = prefs.copyToGallery
        val tagApp = prefs.tagWithApp
        // Cropping (when enabled) runs on its own thread, after the save, so it can never delay or disturb saving/recording.
        cropper.execute {
            var final = out
            if (autoCrop) {
                when (val r = BorderCropper.process(this, out, keep)) {
                    is BorderCropper.Outcome.Cropped -> { final = r.file; AppLog.i("Recorder", "cropped borders: ${(r.removedFraction * 100).toInt()}% removed, replaced=${r.replacedOriginal}, file=${r.file.name}") }
                    is BorderCropper.Outcome.Unchanged -> AppLog.i("Recorder", "no border crop: ${r.reason}")
                    is BorderCropper.Outcome.Failed -> AppLog.w("Recorder", "border crop failed: ${r.reason}")
                }
            }
            if (gallery) AppLog.i("Recorder", "gallery copy: ${com.deeper1deep.instantreplay.util.GalleryExporter.export(this, final)}")
            if (tagApp) { AppTagger.tag(this, out, startMs, endMs); if (final != out) AppTagger.tag(this, final, startMs, endMs) }
        }
    }

    // ---- shake to save ----
    private var sensors: android.hardware.SensorManager? = null
    private var shakeListener: android.hardware.SensorEventListener? = null

    private fun startShakeDetection() {
        if (!prefs.shakeToSave || shakeListener != null) return
        val sm = getSystemService(android.hardware.SensorManager::class.java) ?: return
        val acc = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return
        val logic = ShakeLogic(ShakeLogic.thresholdFor(prefs.shakeLevel))
        val l = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                if (logic.onSample(e.timestamp / 1_000_000L, e.values[0], e.values[1], e.values[2])) {
                    AppLog.i("Recorder", "shake detected")
                    buzz()
                    if (!RecorderState.state.value.saving) { val s = prefs.saveSeconds; saveReplay(s, com.deeper1deep.instantreplay.data.SaveChoice.postFor(s)) }
                }
            }
            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
        }
        sm.registerListener(l, acc, android.hardware.SensorManager.SENSOR_DELAY_GAME, ticker)
        sensors = sm; shakeListener = l
    }

    private fun stopShakeDetection() {
        shakeListener?.let { sensors?.unregisterListener(it) }
        shakeListener = null; sensors = null
    }

    private fun buzz() = runCatching {
        val v = getSystemService(android.os.VibratorManager::class.java).defaultVibrator
        v.vibrate(android.os.VibrationEffect.createOneShot(60, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun singleAppMode() = Build.VERSION.SDK_INT >= 34 && prefs.singleAppCapture

    private fun fail(msg: String) {
        AppLog.e("Recorder", "fail: $msg")
        RecorderState.update { it.copy(message = msg) }
        notifyEvent(tr("Recording stopped"), msg)
        stopAll()
    }

    private fun stopAll() {
        AppLog.i("Recorder", "stop")
        ticker.removeCallbacks(tick)
        stopShakeDetection()
        cropper.shutdown()   // lets a running crop finish, accepts nothing new
        engine?.stop()
        engine = null
        store.clearAll()
        stopService(Intent(this, OverlayService::class.java))
        RecorderState.update { it.copy(recording = false, bufferedSeconds = 0, cycleSeconds = 0, saving = false, audioActive = false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        engine?.onConfigurationChanged(resources.displayMetrics)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) AppLog.w("Recorder", "onTrimMemory level=$level; ${com.deeper1deep.instantreplay.util.DeviceSnapshot.describe(this)}")
    }

    override fun onDestroy() {
        AppLog.i("Recorder", "service onDestroy; engineRunning=${engine != null}")
        ticker.removeCallbacks(tick)
        stopShakeDetection()
        engine?.stop()
        engine = null
        saver.shutdown()
        super.onDestroy()
    }

    private fun startInForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(NOTIF_ID, n)
    }

    private fun buildNotification(text: String): Notification {
        fun pi(action: String, req: Int, seconds: Int = 0) = PendingIntent.getService(
            this, req, Intent(this, RecorderService::class.java).setAction(action).putExtra(EXTRA_SECONDS, seconds),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH_REC)
            .setSmallIcon(R.drawable.ic_stat_replay)
            .setContentTitle(tr("Instant Replay is recording"))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, tr("Save 30s"), pi(ACTION_SAVE, 1, 30))
            .addAction(0, tr("Save 1m"), pi(ACTION_SAVE, 2, 60))
            .addAction(0, tr("Stop"), pi(ACTION_STOP, 3))
            .build()
    }

    private fun notifyEvent(title: String, text: String) {
        val n = NotificationCompat.Builder(this, CH_EVENTS)
            .setSmallIcon(R.drawable.ic_stat_replay)
            .setContentTitle(title).setContentText(text).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .build()
        getSystemService(NotificationManager::class.java).notify(System.currentTimeMillis().toInt(), n)
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_REC, getString(R.string.notif_channel_rec), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_EVENTS, getString(R.string.notif_channel_events), NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val ACTION_START = "com.deeper1deep.instantreplay.START"
        const val ACTION_SAVE = "com.deeper1deep.instantreplay.SAVE"
        const val ACTION_STOP = "com.deeper1deep.instantreplay.STOP"
        const val EXTRA_RESULT_CODE = "code"
        const val EXTRA_RESULT_DATA = "data"
        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_POST = "post"
        private const val CH_REC = "rec"
        private const val CH_EVENTS = "events"
        private const val NOTIF_ID = 1001

        fun formatSecs(s: Int): String = if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"

        /** [postSeconds] ≥ 0 overrides the Settings post-roll for this save (15 s option: 15 before + 5 after). */
        fun save(context: Context, seconds: Int, postSeconds: Int = -1) = context.startService(
            Intent(context, RecorderService::class.java).setAction(ACTION_SAVE).putExtra(EXTRA_SECONDS, seconds).putExtra(EXTRA_POST, postSeconds))

        /** Selects [seconds] as the save duration (persisted) and saves it. */
        fun saveChoice(context: Context, seconds: Int) {
            val s = com.deeper1deep.instantreplay.data.SaveChoice.normalize(seconds)
            Prefs(context).saveSeconds = s
            save(context, s, com.deeper1deep.instantreplay.data.SaveChoice.postFor(s))
        }

        /** Saves the currently selected duration (tile, main button). */
        fun saveSelected(context: Context) = saveChoice(context, Prefs(context).saveSeconds)

        fun stop(context: Context) = context.startService(
            Intent(context, RecorderService::class.java).setAction(ACTION_STOP))
    }
}

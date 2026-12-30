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
    private val saveGate = SaveGate()
    @Volatile private var stopRequested = false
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
        // The activity used startForegroundService, so EVERY start request must call
        // startForeground promptly — including "already recording" and bad-token ones —
        // or Android 12+ kills the process with ForegroundServiceDidNotStartInTimeException.
        try {
            startInForeground(buildNotification(tr("Starting...")))
        } catch (t: Throwable) {
            AppLog.e("Recorder", "startForeground failed", t)
            if (engine == null) stopSelf()
            return
        }
        if (engine != null) {
            AppLog.i("Recorder", "start requested while already recording; keeping current session")
            RecorderState.update { it.copy(message = tr("Already recording")) }
            return
        }
        stopRequested = false
        AppLog.i("Recorder", "start requested")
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
            // Assign before start(): if start() fails part-way, fail() -> stopAll() must be
            // able to tear the half-started engine down instead of leaking it.
            engine = e
            e.start(dm, wantAudio)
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

    private fun updateStatus() {
        val e = engine ?: return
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
        val eng = engine
        if (eng == null) {
            notifyEvent(tr("Not recording"), tr("Start recording first")); return
        }
        val post = if (postOverride >= 0) postOverride else prefs.postRollSeconds
        val pressMs = System.currentTimeMillis()
        if (!saveGate.allow(seconds * 1000 + post, pressMs)) { AppLog.i("Recorder", "duplicate save request ignored (${seconds}s +${post}s)"); return }        // the real moment of the tap, before anything is queued
        // Lock the footage around the press NOW, so a save queued behind another one
        // still keeps its own moment even if the pruner runs meanwhile.
        val lockedAtPress = store.lockOverlapping(pressMs - seconds * 1000L, pressMs)
        pendingSaves.incrementAndGet()
        RecorderState.update { it.copy(saving = true, message = if (post > 0) tr("Capturing %s more seconds…", post) else it.message) }
        try { saver.execute {
            try {
                // Finalise the in-progress segment first, so the clip includes the press
                // instead of ending up to a whole segment before it. Blocks this saver
                // thread briefly (keyframe + rotation); recording itself never pauses.
                eng.flushCurrentSegment()
                if (store.completed().isEmpty()) {
                    RecorderState.update { it.copy(message = tr("Nothing buffered yet - wait a few seconds")) }
                    notifyEvent(tr("Nothing to save"), tr("Wait a few seconds after starting"))
                    return@execute
                }
                // With post-roll, wait for the extra seconds to be recorded; without it,
                // end half a second after the press (the flushed segment ends there).
                val target = pressMs + if (post > 0) post * 1000L else 500L
                if (post > 0) {
                    val deadline = System.currentTimeMillis() + post * 1000L + 12_000L
                    while (engine != null && System.currentTimeMillis() < deadline &&
                        (store.completed().maxOfOrNull { it.endMs } ?: 0L) < target) Thread.sleep(300)
                }
                val file = java.io.File(library.dir, ReplaySaver.fileName())
                when (val r = RangeExporter.export(this, store, pressMs - seconds * 1000L, target, file, applyCrop = true)) {
                    is ExportResultUi.Ok -> {
                        val note = shorterNote((r.endMs - r.startMs) / 1000, seconds + post) +
                            if (r.cutByGeometry) tr(" (only the part since the orientation change)") else ""
                        onSaved(r.file, r.startMs, r.endMs, note, "${seconds}s +${post}s")
                    }
                    is ExportResultUi.Failed -> {
                        RecorderState.update { it.copy(message = tr("Save failed")) }
                        notifyEvent(tr("Save failed"), tr(r.reason))
                    }
                }
            } catch (t: Throwable) {
                AppLog.e("Recorder", "save failed", t)
                RecorderState.update { it.copy(message = tr("Save failed: %s", t.message)) }
                notifyEvent(tr("Save failed"), t.message?.let { tr(it) } ?: tr("Unknown error"))
            } finally {
                store.unlock(lockedAtPress)
                saveFinished()
            }
        } } catch (e: java.util.concurrent.RejectedExecutionException) {
            AppLog.w("Recorder", "save rejected: service is shutting down")
            store.unlock(lockedAtPress)
            saveFinished()
            notifyEvent(tr("Save failed"), tr("Recording was stopped before the save could start"))
        }
    }

    /** Honest note when the buffer held less than the requested duration (2 s of slack for segment edges). */
    private fun shorterNote(actualSeconds: Long, requestedSeconds: Int): String =
        if (actualSeconds < requestedSeconds - 2) tr(" (only %ss of %ss was buffered)", actualSeconds, requestedSeconds) else ""

    /** One save finished (either way): "saving" stays on while any other save is still running; a deferred stop completes now. */
    private fun saveFinished() {
        val left = pendingSaves.decrementAndGet()
        RecorderState.update { it.copy(saving = left > 0) }
        if (left == 0 && stopRequested) ticker.post { finishStop() }
    }

    private val cropper = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun onSaved(out: java.io.File, startMs: Long, endMs: Long, note: String, info: String) {
        AppLog.i("Recorder", "saved ${out.name} (${out.length() / 1024} KB, $info)$note")
        RecorderState.update { it.copy(message = tr("Replay saved: %s%s", out.name, note)) }
        notifyEvent(tr("Replay saved"), out.name)
        val autoCrop = prefs.autoCropBorders
        val keep = prefs.cropKeepOriginal
        val gallery = prefs.copyToGallery
        val tagApp = prefs.tagWithApp
        // Cropping (when enabled) runs on its own thread, after the save, so it can never delay or disturb saving/recording.
        try { cropper.execute {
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
        } } catch (e: java.util.concurrent.RejectedExecutionException) {
            AppLog.w("Recorder", "post-save processing skipped: service is shutting down")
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
        engine?.stop()   // closes the last segment so its footage is available to saves that are still running
        engine = null
        stopService(Intent(this, OverlayService::class.java))
        RecorderState.update { it.copy(recording = false, bufferedSeconds = 0, cycleSeconds = 0, audioActive = false) }
        stopRequested = true
        if (pendingSaves.get() == 0) finishStop()
        else {
            AppLog.i("Recorder", "stop deferred: ${pendingSaves.get()} save(s) still running")
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification(tr("Finishing your save…")))
        }
    }

    /** Final shutdown: only reached once no save needs the buffer or the service any more. */
    private fun finishStop() {
        if (!stopRequested) return
        cropper.shutdown()   // lets a running crop finish, accepts nothing new
        store.clearAll()     // locked segments are kept
        RecorderState.update { it.copy(saving = false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        engine?.onConfigurationChanged(resources.displayMetrics)
    }

    override fun onDestroy() {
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
            .addAction(0, "Save 30s", pi(ACTION_SAVE, 1, 30))
            .addAction(0, "Save 1m", pi(ACTION_SAVE, 2, 60))
            .addAction(0, "Stop", pi(ACTION_STOP, 3))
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

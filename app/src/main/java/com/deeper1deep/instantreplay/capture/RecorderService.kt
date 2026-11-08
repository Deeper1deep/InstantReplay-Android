package com.deeper1deep.instantreplay.capture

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
import java.util.concurrent.Executors

class RecorderService : Service() {
    private var engine: RollingEngine? = null
    private lateinit var store: SegmentStore
    private lateinit var prefs: Prefs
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
            ACTION_SAVE -> saveReplay(intent.getIntExtra(EXTRA_SECONDS, 30))
            ACTION_STOP -> stopAll()
            else -> if (engine == null) stopSelf()
        }
        return START_NOT_STICKY // a projection token cannot be reused after the process dies
    }

    private fun startRecording(intent: Intent) {
        if (engine != null) return
        startInForeground(buildNotification("Starting..."))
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
            RecorderState.update {
                it.copy(recording = true, startedAtMs = System.currentTimeMillis(),
                    audioActive = e.audioRunning, message = if (prefs.audioEnabled && !e.audioRunning)
                        "Recording without audio (permission missing or blocked by the app)" else null)
            }
            if (prefs.overlayEnabled && prefs.overlayVisible && android.provider.Settings.canDrawOverlays(this)) {
                startService(Intent(this, OverlayService::class.java))
            }
            ticker.post(tick)
        } catch (t: Throwable) {
            fail("Could not start recording: ${t.message}")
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
        RecorderState.update { it.copy(bufferedSeconds = capped, blackScreenHint = stale) }
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification("Buffering last ${formatSecs(capped)}"))
    }

    private fun saveReplay(seconds: Int) {
        if (engine == null) {
            notifyEvent("Not recording", "Start recording first"); return
        }
        RecorderState.update { it.copy(saving = true) }
        saver.execute {
            val segs = store.completed()
            val plan = ReplayPlanner.plan(segs, seconds)
            if (plan == null) {
                RecorderState.update { it.copy(saving = false, message = "Nothing buffered yet - wait a few seconds") }
                notifyEvent("Nothing to save", "Wait a few seconds after starting")
                return@execute
            }
            store.lock(plan.segments)
            try {
                var out = ReplaySaver.save(plan, java.io.File(library.dir, ReplaySaver.fileName()))
                if (out != null && prefs.cropStatusBar && !singleAppMode()) {
                    val id = resources.getIdentifier("status_bar_height", "dimen", "android")
                    val sb = if (id > 0) resources.getDimensionPixelSize(id) else 0
                    val screenH = resources.displayMetrics.heightPixels
                    out = StatusBarCropper.crop(this, out, sb, screenH) ?: out
                }
                if (out != null) {
                    RecorderState.update { it.copy(saving = false, message = "Replay saved: ${out.name}") }
                    notifyEvent("Replay saved", out.name)
                } else {
                    RecorderState.update { it.copy(saving = false, message = "Save failed") }
                    notifyEvent("Save failed", "No data could be written")
                }
            } catch (t: Throwable) {
                RecorderState.update { it.copy(saving = false, message = "Save failed: ${t.message}") }
                notifyEvent("Save failed", t.message ?: "Unknown error")
            } finally {
                store.unlock(plan.segments)
            }
        }
    }

    private fun singleAppMode() = Build.VERSION.SDK_INT >= 34 && prefs.singleAppCapture

    private fun fail(msg: String) {
        RecorderState.update { it.copy(message = msg) }
        notifyEvent("Recording stopped", msg)
        stopAll()
    }

    private fun stopAll() {
        ticker.removeCallbacks(tick)
        engine?.stop()
        engine = null
        store.clearAll()
        stopService(Intent(this, OverlayService::class.java))
        RecorderState.update { it.copy(recording = false, bufferedSeconds = 0, saving = false, audioActive = false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        engine?.onConfigurationChanged(resources.displayMetrics)
    }

    override fun onDestroy() {
        ticker.removeCallbacks(tick)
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
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Instant Replay is recording")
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
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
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
        private const val CH_REC = "rec"
        private const val CH_EVENTS = "events"
        private const val NOTIF_ID = 1001

        fun formatSecs(s: Int): String = if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"

        fun save(context: Context, seconds: Int) = context.startService(
            Intent(context, RecorderService::class.java).setAction(ACTION_SAVE).putExtra(EXTRA_SECONDS, seconds))

        fun stop(context: Context) = context.startService(
            Intent(context, RecorderService::class.java).setAction(ACTION_STOP))
    }
}

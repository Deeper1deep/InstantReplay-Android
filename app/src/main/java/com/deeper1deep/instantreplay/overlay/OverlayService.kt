package com.deeper1deep.instantreplay.overlay

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.deeper1deep.instantreplay.MainActivity
import com.deeper1deep.instantreplay.capture.RecorderService
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.data.RecorderState
import kotlin.math.abs

/** Draggable floating button + small control panel shown above other apps. */
class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() { updateBubble(); handler.postDelayed(this, 1000) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = Prefs(this)
        if (!android.provider.Settings.canDrawOverlays(this)) { stopSelf(); return }
        addBubble()
        handler.post(refresh)
    }

    /** The button sits inside the status-bar band, which is cropped out of saved clips. */
    private fun statusBarPx(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun singleApp() = Build.VERSION.SDK_INT >= 34 && prefs.singleAppCapture

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun layoutType() =
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val size = if (singleApp()) dp(48) else statusBarPx().coerceAtLeast(dp(24))
        val tv = TextView(this).apply {
            text = "●"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            alpha = prefs.overlayAlpha
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#4F5BFF")) }
        }
        val lp = WindowManager.LayoutParams(size, size, layoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.overlayX; y = if (singleApp()) prefs.overlayY.coerceAtLeast(statusBarPx()) else 0
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    if (moved) { lp.x = startX + dx.toInt(); lp.y = if (singleApp()) (startY + dy.toInt()).coerceAtLeast(statusBarPx()) else 0; wm.updateViewLayout(tv, lp) }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) { prefs.overlayX = lp.x; if (singleApp()) prefs.overlayY = lp.y } else togglePanel()
                }
            }
            true
        }
        wm.addView(tv, lp)
        bubble = tv; bubbleParams = lp
    }

    private fun updateBubble() {
        val s = RecorderState.state.value
        val color = when {
            s.saving -> "#F5A623"
            s.recording -> "#22E39A"
            else -> "#4F5BFF"
        }
        (bubble?.background as? GradientDrawable)?.setColor(Color.parseColor(color))
        bubble?.alpha = prefs.overlayAlpha
        if (!s.recording) stopSelf()
    }

    private fun togglePanel() {
        if (panel != null) { closePanel(); return }
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Color.parseColor("#EE141826")) }
        }
        fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor("#2A3050")) }
            setOnClickListener { onClick(); closePanel() }
        }.also { p.addView(it, LinearLayout.LayoutParams(dp(200), dp(44)).apply { topMargin = dp(6) }) }

        btn("Save last 30 seconds") { RecorderService.save(this, 30) }
        btn("Save last 1 minute") { RecorderService.save(this, 60) }
        btn("Save last 2 minutes") { RecorderService.save(this, 120) }
        btn("Save last 5 minutes") { RecorderService.save(this, 300) }
        btn("Open app") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        btn("Stop recording") { RecorderService.stop(this) }
        btn("Hide button") { prefs.overlayVisible = false; stopSelf() }

        val bp = bubbleParams!!
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType(), WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (bp.x + bp.width + dp(8)).coerceAtMost(resources.displayMetrics.widthPixels - dp(230))
            y = bp.height
        }
        wm.addView(p, lp)
        panel = p
    }

    private fun closePanel() {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(refresh)
        closePanel()
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        super.onDestroy()
    }
}

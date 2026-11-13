package com.deeper1deep.instantreplay.overlay

import com.deeper1deep.instantreplay.i18n.tr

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
import android.widget.ImageView
import android.widget.GridLayout
import android.widget.TextView
import com.deeper1deep.instantreplay.R
import android.graphics.PorterDuff
import com.deeper1deep.instantreplay.MainActivity
import com.deeper1deep.instantreplay.capture.RecorderService
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.data.SaveChoice
import com.deeper1deep.instantreplay.data.RecorderState
import kotlin.math.abs

/** Draggable floating button + small control panel shown above other apps. */
class OverlayService : Service() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(com.deeper1deep.instantreplay.i18n.Lang.wrap(newBase)) }

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private var bubble: ImageView? = null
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
        val size = if (singleApp()) dp(52) else statusBarPx().coerceAtLeast(dp(24))
        val tv = ImageView(this).apply {
            setImageResource(R.drawable.ic_overlay_replay)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(size / 4, size / 4, size / 4, size / 4)
            alpha = prefs.overlayAlpha
            contentDescription = tr("Instant Replay controls")
            background = ring("#6C7BFF")
            setColorFilter(Color.parseColor("#6C7BFF"), PorterDuff.Mode.SRC_IN)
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
                MotionEvent.ACTION_DOWN -> { tv.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start(); downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    if (moved) { lp.x = startX + dx.toInt(); lp.y = if (singleApp()) (startY + dy.toInt()).coerceAtLeast(statusBarPx()) else 0; wm.updateViewLayout(tv, lp) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tv.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    if (e.action == MotionEvent.ACTION_CANCEL) return@setOnTouchListener true
                    if (moved) { prefs.overlayX = lp.x; if (singleApp()) prefs.overlayY = lp.y } else togglePanel()
                }
            }
            true
        }
        wm.addView(tv, lp)
        bubble = tv; bubbleParams = lp
    }

    private fun ring(hex: String) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#FF171A26"))
        setStroke(dp(2), Color.parseColor(hex))
    }

    private fun updateBubble() {
        val s = RecorderState.state.value
        val color = when {
            s.saving -> "#F5B14C"
            s.recording -> "#2BE4A0"
            else -> "#6C7BFF"
        }
        bubble?.background = ring(color)
        bubble?.setColorFilter(Color.parseColor(color), PorterDuff.Mode.SRC_IN)
        bubble?.alpha = prefs.overlayAlpha
        if (!s.recording) stopSelf()
    }

    private fun togglePanel() {
        if (panel != null) { closePanel(); return }
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat(); setColor(Color.parseColor("#F512151F")); setStroke(dp(1), Color.parseColor("#2A2F45"))
            }
            alpha = 0f; scaleX = 0.94f; scaleY = 0.94f
        }
        val st = RecorderState.state.value
        p.addView(TextView(this).apply {
            text = tr("Recording · ") + RecorderService.formatSecs(st.bufferedSeconds) + " buffered"
            setTextColor(Color.parseColor("#2BE4A0")); textSize = 12f
            setPadding(dp(8), dp(4), dp(8), dp(8))
        })
        fun styled(label: String, fill: String, text: String, bold: Boolean, onClick: () -> Unit) = Button(this).apply {
            this.text = label; isAllCaps = false; textSize = 14f
            setTextColor(Color.parseColor(text))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            minHeight = dp(48); minimumHeight = dp(48)
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.parseColor(fill)) }
            setOnTouchListener { v, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                }
                false
            }
            setOnClickListener { onClick(); closePanel() }
        }
        val grid = GridLayout(this).apply { columnCount = 2 }
        fun cell(b: Button, bold: Boolean = false) {
            val lp = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f))
            lp.width = dp(104); lp.height = dp(48); lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            grid.addView(b, lp)
        }
        // One selection value (Prefs.saveSeconds) drives every duration button; exactly one is green.
        val durationButtons = LinkedHashMap<Int, Button>()
        fun paint(b: Button, selected: Boolean) {
            b.setTextColor(Color.parseColor(if (selected) "#04130D" else "#EEF0FA"))
            b.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            b.background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.parseColor(if (selected) "#2BE4A0" else "#1D2132")) }
        }
        fun refreshDurations() { val sel = prefs.saveSeconds; durationButtons.forEach { (s, b) -> paint(b, SaveChoice.isSelected(s, sel)) } }
        SaveChoice.CHOICES.forEach { sec ->
            val b = styled(SaveChoice.label(sec), "#1D2132", "#EEF0FA", false) { prefs.saveSeconds = sec; refreshDurations(); RecorderService.saveChoice(this, sec) }
            durationButtons[sec] = b
            cell(b)
        }
        refreshDurations()
        p.addView(grid)
        p.addView(styled(tr("Replay Timeline"), "#1D2132", "#8F9BFF", true) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_TIMELINE))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun small(b: Button) = row.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        small(styled(tr("Open app"), "#00000000", "#B7BDD6", false) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
        small(styled(tr("Hide"), "#00000000", "#B7BDD6", false) { prefs.overlayVisible = false; stopSelf() })
        small(styled(tr("Stop"), "#24FF6B86", "#FF6B86", true) { RecorderService.stop(this) })
        p.addView(row)

        val bp = bubbleParams!!
        val sw = resources.displayMetrics.widthPixels
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType(), WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            val panelW = dp(232)
            x = (if (bp.x + bp.width + dp(8) + panelW <= sw) bp.x + bp.width + dp(8) else (bp.x - panelW - dp(8)).coerceAtLeast(dp(8)))
            y = if (singleApp()) bp.y else bp.height
        }
        wm.addView(p, lp)
        p.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start()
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

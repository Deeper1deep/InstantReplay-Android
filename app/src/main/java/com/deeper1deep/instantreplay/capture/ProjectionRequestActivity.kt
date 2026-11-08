package com.deeper1deep.instantreplay.capture

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import com.deeper1deep.instantreplay.data.RecorderState

/**
 * Asks the user for screen-capture consent. The result token is single-use and is handed
 * straight to the foreground service; it is never cached or reused.
 */
class ProjectionRequestActivity : ComponentActivity() {
    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            val i = Intent(this, RecorderService::class.java).apply {
                action = RecorderService.ACTION_START
                putExtra(RecorderService.EXTRA_RESULT_CODE, r.resultCode)
                putExtra(RecorderService.EXTRA_RESULT_DATA, r.data)
            }
            startForegroundService(i)
        } else {
            RecorderState.update { it.copy(message = "Screen capture permission was denied") }
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val intent = if (android.os.Build.VERSION.SDK_INT >= 34) {
                val cfg = if (com.deeper1deep.instantreplay.data.Prefs(this).singleAppCapture)
                    android.media.projection.MediaProjectionConfig.createConfigForUserChoice()
                else android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()
                mpm.createScreenCaptureIntent(cfg)
            } else mpm.createScreenCaptureIntent()
            launcher.launch(intent)
        }
    }
}

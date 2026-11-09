package com.deeper1deep.instantreplay.overlay

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.deeper1deep.instantreplay.capture.ProjectionRequestActivity
import com.deeper1deep.instantreplay.capture.RecorderService
import com.deeper1deep.instantreplay.data.RecorderState
import com.deeper1deep.instantreplay.i18n.Lang
import com.deeper1deep.instantreplay.i18n.tr

/** Quick Settings tile that starts / stops recording without opening the app screen. */
class RecordTileService : TileService() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(Lang.wrap(newBase)) }

    override fun onStartListening() = refresh()

    override fun onClick() {
        if (RecorderState.state.value.recording) {
            RecorderService.stop(this)
        } else {
            val i = Intent(this, ProjectionRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION") startActivityAndCollapse(i)
            }
        }
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        val rec = RecorderState.state.value.recording
        t.state = if (rec) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = if (rec) tr("Stop recording") else tr("Start recording")
        t.updateTile()
    }
}

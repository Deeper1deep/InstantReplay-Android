package com.deeper1deep.instantreplay.overlay

import com.deeper1deep.instantreplay.i18n.tr

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.deeper1deep.instantreplay.capture.RecorderService
import com.deeper1deep.instantreplay.data.RecorderState

/** Quick Settings tile: saves the last 30 s without any on-screen button (so nothing appears in the recording). */
class SaveTileService : TileService() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(com.deeper1deep.instantreplay.i18n.Lang.wrap(newBase)) }

    override fun onStartListening() = refresh()

    override fun onClick() {
        if (RecorderState.state.value.recording) RecorderService.saveSelected(this)
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        val rec = RecorderState.state.value.recording
        t.state = if (rec) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = tr("Save replay")
        t.updateTile()
    }
}

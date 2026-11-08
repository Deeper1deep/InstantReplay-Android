package com.deeper1deep.instantreplay.ui

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.deeper1deep.instantreplay.BuildConfig
import com.deeper1deep.instantreplay.Route
import com.deeper1deep.instantreplay.capture.RecorderService
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.data.RecState
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.data.ReplayLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(
    state: RecState, onStart: () -> Unit, onStop: () -> Unit, onSave: (Int) -> Unit,
    onNav: (Route) -> Unit, onPlay: (ReplayItem) -> Unit,
    onRequestOverlay: () -> Unit, onRequestAudio: () -> Unit, onRequestNotifications: () -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val lib = remember { ReplayLibrary(ctx) }
    var recent by remember { mutableStateOf<List<ReplayItem>>(emptyList()) }
    var count by remember { mutableIntStateOf(0) }
    var used by remember { mutableStateOf(0L) }
    var bufferMin by remember { mutableIntStateOf(prefs.bufferMinutes) }
    var permTick by remember { mutableIntStateOf(0) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permTick++ }
    LaunchedEffect(state.saving, state.recording) {
        withContext(Dispatchers.IO) {
            val all = lib.list(); recent = all.take(8); count = all.size; used = lib.totalBytes()
        }
    }

    val overlayOk = Settings.canDrawOverlays(ctx)
    val audioOk = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val notifOk = android.os.Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    @Suppress("UNUSED_VARIABLE") val tick = permTick

    Page("Instant Replay", actions = {
        Box(Modifier.clip(RoundedCornerShape(999.dp)).background(IR.Surface).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text("v${BuildConfig.VERSION_NAME}", color = IR.TextDim, style = Type.Caption)
        }
    }) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ---- Hero
            Column(
                Modifier.fillMaxWidth().clip(Shapes.Hero)
                    .background(Brush.linearGradient(listOf(if (state.recording) IR.Rec.copy(alpha = 0.16f) else IR.Primary.copy(alpha = 0.2f), IR.Surface)))
                    .padding(22.dp).animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusDot(if (state.recording) IR.Rec else IR.TextDim, pulse = state.recording)
                    Text(
                        if (state.recording) "Rolling buffer active" else "Not recording",
                        color = if (state.recording) IR.Rec else IR.TextDim, style = Type.Label.copy(fontSize = 13.sp),
                        modifier = Modifier.weight(1f),
                    )
                    Text("${prefs.bufferMinutes} min window", color = IR.TextDim, style = Type.Caption)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (state.recording) formatClock(state.bufferedSeconds) else "${prefs.bufferMinutes}:00",
                    style = Type.Display, color = if (state.recording) IR.Text else IR.TextDim,
                    modifier = Modifier.semantics { contentDescription = if (state.recording) "Buffered ${state.bufferedSeconds} seconds" else "Buffer length ${prefs.bufferMinutes} minutes" },
                )
                Text(if (state.recording) "buffered and ready to save" else "will be kept once recording starts", color = IR.TextDim, style = Type.Body)
                if (state.recording) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (state.bufferedSeconds / (prefs.bufferMinutes * 60f)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                        color = IR.Rec, trackColor = IR.SurfaceHi,
                    )
                }
                Spacer(Modifier.height(14.dp))
                if (!state.recording) {
                    IRButton("Start recording", onStart, Modifier.fillMaxWidth(), BtnKind.Primary, icon = Icons.Rounded.FiberManualRecord)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        IRButton(if (state.saving) "Saving…" else "Save replay", { onSave(30) }, Modifier.weight(1f), BtnKind.Live, enabled = !state.saving, icon = Icons.Rounded.SaveAlt)
                        IRButton("Stop", onStop, Modifier.width(96.dp), BtnKind.Danger, icon = Icons.Rounded.Stop)
                    }
                }
            }

            state.message?.let { Notice(it, IR.Warn) }
            if (state.blackScreenHint) Notice("No new frames are arriving. The current app may block screen capture (DRM / FLAG_SECURE), which shows a black screen. This cannot be bypassed.", IR.Warn)

            // ---- Buffer length + quality
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IRCard(Modifier.weight(1f)) {
                    Column(Modifier.padding(14.dp)) {
                        Text("BUFFER", color = IR.TextDim, style = Type.Caption)
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1, 3, 5).forEach { m -> IRChip("${m}m", bufferMin == m) { bufferMin = m; prefs.bufferMinutes = m } }
                        }
                        if (state.recording) Text("Applies to the next session", color = IR.TextDim, style = Type.Caption, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                StatCard("Quality", "${prefs.quality.label} · ${prefs.fps}", Modifier.width(118.dp))
            }

            // ---- Stats
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("Clips", "$count", Modifier.weight(1f))
                StatCard("Storage", Formatter.formatShortFileSize(ctx, used), Modifier.weight(1f))
                StatCard("Audio", if (!prefs.audioEnabled) "Off" else if (state.recording && !state.audioActive) "Silent" else "On", Modifier.weight(1f),
                    if (prefs.audioEnabled) IR.Rec else IR.TextDim)
            }

            // ---- Latest clips
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Latest clips", style = Type.Heading, modifier = Modifier.weight(1f))
                if (recent.isNotEmpty()) Text("See all", color = IR.PrimaryText, style = Type.Label.copy(fontSize = 13.sp),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickableNav { onNav(Route.Library) }.padding(8.dp))
            }
            if (recent.isEmpty()) {
                IRCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("No clips yet", style = Type.Label)
                        Text("Start recording, then tap Save replay or use the floating button.", color = IR.TextDim, style = Type.Body)
                    }
                }
            } else LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(recent, key = { it.file.name }) { item -> ClipTile(item, Modifier.width(150.dp)) { onPlay(item) } }
            }

            // ---- Floating control + permissions
            IRCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    SettingRow("Floating button", if (prefs.overlayEnabled) "Shown while recording" else "Hidden", onClick = { onNav(Route.Settings) }) {
                        Text("Settings", color = IR.PrimaryText, style = Type.Label.copy(fontSize = 13.sp))
                    }
                }
            }
            IRCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text("Permissions", style = Type.Heading, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                    PermRow("Display over other apps", "Needed for the floating button", overlayOk, onRequestOverlay)
                    Divider()
                    PermRow("Device audio", "Microphone permission enables audio capture", audioOk || !prefs.audioEnabled, onRequestAudio)
                    Divider()
                    PermRow("Notifications", "Recording status and quick actions", notifOk, onRequestNotifications)
                }
            }
            if (!state.recording && android.os.Build.VERSION.SDK_INT >= 34 && prefs.singleAppCapture) {
                Notice("Tip: choose “A single app” in the next system dialog to keep the floating button out of your clips.", IR.PrimaryText, icon = true)
            }
        }
    }
}

internal fun formatClock(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

@Composable
private fun PermRow(title: String, subtitle: String, ok: Boolean, onGrant: () -> Unit) {
    SettingRow(title, subtitle) {
        if (ok) Icon(Icons.Rounded.CheckCircle, "Granted", tint = IR.Rec, modifier = Modifier.size(24.dp))
        else IRButton("Grant", onGrant, Modifier.height(44.dp), BtnKind.Secondary)
    }
}

@Composable
internal fun Notice(text: String, tint: Color, icon: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(IR.SurfaceHi).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Rounded.Info, null, tint = tint, modifier = Modifier.size(20.dp))
        Text(text, color = IR.TextSoft, style = Type.Body)
    }
}

@Composable
private fun Modifier.clickableNav(onClick: () -> Unit): Modifier = this.pressable(onClick = onClick)

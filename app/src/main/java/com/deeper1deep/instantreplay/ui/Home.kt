package com.deeper1deep.instantreplay.ui

import com.deeper1deep.instantreplay.i18n.tr

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.ContentCut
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
    state: RecState, onStart: () -> Unit, onStop: () -> Unit, onSave: (Int, Int) -> Unit,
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

    val missing = !overlayOk || (prefs.audioEnabled && !audioOk) || !notifOk

    Page(tr("Instant Replay"), leading = {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(com.deeper1deep.instantreplay.R.drawable.ic_logo), null,
            Modifier.padding(end = 10.dp).size(40.dp),
        )
    }, actions = {
        Box(Modifier.clip(RoundedCornerShape(999.dp)).background(IR.Surface).border(1.dp, IR.OutlineSoft, RoundedCornerShape(999.dp)).padding(horizontal = 10.dp, vertical = 5.dp)) {
            Text("v${BuildConfig.VERSION_NAME}", color = IR.TextDim, style = Type.Caption.copy(fontSize = 11.sp))
        }
    }) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ---- Hero
            val heroTint = if (state.recording) Color(0xFF10231F) else Color(0xFF14172A)
            Column(
                Modifier.fillMaxWidth().clip(Shapes.Hero)
                    .background(Brush.linearGradient(listOf(heroTint, Color(0xFF0C1018)), start = androidx.compose.ui.geometry.Offset(0f, 0f), end = androidx.compose.ui.geometry.Offset(700f, 1100f)))
                    .border(1.dp, Color(0xFF1E2433), Shapes.Hero)
                    .padding(22.dp).animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(Modifier.size(18.dp).clip(CircleShape).background((if (state.recording) IR.Rec else IR.TextDim).copy(alpha = 0.18f)))
                        StatusDot(if (state.recording) IR.Rec else IR.TextDim, pulse = state.recording)
                    }
                    Text(
                        if (state.recording) tr("Rolling buffer active") else tr("Not recording"),
                        color = if (state.recording) IR.Rec else IR.TextDim, style = Type.Label.copy(fontSize = 13.sp),
                        modifier = Modifier.weight(1f),
                    )
                    Text(tr("%s min window", prefs.bufferMinutes), color = IR.TextDim, style = Type.Caption)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (state.recording) formatClock(state.cycleSeconds) else "${prefs.bufferMinutes}:00",
                    style = Type.Display, color = if (state.recording) IR.Text else IR.TextDim,
                    modifier = Modifier.semantics { contentDescription = if (state.recording) tr("Buffered %s seconds", state.cycleSeconds) else tr("Buffer length %s minutes", prefs.bufferMinutes) },
                )
                Text(if (state.recording) "buffered and ready to save" else "will be kept once recording starts", color = IR.TextDim, style = Type.Body)
                Spacer(Modifier.height(8.dp))
                val frac = if (state.recording) (state.cycleSeconds / (prefs.bufferMinutes * 60f)).coerceIn(0.02f, 1f) else 0f
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)).background(Color(0xFF1B2030))) {
                    if (frac > 0f) Box(Modifier.fillMaxWidth(frac).height(6.dp).clip(RoundedCornerShape(999.dp))
                        .background(Brush.horizontalGradient(listOf(IR.Rec, IR.Primary))))
                }
                Spacer(Modifier.height(14.dp))
                if (!state.recording) {
                    IRButton(tr("Start recording"), onStart, Modifier.fillMaxWidth().height(52.dp), BtnKind.Primary, icon = Icons.Rounded.FiberManualRecord, shape = Shapes.HeroButton)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        IRButton(if (state.saving) tr("Saving…") else tr("Save replay"), { onSave(prefs.saveSeconds, -1) }, Modifier.weight(1f).height(52.dp), BtnKind.Live, enabled = !state.saving, icon = Icons.Rounded.SaveAlt, shape = Shapes.HeroButton)
                        IRButton(tr("15 s"), { onSave(15, -1) }, Modifier.weight(0.5f).height(52.dp), BtnKind.Secondary, enabled = !state.saving, shape = Shapes.HeroButton)
                        IRButton("", onStop, Modifier.size(52.dp), BtnKind.Secondary, icon = Icons.Rounded.Stop, shape = Shapes.HeroButton, iconOnly = true, description = tr("Stop recording"))
                    }
                }
            }

            // ---- Tools
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolCard(tr("Replay Timeline"), if (state.recording) tr("Pick any moment in the buffer") else tr("Start recording first"), Icons.Rounded.Timeline, state.recording, Modifier.weight(1f)) { onNav(Route.Timeline) }
                ToolCard(tr("Video editor"), tr("Trim a saved clip"), Icons.Rounded.ContentCut, true, Modifier.weight(1f)) { onNav(Route.Library) }
            }

            state.message?.let { Notice(it, IR.Warn) }
            if (state.blackScreenHint) Notice(tr("No new frames are arriving. The current app may block screen capture (DRM / FLAG_SECURE), which shows a black screen. This cannot be bypassed."), IR.Warn)

            // ---- Buffer length + quality
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IRCard(Modifier.weight(1f)) {
                    Column(Modifier.padding(14.dp)) {
                        Text(tr("BUFFER"), color = IR.TextDim, style = Type.Caption.copy(fontSize = 11.sp, letterSpacing = 0.4.sp))
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1, 3, 5).forEach { m -> IRChip("${m}m", bufferMin == m) { bufferMin = m; prefs.bufferMinutes = m } }
                        }
                        if (state.recording) Text(tr("Applies to the next session"), color = IR.TextDim, style = Type.Caption, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                StatCard(tr("Quality"), "${tr(prefs.quality.label)} · ${prefs.fps}", Modifier.width(118.dp))
            }

            // ---- Stats
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard(tr("Clips"), "$count", Modifier.weight(1f))
                StatCard(tr("Storage"), Formatter.formatShortFileSize(ctx, used), Modifier.weight(1f))
                StatCard(tr("Audio"), if (!prefs.audioEnabled) tr("Off") else if (state.recording && !state.audioActive) tr("Silent") else "On", Modifier.weight(1f),
                    if (prefs.audioEnabled) IR.Rec else IR.TextDim)
            }

            // ---- Latest clips
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Latest clips"), style = Type.Heading, modifier = Modifier.weight(1f))
                if (recent.isNotEmpty()) Text(tr("See all"), color = IR.PrimaryText, style = Type.Label.copy(fontSize = 13.sp),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickableNav { onNav(Route.Library) }.padding(8.dp))
            }
            if (recent.isEmpty()) {
                IRCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tr("No clips yet"), style = Type.Label)
                        Text(tr("Start recording, then tap Save replay or use the floating button."), color = IR.TextDim, style = Type.Body)
                    }
                }
            } else LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(recent.take(5), key = { it.file.name }) { item -> ClipTile(item, Modifier.width(150.dp), compact = true) { onPlay(item) } }
                if (count > 5) item {
                    Box(
                        Modifier.width(132.dp).height(80.dp).clip(RoundedCornerShape(16.dp))
                            .border(1.dp, IR.Outline, RoundedCornerShape(16.dp)).clickableNav { onNav(Route.Library) },
                        contentAlignment = Alignment.Center,
                    ) { Text("+${count - 5}", color = IR.TextDim, style = Type.Heading) }
                }
            }

            // ---- Permissions: only when something is missing
            if (missing) IRCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text(tr("Needs your attention"), style = Type.Heading, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                    if (!overlayOk) { PermRow(tr("Display over other apps"), tr("Needed for the floating button"), false, onRequestOverlay) }
                    if (prefs.audioEnabled && !audioOk) { PermRow(tr("Device audio"), tr("Microphone permission enables audio capture"), false, onRequestAudio) }
                    if (!notifOk) { PermRow(tr("Notifications"), tr("Recording status and quick actions"), false, onRequestNotifications) }
                }
            }
            if (!state.recording && android.os.Build.VERSION.SDK_INT >= 34 && prefs.singleAppCapture) {
                Notice(tr("Tip: choose “A single app” in the next system dialog to keep the floating button out of your clips."), IR.Warn, icon = true)
            }
        }
    }
}

internal fun formatClock(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

@Composable
private fun ToolCard(title: String, sub: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    IRCard(modifier.pressable(enabled = enabled, onClick = onClick)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, tint = if (enabled) IR.PrimaryText else IR.TextDim, modifier = Modifier.size(22.dp))
            Text(title, style = Type.Label, color = if (enabled) IR.Text else IR.TextDim)
            Text(sub, style = Type.Caption, color = IR.TextDim)
        }
    }
}

@Composable
private fun PermRow(title: String, subtitle: String, ok: Boolean, onGrant: () -> Unit) {
    SettingRow(title, subtitle) {
        if (ok) Icon(Icons.Rounded.CheckCircle, tr("Granted"), tint = IR.Rec, modifier = Modifier.size(24.dp))
        else IRButton(tr("Grant"), onGrant, Modifier.height(44.dp), BtnKind.Secondary)
    }
}

@Composable
internal fun Notice(text: String, tint: Color, icon: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(tint.copy(alpha = 0.10f)).border(1.dp, tint.copy(alpha = 0.25f), RoundedCornerShape(16.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Rounded.Info, null, tint = tint, modifier = Modifier.size(20.dp))
        Text(text, color = IR.TextSoft, style = Type.Body)
    }
}

@Composable
private fun Modifier.clickableNav(onClick: () -> Unit): Modifier = this.pressable(onClick = onClick)

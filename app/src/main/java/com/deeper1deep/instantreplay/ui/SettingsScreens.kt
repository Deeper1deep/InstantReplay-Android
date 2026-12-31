package com.deeper1deep.instantreplay.ui

import com.deeper1deep.instantreplay.i18n.tr

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.deeper1deep.instantreplay.BuildConfig
import com.deeper1deep.instantreplay.data.Compression
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.data.Quality
import com.deeper1deep.instantreplay.data.ReplayLibrary
import com.deeper1deep.instantreplay.update.UpdateInfo
import com.deeper1deep.instantreplay.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun <T> ChipRow(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { IRChip(label(it), selected == it) { onPick(it) } }
    }
}

@Composable
private fun <T> DropdownRow(title: String, subtitle: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingRow(title, subtitle, onClick = { open = true }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label(selected), color = IR.PrimaryText, style = Type.Label)
            Icon(Icons.Rounded.ExpandMore, null, tint = IR.PrimaryText)
            DropdownMenu(open, { open = false }, containerColor = IR.SurfaceHi) {
                options.forEach { o -> DropdownMenuItem(text = { Text(label(o)) }, onClick = { onPick(o); open = false }) }
            }
        }
    }
}

@Composable
private fun LabeledSlider(title: String, subtitle: String, valueLabel: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column(Modifier.padding(vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) { Text(title, style = Type.Label); Text(subtitle, color = IR.TextDim, style = Type.Caption) }
            Text(valueLabel, color = IR.PrimaryText, style = Type.Label)
        }
        IRSlider(value, onChange, range, Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}

@Composable
private fun PermStatus(ok: Boolean, onGrant: () -> Unit) {
    if (ok) Icon(Icons.Rounded.CheckCircle, tr("Granted"), tint = IR.Rec)
    else IRButton(tr("Grant"), onGrant, Modifier.height(44.dp), BtnKind.Secondary)
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onOpenStorage: () -> Unit, onOpenAbout: () -> Unit, onRequestAudio: () -> Unit, onRequestNotifications: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    var buffer by remember { mutableIntStateOf(p.bufferMinutes) }
    var quality by remember { mutableStateOf(p.quality) }
    var fps by remember { mutableIntStateOf(p.fps) }
    var comp by remember { mutableStateOf(p.compression) }
    var audio by remember { mutableStateOf(p.audioEnabled) }
    var maxMb by remember { mutableFloatStateOf(p.maxBufferMb.toFloat()) }
    var overlay by remember { mutableStateOf(p.overlayEnabled) }
    var alpha by remember { mutableFloatStateOf(p.overlayAlpha) }
    var light by remember { mutableStateOf(p.lightMode) }
    var single by remember { mutableStateOf(p.singleAppCapture) }
    var crop by remember { mutableStateOf(p.cropStatusBar) }
    var gallery by remember { mutableStateOf(p.copyToGallery) }
    var autoCrop by remember { mutableStateOf(p.autoCropBorders) }
    var keepOrig by remember { mutableStateOf(p.cropKeepOriginal) }
    var postRoll by remember { mutableStateOf(p.postRollSeconds) }
    var shake by remember { mutableStateOf(p.shakeToSave) }
    var shakeLevel by remember { mutableStateOf(p.shakeLevel) }
    var tagApp by remember { mutableStateOf(p.tagWithApp) }
    var usageOk by remember { mutableStateOf(com.deeper1deep.instantreplay.capture.AppTagger.hasAccess(ctx)) }
    androidx.compose.runtime.DisposableEffect(ctx) {
        val lc = (ctx as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) usageOk = com.deeper1deep.instantreplay.capture.AppTagger.hasAccess(ctx) }
        lc?.addObserver(obs)
        onDispose { lc?.removeObserver(obs) }
    }
    var language by remember { mutableStateOf(p.language) }
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    @Suppress("UNUSED_VARIABLE") val t = tick
    val overlayOk = Settings.canDrawOverlays(ctx)
    val audioOk = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val notifOk = android.os.Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    var sheet by remember { mutableStateOf(false) }
    var storageBytes by remember { mutableStateOf(0L) }
    val lib = remember { ReplayLibrary(ctx) }
    LaunchedEffect(Unit) { storageBytes = withContext(Dispatchers.IO) { lib.totalBytes() } }

    Page(tr("Settings")) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text(tr("Changes apply the next time recording starts."), color = IR.TextDim, style = Type.Caption, modifier = Modifier.padding(start = 4.dp))

            SettingsGroup(tr("Buffer")) {
                Text(tr("Keep the last"), style = Type.Label, modifier = Modifier.padding(top = 12.dp))
                Text(tr("Older footage is deleted automatically"), color = IR.TextDim, style = Type.Caption, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
                ChipRow(Prefs.BUFFER_CHOICES, buffer, { tr("%s min", it) }) { buffer = it; p.bufferMinutes = it }
                Divider()
                LabeledSlider(tr("Max buffer storage"), tr("Recording stops safely if the phone runs low on space"), "${(maxMb / 100).toInt() / 10f} GB", maxMb, 300f..6000f) {
                    maxMb = (it / 100).toInt() * 100f; p.maxBufferMb = maxMb.toInt()
                }
            }

            SettingsGroup(tr("Video & audio")) {
                SettingRow(tr("Quality"), tr("Resolution, frame rate, compression"), onClick = { sheet = true }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("%s · %s fps · %s", tr(quality.label), fps, tr(comp.label)), color = IR.PrimaryText, style = Type.Caption)
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = IR.TextDim)
                    }
                }
                Divider()
                ToggleRow(tr("Record device audio"), tr("Some apps block audio capture and will record silently"), audio) { audio = it; p.audioEnabled = it }
            }

            SettingsGroup(tr("Floating control")) {
                ToggleRow(tr("Show floating button"), tr("Save clips from any app"), overlay) { overlay = it; p.overlayEnabled = it; if (it) p.overlayVisible = true }
                Divider()
                ToggleRow(tr("Record a single app"), tr("Android 14+. Pick “A single app” in the system dialog and the button stays out of your clips"), single) { single = it; p.singleAppCapture = it }
                Divider()
                ToggleRow(tr("Crop status bar (full screen only)"), tr("Removes the top bar from clips when recording the whole screen"), crop) { crop = it; p.cropStatusBar = it }
                Divider()
                LabeledSlider(tr("Opacity"), tr("How visible the button is"), "${(alpha * 100).toInt()}%", alpha, 0.3f..1f) { alpha = it; p.overlayAlpha = it }
            }

            SettingsGroup(tr("Auto Crop Black Borders")) {
                ToggleRow(tr("Auto Crop Black Borders"), tr("Detects and trims the black areas around the video automatically"), autoCrop) { autoCrop = it; p.autoCropBorders = it }
                if (autoCrop) {
                    Divider()
                    ToggleRow(tr("Keep the original video"), tr("The cropped version is saved as a new clip. Turn off to replace the original once the result is checked."), keepOrig) { keepOrig = it; p.cropKeepOriginal = it }
                    Text(tr("Quick saves are checked automatically. Open a clip and tap “Crop black borders” to preview the result first."), color = IR.TextDim, style = Type.Caption, modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
                }
            }

            SettingsGroup(tr("Smart save")) {
                Text(tr("Keep recording after you save"), style = Type.Label, modifier = Modifier.padding(top = 12.dp))
                Text(tr("Adds the next seconds to the clip, so a late tap still gets the whole moment"), color = IR.TextDim, style = Type.Caption, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
                ChipRow(Prefs.POST_ROLL_CHOICES, postRoll, { if (it == 0) tr("Off") else tr("+%s s", it) }) { postRoll = it; p.postRollSeconds = it }
                Divider()
                ToggleRow(tr("Shake to save"), tr("Shake the phone twice to save the last 30 seconds"), shake) { shake = it; p.shakeToSave = it }
                if (shake) {
                    Text(tr("Shake sensitivity"), style = Type.Label, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
                    ChipRow(listOf(0, 1, 2), shakeLevel, { tr(when (it) { 0 -> "Low"; 2 -> "High"; else -> "Medium" }) }) { shakeLevel = it; p.shakeLevel = it }
                    Spacer(Modifier.height(10.dp))
                }
                Divider()
                ToggleRow(tr("Tag clips with the app name"), tr("Needs Usage Access. Adds the app (or game) that was on screen as a tag"), tagApp) {
                    tagApp = it; p.tagWithApp = it
                    if (it && !usageOk) ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                if (tagApp) {
                    Divider()
                    SettingRow(tr("Usage Access"), tr("Lets the app see which app was in front")) {
                        PermStatus(usageOk) { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }

            SettingsGroup(tr("Permissions")) {
                SettingRow(tr("Display over other apps"), tr("Needed for the floating button")) {
                    PermStatus(overlayOk) { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
                }
                Divider()
                SettingRow(tr("Device audio"), tr("Microphone permission enables audio capture")) { PermStatus(audioOk, onRequestAudio) }
                Divider()
                SettingRow(tr("Notifications"), tr("Recording status and quick actions")) { PermStatus(notifOk, onRequestNotifications) }
                Divider()
                SettingRow(tr("Notification settings"), tr("Choose how saved-replay alerts behave"), onClick = {
                    ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = IR.TextDim) }
            }

            SettingsGroup(tr("Language")) {
                Text(tr("App language"), style = Type.Label, modifier = Modifier.padding(top = 12.dp, bottom = 10.dp))
                ChipRow(listOf(com.deeper1deep.instantreplay.i18n.Lang.EN, com.deeper1deep.instantreplay.i18n.Lang.AR), language,
                    { if (it == com.deeper1deep.instantreplay.i18n.Lang.AR) "العربية" else tr("English") }) {
                    if (it != language) {
                        language = it; p.language = it; com.deeper1deep.instantreplay.i18n.Lang.current = it
                        (ctx as? android.app.Activity)?.recreate()
                    }
                }
            }

            SettingsGroup(tr("App")) {
                ToggleRow(tr("Also save to Gallery"), tr("Quick-saved replays are copied to Movies/Instant Replay"), gallery) { gallery = it; p.copyToGallery = it }
                Divider()
                SettingRow(tr("Storage"), tr("See what’s using space and clear clips"), onClick = onOpenStorage) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Formatter.formatShortFileSize(ctx, storageBytes), color = IR.TextDim, style = Type.Caption)
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = IR.TextDim)
                    }
                }
                Divider()
                SettingRow(tr("About & updates"), tr("Check for a new version"), onClick = onOpenAbout) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("v${BuildConfig.VERSION_NAME}", color = IR.TextDim, style = Type.Caption)
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = IR.TextDim)
                    }
                }
            }
        }
    }

    if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false }, containerColor = IR.SurfaceHi, contentColor = IR.Text) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text(tr("Quality"), style = Type.Title.copy(fontSize = 20.sp))
            Text(tr("Resolution"), style = Type.Label, modifier = Modifier.padding(top = 16.dp, bottom = 10.dp))
            ChipRow(Quality.entries, quality, { tr(it.label) }) { quality = it; p.quality = it }
            Text(tr("Frame rate"), style = Type.Label)
            Text(tr("60 fps depends on the device and the source"), color = IR.TextDim, style = Type.Caption, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
            ChipRow(Prefs.FPS_CHOICES, fps, { tr("%s fps", it) }) { fps = it; p.fps = it }
            Text(tr("Compression"), style = Type.Label, modifier = Modifier.padding(bottom = 10.dp))
            ChipRow(Compression.entries, comp, { tr(it.label) }) { comp = it; p.compression = it }
            ToggleRow(tr("Light mode"), "720p, max 30 fps. Gentler on mid-range phones", light) { light = it; p.lightMode = it }
        }
    }
}

@Composable
fun StorageScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val lib = remember { ReplayLibrary(ctx) }
    var saved by remember { mutableStateOf(0L) }
    var buffer by remember { mutableStateOf(0L) }
    var free by remember { mutableStateOf(0L) }
    var confirm by remember { mutableStateOf(false) }
    var clipCount by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    fun refresh() {
        saved = lib.totalBytes(); buffer = lib.bufferDir.listFiles()?.sumOf { it.length() } ?: 0L; free = ctx.filesDir.usableSpace
        clipCount = lib.dir.listFiles { f -> f.isFile && f.extension == "mp4" }?.size ?: 0
    }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { refresh() } }

    Page(tr("Storage"), onBack) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(tr("Saved replays"), Formatter.formatFileSize(ctx, saved), Modifier.fillMaxWidth())
            StatCard(tr("Temporary buffer"), Formatter.formatFileSize(ctx, buffer), Modifier.fillMaxWidth(), IR.PrimaryText)
            StatCard(tr("Free on device"), Formatter.formatFileSize(ctx, free), Modifier.fillMaxWidth(), IR.Rec)
            Text(tr("Recording stops safely when free space drops below 300 MB."), color = IR.TextDim, style = Type.Body)
            IRButton(tr("Delete all saved replays"), { confirm = true }, Modifier.fillMaxWidth(), BtnKind.Danger)
        }
    }
    if (confirm) AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = { confirm = false }, title = { Text(tr("Delete all replays?")) },
        text = { Text("$clipCount · ${Formatter.formatFileSize(ctx, saved)}\n" + tr("This can’t be undone.")) },
        confirmButton = { TextButton({
            confirm = false
            scope.launch { withContext(Dispatchers.IO) { lib.deleteAll() }; withContext(Dispatchers.IO) { refresh() } }
        }) { Text(tr("Delete"), color = IR.Danger) } },
        dismissButton = { TextButton({ confirm = false }) { Text(tr("Cancel")) } },
    )
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val updater = remember { Updater(ctx) }
    var status by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }

    Page(tr("About"), onBack) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(tr("Version"), "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", Modifier.fillMaxWidth())
            IRButton(if (busy && info == null) tr("Checking…") else tr("Check for updates"), {
                busy = true; status = ""; info = null
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { updater.check() } }
                        .onSuccess { info = it; status = if (it == null) tr("You’re up to date.") else "" }
                        .onFailure { status = tr("Update check failed: %s", it.message) }
                    busy = false
                }
            }, Modifier.fillMaxWidth(), BtnKind.Primary, enabled = !busy)
            info?.let { u ->
                IRCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("Version %s available", u.versionName), style = Type.Heading)
                        Text(Formatter.formatFileSize(ctx, u.apkSize), color = IR.TextDim, style = Type.Body)
                        Text(u.notes, color = IR.TextSoft, style = Type.Body)
                        if (busy && progress > 0f) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), color = IR.Primary, trackColor = IR.SurfaceHi)
                        IRButton(tr("Download and install"), {
                            busy = true; status = tr("Downloading…")
                            scope.launch {
                                runCatching { withContext(Dispatchers.IO) { updater.install(updater.downloadAndVerify(u) { progress = it }) } }
                                    .onSuccess { status = tr("Verified. Confirm installation in the system dialog.") }
                                    .onFailure { status = tr("Update failed: %s", it.message) }
                                busy = false
                            }
                        }, Modifier.fillMaxWidth(), BtnKind.Live, enabled = !busy)
                    }
                }
            }
            if (status.isNotEmpty()) Text(status, color = IR.Warn, style = Type.Body)
            var logMsg by remember { mutableStateOf("") }
            IRCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(tr("Diagnostics"), style = Type.Heading)
                    Text(tr("If something goes wrong, export the log and send it to the developer. It contains app events and device model only — no video or personal content."), color = IR.TextDim, style = Type.Body)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        IRButton(tr("Export logs"), {
                            scope.launch {
                                val f = withContext(Dispatchers.IO) { com.deeper1deep.instantreplay.util.AppLog.buildExport(ctx, Prefs(ctx).summary()) }
                                if (f == null) logMsg = tr("Could not create the log file.") else runCatching {
                                    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                                    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    ctx.startActivity(Intent.createChooser(i, tr("Export logs")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }.onFailure { logMsg = tr("Could not share the log file.") }
                            }
                        }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary)
                        IRButton(tr("Clear logs"), { com.deeper1deep.instantreplay.util.AppLog.clear(); logMsg = tr("Logs cleared.") }, Modifier.weight(1f).height(48.dp), BtnKind.Ghost)
                    }
                    if (logMsg.isNotEmpty()) Text(logMsg, color = IR.TextDim, style = Type.Caption)
                }
            }
            IRCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(tr("Instant Replay"), style = Type.Heading)
                    Text("© 2026 Deeper. All rights reserved.", color = IR.TextDim, style = Type.Body)
                    IRButton(tr("Contact the developer"), {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/llil7y")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }, Modifier.fillMaxWidth().height(48.dp), BtnKind.Secondary, icon = Icons.AutoMirrored.Rounded.Send)
                }
            }
            Text(tr("Updates come from this project’s public releases, are checked by SHA-256 and signing certificate, and install through the official Android installer. Your replays and settings are kept."), color = IR.TextDim, style = Type.Caption)
        }
    }
}

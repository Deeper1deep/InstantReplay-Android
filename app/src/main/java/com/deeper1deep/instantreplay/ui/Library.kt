package com.deeper1deep.instantreplay.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.text.format.Formatter
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.data.ReplayLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

enum class SortBy(val label: String) { Newest("Newest"), Largest("Largest"), Longest("Longest") }

internal fun friendlyWhen(ms: Long): String {
    val now = java.util.Calendar.getInstance()
    val t = java.util.Calendar.getInstance().apply { timeInMillis = ms }
    val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(Date(ms))
    val sameDay = now.get(java.util.Calendar.YEAR) == t.get(java.util.Calendar.YEAR) && now.get(java.util.Calendar.DAY_OF_YEAR) == t.get(java.util.Calendar.DAY_OF_YEAR)
    now.add(java.util.Calendar.DAY_OF_YEAR, -1)
    val yest = now.get(java.util.Calendar.YEAR) == t.get(java.util.Calendar.YEAR) && now.get(java.util.Calendar.DAY_OF_YEAR) == t.get(java.util.Calendar.DAY_OF_YEAR)
    return when {
        sameDay -> "Today $time"
        yest -> "Yesterday $time"
        else -> java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(Date(ms))
    }
}

internal fun fmtDur(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

private object ThumbCache {
    val cache = object : LruCache<String, Bitmap>(48) {}
}

@Composable
private fun rememberThumb(item: ReplayItem): Bitmap? {
    val key = item.file.absolutePath + item.file.lastModified()
    var bmp by remember(key) { mutableStateOf(ThumbCache.cache.get(key)) }
    LaunchedEffect(key) {
        if (bmp == null) {
            bmp = withContext(Dispatchers.IO) {
                runCatching {
                    val r = MediaMetadataRetriever()
                    try { r.setDataSource(item.file.absolutePath); r.getFrameAtTime(0)?.also { ThumbCache.cache.put(key, it) } } finally { r.release() }
                }.getOrNull()
            }
        }
    }
    return bmp
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipTile(
    item: ReplayItem, modifier: Modifier = Modifier, selected: Boolean = false,
    onLongClick: (() -> Unit)? = null, compact: Boolean = false, onClick: () -> Unit,
) {
    val ctx = LocalContext.current
    val thumb = rememberThumb(item)
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier.clip(shape).background(IR.Surface)
            .border(if (selected) 2.dp else 1.dp, if (selected) IR.Primary else IR.OutlineSoft, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics { this.selected = selected; contentDescription = "${item.file.nameWithoutExtension}, ${fmtDur(item.durationMs)}" },
    ) {
        Box(Modifier.fillMaxWidth().height(if (compact) 80.dp else 96.dp).background(IR.SurfaceHi)) {
            if (thumb != null) Image(thumb.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.align(Alignment.Center).size(36.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(0x24FFFFFF)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(20.dp))
            }
            Text(fmtDur(item.durationMs), color = androidx.compose.ui.graphics.Color.White, style = Type.Caption.copy(fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp)),
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(androidx.compose.ui.graphics.Color(0xA6000000)).padding(horizontal = 6.dp, vertical = 2.dp))
            if (selected) Box(Modifier.align(Alignment.TopStart).padding(8.dp).size(24.dp).clip(CircleShape).background(IR.Primary), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(16.dp))
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(item.file.nameWithoutExtension, style = Type.Label.copy(fontSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp)), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${Formatter.formatShortFileSize(ctx, item.sizeBytes)} · ${friendlyWhen(item.savedAtMs)}",
                color = IR.TextDim, style = Type.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun SkeletonTile() {
    Column(Modifier.clip(RoundedCornerShape(20.dp)).background(IR.Surface).border(1.dp, IR.OutlineSoft, RoundedCornerShape(20.dp))) {
        Box(Modifier.fillMaxWidth().height(96.dp).background(IR.SurfaceHi))
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.fillMaxWidth(0.7f).height(12.dp).clip(RoundedCornerShape(4.dp)).background(IR.SurfaceHi))
            Box(Modifier.fillMaxWidth(0.5f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(IR.SurfaceHi))
        }
    }
}

internal fun shareFiles(ctx: Context, items: List<ReplayItem>) {
    val uris = items.map { FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", it.file) }
    val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    i.type = "video/mp4"
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Share replay").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
fun LibraryScreen(onPlay: (ReplayItem) -> Unit) {
    val ctx = LocalContext.current
    val lib = remember { ReplayLibrary(ctx) }
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<ReplayItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var sort by remember { mutableStateOf(SortBy.Newest) }
    var selection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<ReplayItem?>(null) }
    var deleting by remember { mutableStateOf(false) }

    fun reload() = scope.launch {
        loading = true; error = null
        runCatching { withContext(Dispatchers.IO) { lib.list() } }
            .onSuccess { items = it }.onFailure { error = it.message ?: "Could not read your recordings" }
        loading = false
    }
    LaunchedEffect(Unit) { reload() }

    val sorted = remember(items, sort) {
        when (sort) {
            SortBy.Newest -> items.sortedByDescending { it.savedAtMs }
            SortBy.Largest -> items.sortedByDescending { it.sizeBytes }
            SortBy.Longest -> items.sortedByDescending { it.durationMs }
        }
    }
    val chosen = sorted.filter { it.file.name in selection }

    fun toggle(it: ReplayItem) {
        selection = if (it.file.name in selection) selection - it.file.name else selection + it.file.name
        if (selection.isEmpty()) selecting = false
    }

    Page(if (selecting) "${selection.size} selected" else "Recordings", actions = {
        if (selecting) IconButton({ selecting = false; selection = emptySet() }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Close, "Cancel selection") }
        else if (items.isNotEmpty()) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            IconButton({ selecting = true }, Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, IR.Outline, RoundedCornerShape(12.dp))) { Icon(Icons.Rounded.Checklist, "Select clips", modifier = Modifier.size(20.dp)) }
        }
    }) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortBy.entries.forEach { s -> IRChip(s.label, sort == s) { sort = s } }
            }
            Box(Modifier.weight(1f)) {
                when {
                    loading -> LazyVerticalGrid(GridCells.Adaptive(160.dp), contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(6) { SkeletonTile() }
                    }
                    error != null -> Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Couldn’t load recordings", style = Type.Heading)
                        Text(error ?: "", color = IR.TextDim, style = Type.Body, modifier = Modifier.padding(vertical = 8.dp))
                        IRButton("Try again", { reload() }, kind = BtnKind.Secondary)
                    }
                    sorted.isEmpty() -> Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(72.dp).clip(RoundedCornerShape(24.dp)).background(IR.Surface), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.VideoLibrary, null, tint = IR.TextDim, modifier = Modifier.size(32.dp))
                        }
                        Text("No replays yet", style = Type.Heading, modifier = Modifier.padding(top = 16.dp))
                        Text("Start recording, then tap Save replay or use the floating button. Your clips appear here.", color = IR.TextDim, style = Type.Body, modifier = Modifier.padding(top = 6.dp))
                    }
                    else -> LazyVerticalGrid(GridCells.Adaptive(160.dp), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = if (selecting) 96.dp else 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(sorted, key = { it.file.name }) { it0 ->
                            ClipTile(it0, selected = it0.file.name in selection,
                                onLongClick = { selecting = true; toggle(it0) },
                                onClick = { if (selecting) toggle(it0) else onPlay(it0) })
                        }
                    }
                }
                if (selecting && chosen.isNotEmpty()) Row(
                    Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp)).background(IR.SurfaceHi).border(1.dp, Color(0xFF2A2F45), RoundedCornerShape(22.dp)).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IRButton("Share", { shareFiles(ctx, chosen) }, Modifier.weight(1f), BtnKind.Ghost)
                    if (chosen.size == 1) IRButton("Rename", { renaming = chosen[0] }, Modifier.weight(1f), BtnKind.Ghost)
                    IRButton("Delete · ${chosen.size}", { deleting = true }, Modifier.weight(1f), BtnKind.Danger)
                }
            }
        }
    }

    renaming?.let { item ->
        var name by remember(item.file.name) { mutableStateOf(item.file.nameWithoutExtension) }
        var failed by remember { mutableStateOf(false) }
        AlertDialog(
            containerColor = IR.SurfaceHi, onDismissRequest = { renaming = null }, title = { Text("Rename replay") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it; failed = false }, singleLine = true, isError = failed)
                    if (failed) Text("That name is empty or already used.", color = IR.Danger, style = Type.Caption, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = { TextButton({ if (lib.rename(item, name) != null) { renaming = null; selecting = false; selection = emptySet(); reload() } else failed = true }) { Text("Rename") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
    if (deleting) AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = { deleting = false },
        title = { Text(if (chosen.size == 1) "Delete this replay?" else "Delete ${chosen.size} replays?") },
        text = { Text("This can’t be undone.") },
        confirmButton = { TextButton({ chosen.forEach { lib.delete(it) }; deleting = false; selecting = false; selection = emptySet(); reload() }) { Text("Delete", color = IR.Danger) } },
        dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } },
    )
}

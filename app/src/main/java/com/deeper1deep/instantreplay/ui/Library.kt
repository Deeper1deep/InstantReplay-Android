package com.deeper1deep.instantreplay.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.text.format.Formatter
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.unit.sp
import com.deeper1deep.instantreplay.data.ClipMeta
import com.deeper1deep.instantreplay.data.ClipMetaStore
import com.deeper1deep.instantreplay.data.ClipQuery
import com.deeper1deep.instantreplay.data.ClipSearch
import com.deeper1deep.instantreplay.data.LibSort
import com.deeper1deep.instantreplay.data.SUGGESTED_TAGS
import com.deeper1deep.instantreplay.data.normalizeTag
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
    onLongClick: (() -> Unit)? = null, compact: Boolean = false, meta: ClipMeta = ClipMeta(), onClick: () -> Unit,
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
            if (!compact && meta.tags.isNotEmpty()) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                meta.tags.take(2).forEach { t -> TagPill(t) }
                if (meta.tags.size > 2) TagPill("+${meta.tags.size - 2}")
            }
            if (!compact && meta.note.isNotBlank()) Text(meta.note, color = IR.TextSoft, style = Type.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
internal fun TagPill(t: String, onClick: (() -> Unit)? = null) {
    Text(t, color = IR.PrimaryText, style = Type.Caption.copy(fontSize = 11.sp), maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(IR.Primary.copy(alpha = 0.16f))
            .then(if (onClick != null) Modifier.pressable(onClick = onClick) else Modifier).padding(horizontal = 7.dp, vertical = 3.dp))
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(onPlay: (ReplayItem) -> Unit, onEdit: (ReplayItem) -> Unit) {
    val ctx = LocalContext.current
    val lib = remember { ReplayLibrary(ctx) }
    val metaStore = remember { ClipMetaStore.of(ctx) }
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<ReplayItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf(ClipQuery()) }
    var metaTick by remember { mutableIntStateOf(0) }
    var selection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<ReplayItem?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<ReplayItem?>(null) }
    var batchTag by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }

    fun reload() = scope.launch {
        loading = true; error = null
        runCatching { withContext(Dispatchers.IO) { lib.list() } }
            .onSuccess { items = it }.onFailure { error = it.message ?: "Could not read your recordings" }
        loading = false
    }
    LaunchedEffect(Unit) { reload() }

    @Suppress("UNUSED_VARIABLE") val tickRead = metaTick
    val sorted = remember(items, query, metaTick) { ClipSearch.apply(items, { metaStore.get(it.file.name) }, query) }
    val tags = remember(items, metaTick) { metaStore.allTags() }
    val chosen = sorted.filter { it.file.name in selection }
    val filtering = query.text.isNotBlank() || query.tag != null || query.days != null

    fun toggle(it: ReplayItem) {
        selection = if (it.file.name in selection) selection - it.file.name else selection + it.file.name
        if (selection.isEmpty()) selecting = false
    }
    fun endSelect() { selecting = false; selection = emptySet() }

    Page(if (selecting) "${selection.size} selected" else "Recordings", actions = {
        if (selecting) IconButton({ endSelect() }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Close, "Cancel selection") }
        else if (items.isNotEmpty()) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            IconButton({ selecting = true }, Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, IR.Outline, RoundedCornerShape(12.dp))) { Icon(Icons.Rounded.Checklist, "Select clips", modifier = Modifier.size(20.dp)) }
        }
    }) {
        Column(Modifier.fillMaxSize()) {
            if (items.isNotEmpty()) {
                OutlinedTextField(
                    query.text, { query = query.copy(text = it) }, singleLine = true,
                    placeholder = { Text("Search name, tag, note, date or duration", color = IR.TextDim, style = Type.Body) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, tint = IR.TextDim) },
                    trailingIcon = { if (query.text.isNotEmpty()) IconButton({ query = query.copy(text = "") }) { Icon(Icons.Rounded.Close, "Clear search") } },
                    shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                )
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        IRChip("Sort: ${query.sort.label} ▾", true) { sortMenu = true }
                        DropdownMenu(sortMenu, { sortMenu = false }, containerColor = IR.SurfaceHi) {
                            LibSort.entries.forEach { s -> DropdownMenuItem(text = { Text(s.label) }, onClick = { query = query.copy(sort = s); sortMenu = false }) }
                        }
                    }
                    listOf<Pair<String, Int?>>("Any date" to null, "Today" to 1, "7 days" to 7, "30 days" to 30).forEach { (t, d) ->
                        IRChip(t, query.days == d) { query = query.copy(days = d) }
                    }
                }
                if (tags.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IRChip("All tags", query.tag == null) { query = query.copy(tag = null) }
                    tags.forEach { (t, n) -> IRChip("$t · $n", query.tag.equals(t, true)) { query = query.copy(tag = if (query.tag.equals(t, true)) null else t) } }
                }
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
                    items.isEmpty() -> Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(72.dp).clip(RoundedCornerShape(24.dp)).background(IR.Surface), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.VideoLibrary, null, tint = IR.TextDim, modifier = Modifier.size(32.dp))
                        }
                        Text("No replays yet", style = Type.Heading, modifier = Modifier.padding(top = 16.dp))
                        Text("Start recording, then tap Save replay or use the floating button. Your clips appear here.", color = IR.TextDim, style = Type.Body, modifier = Modifier.padding(top = 6.dp))
                    }
                    sorted.isEmpty() -> Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No clips match", style = Type.Heading)
                        Text("Try a different search or clear the filters.", color = IR.TextDim, style = Type.Body, modifier = Modifier.padding(vertical = 8.dp))
                        if (filtering) IRButton("Clear filters", { query = ClipQuery(sort = query.sort) }, kind = BtnKind.Secondary)
                    }
                    else -> LazyVerticalGrid(GridCells.Adaptive(160.dp), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = if (selecting) 96.dp else 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(sorted, key = { it.file.name }) { it0 ->
                            ClipTile(it0, selected = it0.file.name in selection, meta = metaStore.get(it0.file.name),
                                onLongClick = { selecting = true; toggle(it0) },
                                onClick = { if (selecting) toggle(it0) else onPlay(it0) })
                        }
                    }
                }
                if (selecting && chosen.isNotEmpty()) Row(
                    Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp)).background(IR.SurfaceHi).border(1.dp, Color(0xFF2A2F45), RoundedCornerShape(22.dp))
                        .horizontalScroll(rememberScrollState()).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IRButton("Share", { shareFiles(ctx, chosen) }, kind = BtnKind.Ghost)
                    if (chosen.size == 1) {
                        IRButton("Details", { details = chosen[0] }, kind = BtnKind.Ghost)
                        IRButton("Edit", { onEdit(chosen[0]) }, kind = BtnKind.Ghost)
                        IRButton("Rename", { renaming = chosen[0] }, kind = BtnKind.Ghost)
                    } else IRButton("Tag", { batchTag = true }, kind = BtnKind.Ghost)
                    IRButton("Delete · ${chosen.size}", { deleting = true }, kind = BtnKind.Danger)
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
            confirmButton = { TextButton({ if (lib.rename(item, name) != null) { renaming = null; endSelect(); reload() } else failed = true }) { Text("Rename") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
    if (deleting) AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = { deleting = false },
        title = { Text(if (chosen.size == 1) "Delete this replay?" else "Delete ${chosen.size} replays?") },
        text = { Text("This can’t be undone.") },
        confirmButton = { TextButton({ chosen.forEach { lib.delete(it) }; deleting = false; endSelect(); metaTick++; reload() }) { Text("Delete", color = IR.Danger) } },
        dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } },
    )
    details?.let { item ->
        DetailsDialog(item, metaStore.get(item.file.name), tags.map { it.first },
            onDismiss = { details = null },
            onSave = { m -> metaStore.set(item.file.name, m); metaTick++; details = null })
    }
    if (batchTag) TagBatchDialog(tags.map { it.first }, chosen.size, onDismiss = { batchTag = false },
        onApply = { t -> metaStore.addTag(chosen.map { it.file.name }, t); metaTick++; batchTag = false; endSelect() })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailsDialog(item: ReplayItem, initial: ClipMeta, known: List<String>, onDismiss: () -> Unit, onSave: (ClipMeta) -> Unit) {
    var tags by remember(item.file.name) { mutableStateOf(initial.tags) }
    var note by remember(item.file.name) { mutableStateOf(initial.note) }
    var draft by remember { mutableStateOf("") }
    fun add(t: String) { val n = normalizeTag(t); if (n.isNotEmpty() && tags.none { it.equals(n, true) }) tags = tags + n; draft = "" }
    AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = onDismiss, title = { Text(item.file.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Tags", style = Type.Label)
                if (tags.isEmpty()) Text("No tags yet", color = IR.TextDim, style = Type.Caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { t -> TagPill("$t  ✕") { tags = tags - t } }
                }
                OutlinedTextField(draft, { draft = it }, singleLine = true, label = { Text("New tag") }, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { TextButton({ add(draft) }, enabled = draft.isNotBlank()) { Text("Add") } })
                Text("Quick tags", color = IR.TextDim, style = Type.Caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (SUGGESTED_TAGS + known).distinctBy { it.lowercase() }.filter { s -> tags.none { it.equals(s, true) } }.forEach { s -> TagPill("+ $s") { add(s) } }
                }
                OutlinedTextField(note, { note = it }, label = { Text("Note") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton({ onSave(ClipMeta(if (draft.isNotBlank()) tags + normalizeTag(draft) else tags, note)) }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagBatchDialog(known: List<String>, count: Int, onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = onDismiss, title = { Text("Tag $count clips") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(draft, { draft = it }, singleLine = true, label = { Text("Tag") }, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (SUGGESTED_TAGS + known).distinctBy { it.lowercase() }.forEach { s -> TagPill(s) { draft = s } }
                }
            }
        },
        confirmButton = { TextButton({ onApply(draft) }, enabled = normalizeTag(draft).isNotEmpty()) { Text("Apply") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

package com.deeper1deep.instantreplay

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import com.deeper1deep.instantreplay.capture.ProjectionRequestActivity
import com.deeper1deep.instantreplay.capture.RecorderService
import com.deeper1deep.instantreplay.data.RecorderState
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.ui.AboutScreen
import com.deeper1deep.instantreplay.ui.BottomBar
import com.deeper1deep.instantreplay.ui.HomeScreen
import com.deeper1deep.instantreplay.ui.IR
import com.deeper1deep.instantreplay.ui.IRTheme
import com.deeper1deep.instantreplay.ui.LibraryScreen
import com.deeper1deep.instantreplay.ui.PlayerScreen
import com.deeper1deep.instantreplay.ui.SettingsScreen
import com.deeper1deep.instantreplay.ui.StorageScreen
import com.deeper1deep.instantreplay.ui.Tab
import com.deeper1deep.instantreplay.ui.TimelineScreen
import com.deeper1deep.instantreplay.ui.EditorScreen
import com.deeper1deep.instantreplay.ui.rememberReduceMotion

sealed interface Route {
    data object Home : Route
    data object Library : Route
    data object Settings : Route
    data object Storage : Route
    data object About : Route
    data object Timeline : Route
    data class Editor(val item: ReplayItem) : Route
    data class Player(val item: ReplayItem) : Route
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(com.deeper1deep.instantreplay.i18n.Lang.wrap(newBase)) }

    companion object {
        const val EXTRA_OPEN = "open"
        const val OPEN_TIMELINE = "timeline"
        /** Set by the overlay (or a new intent) to ask the UI to jump to a screen. */
        val pendingOpen = mutableStateOf<String?>(null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingOpen.value = intent.getStringExtra(EXTRA_OPEN)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) pendingOpen.value = intent?.getStringExtra(EXTRA_OPEN)
        val bar = IR.Bg.toArgb()
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(bar), navigationBarStyle = SystemBarStyle.dark(bar))
        setContent { IRTheme { App() } }
    }
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
private fun App() {
    val ctx = LocalContext.current
    var route by remember { mutableStateOf<Route>(Route.Home) }
    var cameFrom by remember { mutableStateOf<Route>(Route.Library) }
    val state by RecorderState.state.collectAsState()
    val reduce = rememberReduceMotion()

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val audioPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun startRecording() {
        if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        ctx.startActivity(Intent(ctx, ProjectionRequestActivity::class.java))
    }
    fun play(i: ReplayItem, from: Route) { cameFrom = from; route = Route.Player(i) }
    fun edit(i: ReplayItem, from: Route) { cameFrom = from; route = Route.Editor(i) }

    val pending by MainActivity.pendingOpen
    LaunchedEffect(pending) {
        if (pending == MainActivity.OPEN_TIMELINE) route = Route.Timeline
        if (pending != null) MainActivity.pendingOpen.value = null
    }

    BackHandler(enabled = route != Route.Home) {
        route = when (route) {
            is Route.Player, is Route.Editor -> cameFrom
            Route.Storage, Route.About -> Route.Settings
            else -> Route.Home
        }
    }

    val tab: Tab? = when (route) {
        Route.Home, Route.Timeline -> Tab.Home
        Route.Library -> Tab.Recordings
        Route.Settings, Route.Storage, Route.About -> Tab.Settings
        is Route.Player, is Route.Editor -> null
    }

    Column(Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
            AnimatedContent(
                targetState = route,
                transitionSpec = {
                    if (reduce) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    else (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 24 }) togetherWith fadeOut(tween(120))
                },
                contentKey = { it::class },
                label = "route",
            ) { r ->
                when (r) {
                    Route.Home -> HomeScreen(
                        state = state, onStart = ::startRecording, onStop = { RecorderService.stop(ctx) },
                        onSave = { s, _ -> RecorderService.saveChoice(ctx, s) }, onNav = { route = it },
                        onPlay = { play(it, Route.Home) },
                        onRequestOverlay = { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) },
                        onRequestAudio = { audioPerm.launch(Manifest.permission.RECORD_AUDIO) },
                        onRequestNotifications = { if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    )
                    Route.Library -> LibraryScreen(onPlay = { play(it, Route.Library) }, onEdit = { edit(it, Route.Library) })
                    is Route.Player -> PlayerScreen(r.item, onBack = { route = cameFrom }, onEdit = { edit(it, Route.Library) })
                    Route.Timeline -> TimelineScreen(onBack = { route = Route.Home }, onOpenClip = { edit(it, Route.Library) }, onLibrary = { route = Route.Library })
                    is Route.Editor -> EditorScreen(r.item, onBack = { route = cameFrom }, onSaved = { route = Route.Library })
                    Route.Settings -> SettingsScreen(
                        onOpenStorage = { route = Route.Storage }, onOpenAbout = { route = Route.About },
                        onRequestAudio = { audioPerm.launch(Manifest.permission.RECORD_AUDIO) },
                        onRequestNotifications = { if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    )
                    Route.Storage -> StorageScreen(onBack = { route = Route.Settings })
                    Route.About -> AboutScreen(onBack = { route = Route.Settings })
                }
            }
        }
        if (tab != null) BottomBar(tab) {
            route = when (it) { Tab.Home -> Route.Home; Tab.Recordings -> Route.Library; Tab.Settings -> Route.Settings }
        }
    }
}

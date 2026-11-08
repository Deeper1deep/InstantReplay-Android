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
import com.deeper1deep.instantreplay.ui.rememberReduceMotion

sealed interface Route {
    data object Home : Route
    data object Library : Route
    data object Settings : Route
    data object Storage : Route
    data object About : Route
    data class Player(val item: ReplayItem) : Route
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

    BackHandler(enabled = route != Route.Home) {
        route = when (route) {
            is Route.Player -> cameFrom
            Route.Storage, Route.About -> Route.Settings
            else -> Route.Home
        }
    }

    val tab: Tab? = when (route) {
        Route.Home -> Tab.Home
        Route.Library -> Tab.Recordings
        Route.Settings, Route.Storage, Route.About -> Tab.Settings
        is Route.Player -> null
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
                        onSave = { RecorderService.save(ctx, it) }, onNav = { route = it },
                        onPlay = { play(it, Route.Home) },
                        onRequestOverlay = { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) },
                        onRequestAudio = { audioPerm.launch(Manifest.permission.RECORD_AUDIO) },
                        onRequestNotifications = { if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    )
                    Route.Library -> LibraryScreen(onPlay = { play(it, Route.Library) })
                    is Route.Player -> PlayerScreen(r.item, onBack = { route = cameFrom })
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

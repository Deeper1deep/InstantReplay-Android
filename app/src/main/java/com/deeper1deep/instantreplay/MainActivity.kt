package com.deeper1deep.instantreplay

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import com.deeper1deep.instantreplay.capture.ProjectionRequestActivity
import com.deeper1deep.instantreplay.capture.RecorderService
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.data.RecorderState
import com.deeper1deep.instantreplay.ui.AboutScreen
import com.deeper1deep.instantreplay.ui.HomeScreen
import com.deeper1deep.instantreplay.ui.IRTheme
import com.deeper1deep.instantreplay.ui.LibraryScreen
import com.deeper1deep.instantreplay.ui.PlayerScreen
import com.deeper1deep.instantreplay.ui.SettingsScreen
import com.deeper1deep.instantreplay.ui.StorageScreen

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
        setContent { IRTheme { App() } }
    }
}

@Composable
private fun App() {
    val ctx = LocalContext.current
    var route by remember { mutableStateOf<Route>(Route.Home) }
    val state by RecorderState.state.collectAsState()

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val audioPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun startRecording() {
        if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        ctx.startActivity(Intent(ctx, ProjectionRequestActivity::class.java))
    }

    BackHandler(enabled = route != Route.Home) {
        route = if (route is Route.Player) Route.Library else Route.Home
    }

    when (val r = route) {
        Route.Home -> HomeScreen(
            state = state,
            onStart = ::startRecording,
            onStop = { RecorderService.stop(ctx) },
            onSave = { RecorderService.save(ctx, it) },
            onNav = { route = it },
            onRequestOverlay = {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            },
            onRequestAudio = { audioPerm.launch(Manifest.permission.RECORD_AUDIO) },
        )
        Route.Library -> LibraryScreen(onBack = { route = Route.Home }, onPlay = { route = Route.Player(it) })
        is Route.Player -> PlayerScreen(r.item, onBack = { route = Route.Library })
        Route.Settings -> SettingsScreen(onBack = { route = Route.Home })
        Route.Storage -> StorageScreen(onBack = { route = Route.Home })
        Route.About -> AboutScreen(onBack = { route = Route.Home })
    }
}

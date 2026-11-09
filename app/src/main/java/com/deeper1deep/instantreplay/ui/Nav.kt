package com.deeper1deep.instantreplay.ui

import com.deeper1deep.instantreplay.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Rounded.Home),
    Recordings("Recordings", Icons.Rounded.VideoLibrary),
    Settings("Settings", Icons.Rounded.Settings),
}

@Composable
fun BottomBar(selected: Tab?, onSelect: (Tab) -> Unit) {
    Column(Modifier.fillMaxWidth().background(IR.Bg)) {
        Divider()
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().height(78.dp).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.entries.forEach { t ->
                val sel = t == selected
                Column(
                    Modifier.weight(1f).defaultMinHeight().clip(RoundedCornerShape(16.dp))
                        .clickable(role = Role.Tab) { onSelect(t) }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.width(56.dp).height(30.dp).clip(RoundedCornerShape(15.dp))
                            .background(if (sel) IR.Primary.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) { Icon(t.icon, null, tint = if (sel) IR.PrimaryText else IR.TextDim, modifier = Modifier.size(22.dp)) }
                    Text(tr(t.label), fontSize = 11.sp, fontFamily = Inter, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (sel) IR.PrimaryText else IR.TextDim, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
    }
}

private fun Modifier.defaultMinHeight() = this.height(64.dp)

@Composable
fun Page(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}, leading: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(IR.Bg).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = if (onBack == null) 20.dp else 8.dp, end = 12.dp, top = 8.dp, bottom = 4.dp).height(52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("Back"))
            }
            leading()
            Text(title, style = Type.Title, modifier = Modifier.weight(1f).padding(start = if (onBack == null) 0.dp else 4.dp).semantics { heading() }, maxLines = 1)
            actions()
        }
        content()
    }
}

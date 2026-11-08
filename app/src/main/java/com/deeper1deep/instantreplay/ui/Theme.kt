package com.deeper1deep.instantreplay.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

object IR {
    val Bg = Color(0xFF0B0D14)
    val Surface = Color(0xFF141826)
    val SurfaceHi = Color(0xFF1C2236)
    val Primary = Color(0xFF4F5BFF)
    val Violet = Color(0xFF8B5CF6)
    val Rec = Color(0xFF22E39A)
    val Warn = Color(0xFFF5A623)
    val Danger = Color(0xFFFF5470)
    val TextDim = Color(0xFF9AA3BF)
}

private val scheme = darkColorScheme(
    primary = IR.Primary, onPrimary = Color.White,
    secondary = IR.Violet, tertiary = IR.Rec,
    background = IR.Bg, onBackground = Color(0xFFEDEFFA),
    surface = IR.Surface, onSurface = Color(0xFFEDEFFA),
    surfaceVariant = IR.SurfaceHi, onSurfaceVariant = IR.TextDim,
    error = IR.Danger,
)

@Composable
fun IRTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme) {
    androidx.compose.material3.Surface(
        modifier = Modifier.fillMaxSize(),
        color = IR.Bg,
        contentColor = Color(0xFFEDEFFA),
        content = content,
    )
}

@Composable
fun StatCard(label: String, value: String, modifier: Modifier = Modifier, accent: Color = Color.White) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = IR.Surface),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(label, color = IR.TextDim, style = MaterialTheme.typography.labelMedium)
            Text(value, color = accent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
fun SectionTitle(text: String) = Text(
    text, color = IR.TextDim, style = MaterialTheme.typography.labelLarge,
    modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
)

@Composable
fun SettingRow(title: String, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f))
        trailing()
    }
}

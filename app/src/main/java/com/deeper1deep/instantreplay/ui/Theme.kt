package com.deeper1deep.instantreplay.ui

import com.deeper1deep.instantreplay.i18n.tr

import android.provider.Settings
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.material3.ProvideTextStyle
import com.deeper1deep.instantreplay.R

/** Color tokens. Semantic names; every screen reads from here only. */
object IR {
    val Bg = Color(0xFF07080D)
    val Surface = Color(0xFF0F111A)
    val SurfaceHi = Color(0xFF171A26)
    val Outline = Color(0xFF232738)
    val OutlineSoft = Color(0xFF1B1F2E)
    val Primary = Color(0xFF6C7BFF)
    val PrimaryText = Color(0xFF8F9BFF)
    val Violet = Color(0xFF8F6BFF)
    val Rec = Color(0xFF2BE4A0)
    val Warn = Color(0xFFF5B14C)
    val Danger = Color(0xFFFF6B86)
    val Text = Color(0xFFEEF0FA)
    val TextSoft = Color(0xFFB7BDD6)
    val TextDim = Color(0xFF8890AB)
}

/** Spacing, shape tokens. */
object Sp {
    val xs = 4.dp; val s = 8.dp; val m = 12.dp; val l = 16.dp; val xl = 20.dp; val xxl = 24.dp
}

object Shapes {
    val Chip = RoundedCornerShape(12.dp)
    val Button = RoundedCornerShape(16.dp)
    val HeroButton = RoundedCornerShape(18.dp)
    val Card = RoundedCornerShape(22.dp)
    val Hero = RoundedCornerShape(28.dp)
}

/** Inter (variable) bundled in res/font; weights resolved through font variations. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Inter = FontFamily(
    listOf(400, 500, 600, 700).map { w ->
        Font(R.font.inter, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    },
)

/** Type scale (matches the design board). */
object Type {
    val Display = TextStyle(fontFamily = Inter, fontSize = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.5).sp)
    val Title = TextStyle(fontFamily = Inter, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
    val Heading = TextStyle(fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    val Label = TextStyle(fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    val Body = TextStyle(fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.Normal)
    val Caption = TextStyle(fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.Normal)
}

private val scheme = darkColorScheme(
    primary = IR.Primary, onPrimary = Color.White,
    secondary = IR.Violet, tertiary = IR.Rec,
    background = IR.Bg, onBackground = IR.Text,
    surface = IR.Surface, onSurface = IR.Text,
    surfaceVariant = IR.SurfaceHi, onSurfaceVariant = IR.TextDim,
    error = IR.Danger, outline = IR.Outline,
)

@Composable
fun IRTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme) {
    Surface(modifier = Modifier.fillMaxSize(), color = IR.Bg, contentColor = IR.Text) {
        ProvideTextStyle(TextStyle(fontFamily = Inter), content)
    }
}

/** True when the user turned system animations off; decorative motion is skipped. */
@Composable
fun rememberReduceMotion(): Boolean {
    val ctx = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
            .getOrDefault(false)
    }
}

/** Click handling with a subtle press-scale; keeps button semantics for TalkBack. */
@Composable
fun Modifier.pressable(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val reduce = rememberReduceMotion()
    val s by animateFloatAsState(
        if (pressed && !reduce) 0.96f else 1f,
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium), label = "press",
    )
    return this.scale(s).clickable(interactionSource = src, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
}

enum class BtnKind { Primary, Live, Secondary, Danger, Ghost }

@Composable
fun IRButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    kind: BtnKind = BtnKind.Primary, enabled: Boolean = true, icon: ImageVector? = null,
    shape: androidx.compose.ui.graphics.Shape = Shapes.Button,
    iconOnly: Boolean = false, description: String? = null,
) {
    val (bg, fg, border) = when (kind) {
        BtnKind.Primary -> Triple(IR.Primary, Color.White, null)
        BtnKind.Live -> Triple(IR.Rec, Color(0xFF04130D), null)
        BtnKind.Secondary -> Triple(IR.Surface, IR.Text, IR.Outline)
        BtnKind.Danger -> Triple(IR.Danger.copy(alpha = 0.14f), IR.Danger, null)
        BtnKind.Ghost -> Triple(Color.Transparent, IR.Text, null)
    }
    Row(
        modifier
            .defaultMinSize(minHeight = 52.dp)
            .clip(shape)
            .background(if (enabled) bg else bg.copy(alpha = 0.4f))
            .then(if (border != null) Modifier.border(BorderStroke(1.dp, border), shape) else Modifier)
            .pressable(enabled, onClick)
            .semantics { if (description != null) contentDescription = description }
            .padding(horizontal = if (iconOnly) 0.dp else 20.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, description, tint = fg, modifier = Modifier.size(20.dp)); if (!iconOnly) androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp)) }
        if (!iconOnly) Text(text, color = fg, style = Type.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun IRChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(Shapes.Chip)
            .background(if (selected) IR.Primary else IR.Surface)
            .then(if (selected) Modifier else Modifier.border(1.dp, IR.Outline, Shapes.Chip))
            .pressable(onClick = onClick)
            .semantics { stateDescription = if (selected) tr("Selected") else tr("Not selected") }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (selected) Color.White else IR.TextSoft, style = Type.Body.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal))
    }
}

@Composable
fun IRCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.clip(Shapes.Card).background(IR.Surface).border(1.dp, IR.OutlineSoft, Shapes.Card),
        content = content,
    )
}

@Composable
fun StatCard(label: String, value: String, modifier: Modifier = Modifier, accent: Color = IR.Text) {
    IRCard(modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(label.uppercase(), color = IR.TextDim, style = Type.Caption.copy(fontSize = 11.sp, letterSpacing = 0.4.sp))
            Text(value, color = accent, style = Type.Heading.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold), modifier = Modifier.padding(top = 6.dp), maxLines = 1)
        }
    }
}

@Composable
fun SectionTitle(text: String) = Text(
    text.uppercase(), color = IR.TextDim, style = Type.Caption.copy(fontSize = 11.sp, letterSpacing = 0.6.sp),
    modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
)

/** Settings group: card holding rows separated by hairlines. */
@Composable
fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        SectionTitle(title)
        IRCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(horizontal = 16.dp), content = content) }
    }
}

@Composable
fun SettingRow(
    title: String, subtitle: String? = null, onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = Type.Label)
            if (subtitle != null) Text(subtitle, color = IR.TextDim, style = Type.Caption, modifier = Modifier.padding(top = 2.dp))
        }
        trailing()
    }
}

/** 48x28 pill switch with a 22 dp thumb, as drawn on the design board. */
@Composable
fun IRSwitch(checked: Boolean) {
    val reduce = rememberReduceMotion()
    val x by animateFloatAsState(if (checked) 1f else 0f, if (reduce) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(160), label = "sw")
    Box(
        Modifier.width(48.dp).height(28.dp).clip(RoundedCornerShape(14.dp)).background(if (checked) IR.Primary else IR.Outline),
    ) {
        Box(Modifier.offset(x = (3 + 20 * x).dp, y = 3.dp).size(22.dp).clip(CircleShape).background(if (checked) Color.White else IR.TextDim))
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingRow(title, subtitle, onClick = { onChange(!checked) }) {
        Box(Modifier.semantics { stateDescription = if (checked) "On" else tr("Off") }) { IRSwitch(checked) }
    }

/** 4 dp track, 16 dp white thumb (design board). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun IRSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier, onFinished: (() -> Unit)? = null) {
    Slider(
        value, onChange, modifier, valueRange = range, onValueChangeFinished = onFinished,
        thumb = { Box(Modifier.size(16.dp).clip(CircleShape).background(Color.White)) },
        track = { st ->
            SliderDefaults.Track(st, Modifier.height(4.dp), colors = SliderDefaults.colors(activeTrackColor = IR.Primary, inactiveTrackColor = IR.Outline),
                thumbTrackGapSize = 0.dp, trackInsideCornerSize = 0.dp, drawStopIndicator = null)
        },
    )
}

@Composable
fun RowScope.Hairline() = Unit

@Composable
fun Divider() = Box(Modifier.fillMaxWidth().height(1.dp).background(IR.OutlineSoft))

@Composable
fun StatusDot(color: Color, pulse: Boolean) {
    val reduce = rememberReduceMotion()
    val alpha = if (pulse && !reduce) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse")
        t.animateFloat(1f, 0.35f, androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(800), androidx.compose.animation.core.RepeatMode.Reverse), label = "a").value
    } else 1f
    Box(Modifier.size(10.dp).clip(CircleShape).background(color.copy(alpha = alpha)))
}

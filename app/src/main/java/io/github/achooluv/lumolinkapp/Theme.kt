package io.github.achooluv.lumolinkapp

import androidx.compose.foundation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role

// Keep the semantic colours and 115° gradient in sync with LumoLink/src/style.css.
@Immutable
class Palette(val light: Boolean, val lightFraction: Float = if (light) 1f else 0f) {
    private fun pick(dark: Long, day: Long) = lerp(Color(dark), Color(day), lightFraction)
    val bg = pick(0xff07080c, 0xfff1f4fa)
    val panel = pick(0xff11141c, 0xffffffff)
    val raised = pick(0xff181c27, 0xfff6f8fd)
    val text = pick(0xfff2f4f9, 0xff161b29)
    val muted = pick(0xffa6adbd, 0xff515c72)
    val hint = pick(0xff6c7386, 0xff8791a6)
    val cyan = pick(0xff6ee7f9, 0xff0891b2)
    val accent = pick(0xff8b8cf8, 0xff6366f1)
    val start = pick(0xff6ee7f9, 0xff06b6d4)
    val purple = pick(0xff8b5cf6, 0xff7c3aed)
    val pink = pick(0xfff472b6, 0xffec4899)
    val onGradient = pick(0xff0a0b10, 0xffffffff)
    val card = pick(0xb810131c, 0xc7ffffff)
    val line = pick(0x12ffffff, 0x14172038)
    val input = pick(0x0dffffff, 0x0a172038)
    val button = pick(0x0fffffff, 0x0d172038)
    val danger = pick(0xfff87171, 0xffe11d48)
    val dangerText = pick(0xffffb4b4, 0xffdc2626)
}
val Night = Palette(false)
val LocalPalette = compositionLocalOf { Night }
val p: Palette @Composable get() = LocalPalette.current
val PageInset = 10.dp

fun Modifier.spectrum(colors: Palette, soft: Boolean = false) = drawWithCache {
    val alpha = if (!soft) 1f else .16f - .02f * colors.lightFraction
    val axis = Offset(.906308f, .422618f)
    val delta = axis * ((size.width * axis.x + size.height * axis.y) / 2f)
    val center = Offset(size.width / 2, size.height / 2)
    val brush = Brush.linearGradient(
        0f to colors.start.copy(alpha = alpha), .52f to colors.purple.copy(alpha = alpha),
        1f to colors.pink.copy(alpha = alpha), start = center - delta, end = center + delta
    )
    onDrawBehind { drawRect(brush) }
}

@Composable
fun LumoTheme(light: Boolean, edgeToEdgeContent: Boolean = false, content: @Composable () -> Unit) {
    val lightFraction by animateFloatAsState(if (light) 1f else 0f, tween(280), label = "theme")
    val c = remember(light, lightFraction) { Palette(light, lightFraction) }
    val scheme = remember(c) {
        (if (light) lightColorScheme() else darkColorScheme()).copy(
            primary = c.accent, secondary = c.cyan, background = c.bg, surface = c.panel,
            onSurface = c.text, onBackground = c.text, onSurfaceVariant = c.muted,
            error = c.danger, surfaceContainerHigh = c.panel, outline = c.line
        )
    }
    CompositionLocalProvider(LocalPalette provides c) {
        MaterialTheme(colorScheme = scheme) {
            Box(Modifier.fillMaxSize().background(c.bg).drawWithCache {
                val top = Brush.radialGradient(listOf(c.purple.copy(.10f), Color.Transparent),
                    Offset(size.width * .85f, -size.height * .1f), size.width * .95f)
                val bottom = Brush.radialGradient(listOf(c.start.copy(.07f + .04f * lightFraction), Color.Transparent),
                    Offset(-size.width * .05f, size.height * 1.05f), size.width * .85f)
                val mid = Brush.radialGradient(listOf(c.pink.copy(.05f * lightFraction), Color.Transparent),
                    Offset(size.width * .48f, size.height * .42f), size.width * .82f)
                onDrawBehind { drawRect(top); drawRect(bottom); drawRect(mid) }
            }.then(if (edgeToEdgeContent) Modifier else Modifier.safeDrawingPadding())) { content() }
        }
    }
}

@Composable
fun Mark(size: Int) {
    Image(painterResource(if (p.light) R.drawable.brand_light else R.drawable.brand_dark),
        null, Modifier.size(size.dp))
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(p.card).border(1.dp, p.line, shape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
}

@Composable
fun Action(label: String, icon: ImageVector, modifier: Modifier = Modifier,
           primary: Boolean = false, danger: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val ink = when { primary -> p.onGradient; danger -> p.dangerText; else -> p.text }
    val surface = when {
        primary -> Modifier.spectrum(p)
        danger -> Modifier.background(p.danger.copy(.08f)).border(1.dp, p.danger.copy(.28f), shape)
        else -> Modifier.background(p.button).border(1.dp, p.line, shape)
    }
    Row(modifier.heightIn(min = 46.dp).graphicsLayer { alpha = if (enabled) 1f else .45f }
        .clip(shape).then(surface).clickable(enabled = enabled, role = Role.Button, onClick = click)
        .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(19.dp), tint = ink)
        Spacer(Modifier.width(7.dp))
        Text(label, color = ink, fontSize = 14.sp, fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium)
    }
}

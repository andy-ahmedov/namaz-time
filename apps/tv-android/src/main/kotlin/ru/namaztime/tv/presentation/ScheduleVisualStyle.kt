package ru.namaztime.tv.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Shared by both schedule layouts. Settings and Donation retain the app palette. */
internal object ScheduleVisualStyle {
    val surfaceTop = Color(0xD5252B35)
    val surfaceBottom = Color(0xE61D242F)
    val heroSurfaceTop = Color(0xD6292E37)
    val heroSurfaceBottom = Color(0xE41A212C)
    val campaignSurfaceTop = Color(0xD5262B34)
    val campaignSurfaceBottom = Color(0xE71B212B)
    val surfaceStrong = Color(0xB5171D26)
    val surfaceOutline = Color(0x98E6C796)
    val topHighlight = Color(0xD9FFF0D2)
    val textPrimary = Color(0xFFFBFAFC)
    val textSecondary = Color(0xFFE9ECF1)
    val accent = Color(0xFFFFCA6C)
    val accentOutline = Color(0xFFFFCB70)
    val separator = Color(0x40E5E5E8)
    val activeGlow = Color(0x40FFD17B)
    val activeLeading = Color(0xBD785631)
    val activeMiddle = Color(0x804E402E)
    val activeTrailing = Color(0x284F4532)
    val activeOutline = Color(0xB5E8B966)
    val glow = Color(0x10FFE0A0)
    val warningSurface = Color(0xB3362024)
    val warningOutline = Color(0xD9D89288)
    val cinematicScrim = Color(0xFF07111F)
    const val globalScrimAlpha = .12f
    const val railScrimAlpha = .54f
}

internal enum class ScheduleGlassRole {
    STANDARD,
    HERO,
    DEEP,
}

/** Translucent layers and an inset top reflection; no blur or off-screen shadow raster. */
@Composable
internal fun ScheduleGlassPanel(
    modifier: Modifier = Modifier,
    radius: Dp,
    role: ScheduleGlassRole = ScheduleGlassRole.STANDARD,
    accented: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val style = ScheduleVisualStyle
    val shape = RoundedCornerShape(radius)
    val (surfaceTop, surfaceBottom) = when (role) {
        ScheduleGlassRole.STANDARD -> style.surfaceTop to style.surfaceBottom
        ScheduleGlassRole.HERO -> style.heroSurfaceTop to style.heroSurfaceBottom
        ScheduleGlassRole.DEEP -> style.campaignSurfaceTop to style.campaignSurfaceBottom
    }
    val sheen = style.glow.copy(alpha = style.glow.alpha * (LocalScheduleBlockTransparency.current?.let(::scheduleBlockAlpha) ?: 1f))
    Box(modifier.clip(shape)
        .scheduleFrost()
        .background(Brush.verticalGradient(listOf(surfaceTop.scheduleBlockColor(), surfaceBottom.scheduleBlockColor())))
        .border(.7.dp, Brush.linearGradient(listOf(
            if (accented) style.accentOutline else style.topHighlight, style.surfaceOutline,
            style.surfaceOutline.copy(alpha = .38f), style.surfaceOutline,
        )), shape)
        .drawWithContent {
            drawRect(Brush.verticalGradient(listOf(sheen, Color.Transparent), endY = size.height * .4f))
            drawContent()
        }, content = content)
}

internal fun Modifier.highlightPrayer(active: Boolean, radius: Dp): Modifier {
    if (!active) return this
    val style = ScheduleVisualStyle
    return clip(RoundedCornerShape(radius)).drawBehind {
        val corner = CornerRadius(radius.toPx())
        drawRect(Brush.horizontalGradient(listOf(style.activeLeading, style.activeMiddle, style.activeTrailing)))
        drawRect(Brush.horizontalGradient(listOf(style.activeGlow, Color.Transparent), endX = size.width * .19f))
        drawRoundRect(
            Brush.horizontalGradient(listOf(style.activeOutline, style.activeOutline.copy(alpha = .16f))),
            cornerRadius = corner, style = Stroke(1.2.dp.toPx()),
        )
        drawRect(style.accent, size = Size(radius.toPx() * .45f, size.height))
    }
}

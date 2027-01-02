package ru.namaztime.tv.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp

@Composable
internal fun LocationRule(modifier: Modifier) {
    Canvas(modifier) {
        val r = size.height * .36f
        val y = size.height / 2
        val gold = ScheduleVisualStyle.accent
        drawLine(gold, Offset(r, y), Offset(size.width - r, y), 1.dp.toPx())
        for (x in listOf(r, size.width - r)) {
            drawPath(Path().apply {
                moveTo(x, y - r)
                lineTo(x + r, y)
                lineTo(x, y + r)
                lineTo(x - r, y)
                close()
            }, gold)
        }
    }
}

/** The cord grows with the card. The metalwork keeps its proportions. */
@Composable
internal fun HangingLantern(modifier: Modifier) {
    Canvas(modifier) {
        val gold = ScheduleVisualStyle.accent
        val unit = minOf(size.width / 30f, size.height / 56f)
        val top = size.height - unit * 52
        drawLine(Brush.verticalGradient(listOf(Color.Transparent, gold), endY = top),
            Offset(center.x, 0f), Offset(center.x, top + unit * 2), unit * 1.25f)
        translate(center.x - 15 * unit, top) {
            scale(unit, unit, Offset.Zero) {
                val stroke = Stroke(1.45f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                drawCircle(gold, 2f, Offset(15f, 4f), style = stroke)
                drawPath(Path().apply {
                    moveTo(3f, 18f)
                    cubicTo(4f, 12f, 12f, 11f, 13f, 6f)
                    lineTo(17f, 6f)
                    cubicTo(18f, 11f, 26f, 12f, 27f, 18f)
                    lineTo(3f, 18f)
                    moveTo(2f, 18f)
                    lineTo(28f, 18f)
                    lineTo(28f, 21f)
                    lineTo(2f, 21f)
                    close()
                    moveTo(4f, 21f)
                    lineTo(6f, 41f)
                    lineTo(24f, 41f)
                    lineTo(26f, 21f)
                    moveTo(10f, 41f)
                    lineTo(10f, 24f)
                    lineTo(20f, 24f)
                    lineTo(20f, 41f)
                    moveTo(5f, 41f)
                    lineTo(25f, 41f)
                    lineTo(25f, 44f)
                    lineTo(5f, 44f)
                    close()
                    moveTo(7f, 44f)
                    lineTo(14f, 49f)
                    lineTo(16f, 49f)
                    lineTo(23f, 44f)
                    moveTo(15f, 49f)
                    lineTo(15f, 51f)
                }, gold, style = stroke)
            }
        }
    }
}

@Composable
internal fun CampaignRosette(modifier: Modifier) {
    Canvas(modifier) {
        val petal = Path().apply {
            moveTo(0f, 0f)
            lineTo(-12f, -28f)
            lineTo(0f, -45f)
            lineTo(12f, -28f)
            close()
            moveTo(-17f, -23f)
            lineTo(0f, -53f)
            lineTo(17f, -23f)
        }
        translate(center.x, center.y) {
            scale(size.minDimension / 108f, size.minDimension / 108f, Offset.Zero) {
                repeat(8) {
                    rotate(it * 45f, Offset.Zero) {
                        drawPath(petal, ScheduleVisualStyle.accent.copy(alpha = .24f), style = Stroke(.65f))
                    }
                }
            }
        }
    }
}

package ru.namaztime.tv.presentation

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One low-frequency copy per displayed photo, shared by every card and independent of clock ticks. */
internal class ScheduleFrost {
    var image by mutableStateOf<ImageBitmap?>(null)
        private set

    @Composable
    fun Update(source: ImageBitmap?) {
        LaunchedEffect(source) {
            image = null
            if (source != null) {
                image = withContext(Dispatchers.Default) {
                    // Two small filtered passes soften the windows without a full-frame blur.
                    val sample = Bitmap.createScaledBitmap(source.asAndroidBitmap(), 288, 162, true)
                    Bitmap.createScaledBitmap(sample, 72, 41, true).asImageBitmap()
                }
            }
        }
    }
}

internal val LocalScheduleFrost = staticCompositionLocalOf<ScheduleFrost?> { null }

@Composable
internal fun Modifier.scheduleFrost(): Modifier {
    val frost = LocalScheduleFrost.current ?: return this
    val transparency = LocalScheduleBlockTransparency.current ?: 20
    if (transparency == 0 || transparency == 100) return this
    var offset by remember { mutableStateOf(IntOffset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    return onGloballyPositioned { coordinates ->
        offset = coordinates.positionInRoot().round()
        viewport = coordinates.findRootCoordinates().size
    }.drawBehind {
        val image = frost.image ?: return@drawBehind
        if (viewport == IntSize.Zero) return@drawBehind
        val strength = ((100 - transparency) / 80f).coerceAtMost(1f)
        drawImage(image, dstOffset = -offset, dstSize = viewport, alpha = strength)
        drawRect(ScheduleVisualStyle.cinematicScrim.copy(alpha = .55f * strength))
    }
}

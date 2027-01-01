package ru.namaztime.tv.presentation

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import ru.namaztime.tv.repository.AndroidTvImageLoader
import ru.namaztime.tv.repository.OperatorImageSlot
import ru.namaztime.tv.repository.TvImageLoader
import ru.namaztime.tv.repository.TvImageRequest
import ru.namaztime.tv.repository.TvImageSource

internal val LocalTvImageLoader = staticCompositionLocalOf<TvImageLoader?> { null }
internal val TvImageLoadedKey = SemanticsPropertyKey<Boolean>("TvImageLoaded")

@Composable
internal fun rememberTvImageLoader(): TvImageLoader {
    val provided = LocalTvImageLoader.current
    val application = LocalContext.current.applicationContext
    return provided ?: remember(application) { AndroidTvImageLoader(application) }
}

internal data class LoadedTvImage(val bitmap: ImageBitmap, val fromCustom: Boolean)

@Composable
internal fun rememberTvImage(
    @DrawableRes resourceId: Int,
    widthPx: Int,
    heightPx: Int,
    slot: OperatorImageSlot? = null,
    assetVersion: Long = 0L,
    customEnabled: Boolean = false,
): LoadedTvImage? {
    val loader = rememberTvImageLoader()
    val source = if (customEnabled && slot != null) {
        TvImageSource.Custom(slot, assetVersion)
    } else {
        TvImageSource.Resource(resourceId)
    }
    val request = if (widthPx in 1 until Constraints.Infinity && heightPx in 1 until Constraints.Infinity) {
        TvImageRequest(source, widthPx, heightPx)
    } else {
        null
    }
    var image by remember(loader, request, resourceId) { mutableStateOf<LoadedTvImage?>(null) }
    LaunchedEffect(loader, request, resourceId) {
        if (request == null) return@LaunchedEffect
        val requested = loader.load(request)
        image = if (requested != null) {
            LoadedTvImage(requested.asImageBitmap(), source is TvImageSource.Custom)
        } else if (source is TvImageSource.Custom) {
            loader.load(request.copy(source = TvImageSource.Resource(resourceId)))
                ?.let { LoadedTvImage(it.asImageBitmap(), fromCustom = false) }
        } else {
            null
        }
    }
    return image
}

@Composable
internal fun TvLocalImage(
    @DrawableRes resourceId: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    slot: OperatorImageSlot? = null,
    assetVersion: Long = 0L,
    customEnabled: Boolean = false,
) {
    BoxWithConstraints(modifier) {
        val image = rememberTvImage(
            resourceId, constraints.maxWidth, constraints.maxHeight,
            slot, assetVersion, customEnabled,
        )
        Image(
            painter = image?.bitmap?.let(::BitmapPainter) ?: ColorPainter(NamazTvTheme.colors.backgroundBottom),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().semantics { this[TvImageLoadedKey] = image != null },
        )
    }
}

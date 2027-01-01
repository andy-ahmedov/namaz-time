package ru.namaztime.tv.repository

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import java.io.IOException
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface TvImageSource {
    data class Resource(@param:DrawableRes val resourceId: Int) : TvImageSource
    data class Custom(val slot: OperatorImageSlot, val assetVersion: Long) : TvImageSource
}

data class TvImageRequest(val source: TvImageSource, val widthPx: Int, val heightPx: Int) {
    init {
        require(widthPx > 0 && heightPx > 0) { "Image target dimensions must be positive" }
    }
}

interface TvImageLoader {
    /** Returned bitmaps may be shared by visible images and must not be recycled by callers. */
    suspend fun load(request: TvImageRequest): Bitmap?
}

/** An app-composition-scoped cache: custom asset versions restart with that composition. */
class AndroidTvImageLoader internal constructor(
    context: Context,
    store: OperatorImageAssetStore?,
    private val ioDispatcher: CoroutineDispatcher,
    private val strongCacheByteLimit: Int,
    private val weakCacheEntryLimit: Int,
    private val decoder: (suspend (TvImageRequest) -> Bitmap?)? = null,
) : TvImageLoader {
    constructor(context: Context) : this(
        context = context.applicationContext,
        store = null,
        ioDispatcher = Dispatchers.IO,
        strongCacheByteLimit = 8 * 1024 * 1024,
        weakCacheEntryLimit = 32,
    )

    private val applicationContext = context.applicationContext
    private val resources = applicationContext.resources
    // Context.filesDir may create/stat the directory. Resolve it only when a
    // custom image is decoded on ioDispatcher, never during UI construction.
    private val assetStore by lazy { store ?: OperatorImageAssetStore(applicationContext.filesDir) }
    private val decodeMutex = Mutex()
    private val cacheLock = Any()
    private val strongCache = LinkedHashMap<TvImageRequest, Bitmap>(16, 0.75f, true)
    private val weakCache = LinkedHashMap<TvImageRequest, WeakReference<Bitmap>>(16, 0.75f, true)
    private val latestCustomVersions = mutableMapOf<OperatorImageSlot, Long>()
    private var strongCacheBytes = 0L

    init {
        require(strongCacheByteLimit >= 0 && weakCacheEntryLimit >= 0)
    }

    override suspend fun load(request: TvImageRequest): Bitmap? {
        currentCoroutineContext().ensureActive()
        // Invalidate before waiting for a decode: an older in-flight request must
        // not publish its result after a newer version of the same slot arrives.
        if (!registerVersion(request.source)) return null
        // A cached image must remain available while an unrelated blocking
        // native decode finishes, including one whose caller was cancelled.
        synchronized(cacheLock) {
            if (!isCurrent(request.source)) return null
            cached(request)?.let { return it }
        }
        return try {
            withContext(ioDispatcher) {
                decodeMutex.withLock {
                    currentCoroutineContext().ensureActive()
                    synchronized(cacheLock) {
                        if (!isCurrent(request.source)) return@withContext null
                        cached(request)?.let { return@withContext it }
                    }
                    val bitmap = if (decoder != null) decoder.invoke(request) else decode(request)
                    currentCoroutineContext().ensureActive()
                    synchronized(cacheLock) {
                        if (bitmap == null || !isCurrent(request.source)) return@withContext null
                        retain(request, bitmap)
                    }
                    bitmap
                }
            }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: SecurityException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Resources.NotFoundException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun decode(request: TvImageRequest): Bitmap? = when (val source = request.source) {
        is TvImageSource.Resource -> {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                inScaled = false
            }
            BitmapFactory.decodeResource(resources, source.resourceId, bounds)
            val options = decodeOptions(bounds, request)
            if (options == null) null else BitmapFactory.decodeResource(resources, source.resourceId, options)
        }
        is TvImageSource.Custom -> {
            assetStore.resolve(source.slot)?.inputStream()?.use { input ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, bounds)
                val options = decodeOptions(bounds, request)
                if (options == null) {
                    null
                } else {
                    // Keep the same opened file across both passes even if an
                    // import atomically replaces the slot while decoding.
                    input.channel.position(0)
                    BitmapFactory.decodeStream(input, null, options)
                }
            }
        }
    }

    private fun decodeOptions(bounds: BitmapFactory.Options, request: TvImageRequest): BitmapFactory.Options? {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        // Both dimensions must cover ContentScale.Crop; use the largest
        // power of two that does not require upscaling the decoded image.
        while (
            bounds.outWidth / (sample * 2L) >= request.widthPx &&
            bounds.outHeight / (sample * 2L) >= request.heightPx
        ) {
            sample *= 2
        }
        return BitmapFactory.Options().apply {
            inSampleSize = sample
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    }

    private fun registerVersion(source: TvImageSource): Boolean = synchronized(cacheLock) {
        if (source !is TvImageSource.Custom) return@synchronized true
        val previous = latestCustomVersions[source.slot]
        if (previous != null && source.assetVersion < previous) return@synchronized false
        if (previous == source.assetVersion) return@synchronized true
        latestCustomVersions[source.slot] = source.assetVersion
        val strongEntries = strongCache.entries.iterator()
        while (strongEntries.hasNext()) {
            val entry = strongEntries.next()
            if (entry.key.source.isOlderVersionOf(source)) {
                strongCacheBytes -= entry.value.allocationByteCount
                strongEntries.remove()
            }
        }
        val weakEntries = weakCache.entries.iterator()
        while (weakEntries.hasNext()) {
            if (weakEntries.next().key.source.isOlderVersionOf(source)) weakEntries.remove()
        }
        true
    }

    private fun TvImageSource.isOlderVersionOf(source: TvImageSource.Custom): Boolean =
        this is TvImageSource.Custom && slot == source.slot && assetVersion != source.assetVersion

    /** Caller holds cacheLock. */
    private fun isCurrent(source: TvImageSource): Boolean = source !is TvImageSource.Custom ||
        latestCustomVersions[source.slot] == source.assetVersion

    /** Caller holds cacheLock. Weak hits reuse images still owned by a visible composable. */
    private fun cached(request: TvImageRequest): Bitmap? {
        strongCache[request]?.let { bitmap ->
            if (!bitmap.isRecycled) return bitmap
            strongCache.remove(request)
            strongCacheBytes -= bitmap.allocationByteCount
        }
        val bitmap = weakCache[request]?.get()
        if (bitmap == null || bitmap.isRecycled) {
            weakCache.remove(request)
            return null
        }
        retain(request, bitmap)
        return bitmap
    }

    /** Caller holds cacheLock. Eviction releases ownership; it never recycles a published bitmap. */
    private fun retain(request: TvImageRequest, bitmap: Bitmap) {
        val bytes = bitmap.allocationByteCount
        if (bytes <= strongCacheByteLimit && !strongCache.containsKey(request)) {
            strongCache[request] = bitmap
            strongCacheBytes += bytes
            val entries = strongCache.entries.iterator()
            while (strongCacheBytes > strongCacheByteLimit && entries.hasNext()) {
                val entry = entries.next()
                strongCacheBytes -= entry.value.allocationByteCount
                entries.remove()
            }
        }
        weakCache[request] = WeakReference(bitmap)
        val entries = weakCache.entries.iterator()
        while (weakCache.size > weakCacheEntryLimit && entries.hasNext()) {
            entries.next()
            entries.remove()
        }
    }
}

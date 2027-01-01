package ru.namaztime.tv.repository

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.namaztime.tv.R

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TvImageLoaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun fourKCustomThumbnailUsesOneTwoHundredFiftySixthOfFullBitmapAllocation() = runTest {
        writeCustomImage(3840, 2160, Color.RED)
        val loader = loader(StandardTestDispatcher(testScheduler))
        val source = TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1)

        val thumbnail = loader.load(TvImageRequest(source, 132, 68))!!
        val full = loader.load(TvImageRequest(source, 3840, 2160))!!

        assertEquals(240, thumbnail.width)
        assertEquals(135, thumbnail.height)
        assertEquals(Bitmap.Config.ARGB_8888, thumbnail.config)
        assertEquals(129_600, thumbnail.allocationByteCount)
        assertEquals(3840, full.width)
        assertEquals(2160, full.height)
        assertEquals(33_177_600, full.allocationByteCount)
        assertEquals(full.allocationByteCount / 256, thumbnail.allocationByteCount)
        assertTrue(Color.red(thumbnail.getPixel(0, 0)) > 240)
    }

    @Test
    fun samplingPreservesCropCoverageForPortraitTargetsAndNeverUpscalesInDecoder() = runTest {
        writeCustomImage(3840, 2160, Color.GREEN)
        val loader = loader(StandardTestDispatcher(testScheduler))
        val source = TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1)

        val portrait = loader.load(TvImageRequest(source, 100, 1000))!!
        val oversizedTarget = loader.load(TvImageRequest(source, 7680, 4320))!!

        assertEquals(1920, portrait.width)
        assertEquals(1080, portrait.height)
        assertEquals(3840, oversizedTarget.width)
        assertEquals(2160, oversizedTarget.height)
    }

    @Test
    fun resourceThumbnailsDecodeAtPhysicalTargetSizeWithoutDensityScaling() = runTest {
        val loader = loader(StandardTestDispatcher(testScheduler))
        val source = TvImageSource.Resource(R.drawable.tv_background_golden_dusk)

        val full = loader.load(TvImageRequest(source, 3840, 2160))!!
        val thumbnail = loader.load(TvImageRequest(source, 132, 68))!!

        assertTrue(thumbnail.width >= 132)
        assertTrue(thumbnail.height >= 68)
        assertTrue(thumbnail.width / 2 < 132 || thumbnail.height / 2 < 68)
        assertEquals(Bitmap.Config.ARGB_8888, thumbnail.config)
        assertTrue(thumbnail.allocationByteCount < full.allocationByteCount / 16)
    }

    @Test
    fun decodingRunsOutsideTheMainThread() = runTest {
        var decodedOnMainThread: Boolean? = null
        val loader = loader(Dispatchers.IO, decoder = {
            decodedOnMainThread = Looper.myLooper() == Looper.getMainLooper()
            smallBitmap()
        })

        assertNotNull(loader.load(resourceRequest(1)))

        assertEquals(false, decodedOnMainThread)
    }

    @Test
    fun constructionAndResourceLoadsAvoidFilesDirAndCustomLoadsResolveItOffMain() = runTest {
        writeCustomImage(640, 360, Color.GREEN)
        val filesDirThreads = mutableListOf<Thread>()
        val recordingContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File {
                filesDirThreads += Thread.currentThread()
                return temporaryFolder.root
            }
        }

        val loader = AndroidTvImageLoader(recordingContext)

        assertTrue(filesDirThreads.isEmpty())
        assertNotNull(loader.load(resourceRequest(R.drawable.tv_background_golden_dusk)))
        assertTrue(filesDirThreads.isEmpty())
        val request = TvImageRequest(TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1), 132, 68)
        assertNotNull(loader.load(request))
        assertEquals(1, filesDirThreads.size)
        assertNotSame(Looper.getMainLooper().thread, filesDirThreads.single())
        assertNull(loader.load(request.copy(source = TvImageSource.Custom(OperatorImageSlot.DONATION, 1))))
        assertEquals(1, filesDirThreads.size)
    }

    @Test
    fun equalConcurrentRequestsShareOneDecodeAndDifferentTargetsRemainDistinct() = runTest {
        val release = CompletableDeferred<Unit>()
        var decodes = 0
        val loader = loader(StandardTestDispatcher(testScheduler), decoder = {
            decodes++
            release.await()
            smallBitmap()
        })
        val request = resourceRequest(1)
        val first = async { loader.load(request) }
        val second = async { loader.load(request) }
        val otherTarget = async { loader.load(request.copy(widthPx = 8)) }

        runCurrent()
        assertEquals(1, decodes)
        release.complete(Unit)
        assertSame(first.await(), second.await())
        assertNotSame(first.await(), otherTarget.await())
        assertEquals(2, decodes)
        assertSame(first.await(), loader.load(request))
        assertEquals(2, decodes)
    }

    @Test
    fun strongCacheEvictsLeastRecentlyUsedBitmapsWithoutRecyclingPublishedImages() = runTest {
        var decodes = 0
        val loader = loader(
            StandardTestDispatcher(testScheduler),
            strongCacheByteLimit = 128,
            weakCacheEntryLimit = 0,
            decoder = { decodes++; smallBitmap() },
        )
        val first = loader.load(resourceRequest(1))!!
        val second = loader.load(resourceRequest(2))!!
        assertSame(first, loader.load(resourceRequest(1)))

        loader.load(resourceRequest(3))

        assertSame(first, loader.load(resourceRequest(1)))
        assertNotSame(second, loader.load(resourceRequest(2)))
        assertEquals(4, decodes)
        assertFalse(first.isRecycled)
        assertFalse(second.isRecycled)
        assertEquals(Color.BLUE, second.getPixel(0, 0))
    }

    @Test
    fun imagesAboveEightMiBAreOnlyWeaklySharedAndWeakEntryCountIsBounded() = runTest {
        var decodes = 0
        val loader = loader(
            StandardTestDispatcher(testScheduler),
            weakCacheEntryLimit = 1,
            decoder = { request ->
                decodes++
                if (request == resourceRequest(1)) {
                    Bitmap.createBitmap(2048, 2048, Bitmap.Config.ARGB_8888)
                } else {
                    smallBitmap()
                }
            },
        )
        val large = loader.load(resourceRequest(1))!!
        assertTrue(large.allocationByteCount > 8 * 1024 * 1024)
        assertSame(large, loader.load(resourceRequest(1)))
        assertEquals(1, decodes)

        loader.load(resourceRequest(2))

        assertNotSame(large, loader.load(resourceRequest(1)))
        assertEquals(3, decodes)
        assertFalse(large.isRecycled)
    }

    @Test
    fun replacingCustomVersionReadsNewPixelsAndInvalidatesEveryOldTarget() = runTest {
        writeCustomImage(640, 360, Color.RED)
        val loader = loader(StandardTestDispatcher(testScheduler))
        val original = TvImageRequest(TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1), 132, 68)
        val oldThumbnail = loader.load(original)!!
        loader.load(original.copy(widthPx = 640, heightPx = 360))
        writeCustomImage(640, 360, Color.GREEN)

        val replacement = loader.load(original.copy(source = TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 2)))!!

        assertTrue(Color.green(replacement.getPixel(0, 0)) > 240)
        assertTrue(Color.red(oldThumbnail.getPixel(0, 0)) > 240)
        assertFalse(oldThumbnail.isRecycled)
        assertNull(loader.load(original))
        assertNull(loader.load(original.copy(widthPx = 640, heightPx = 360)))
        val donation = TvImageRequest(TvImageSource.Custom(OperatorImageSlot.DONATION, 0), 132, 68)
        assertNull(loader.load(donation))
    }

    @Test
    fun newerCustomVersionPreventsOlderInFlightDecodeFromReturningOrEnteringCache() = runTest {
        val release = CompletableDeferred<Unit>()
        val oldBitmap = smallBitmap()
        val newBitmap = smallBitmap(Color.GREEN)
        var decodes = 0
        val loader = loader(StandardTestDispatcher(testScheduler), decoder = { request ->
            decodes++
            if ((request.source as TvImageSource.Custom).assetVersion == 1L) {
                release.await()
                oldBitmap
            } else {
                newBitmap
            }
        })
        val oldRequest = TvImageRequest(TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1), 4, 4)
        val newRequest = oldRequest.copy(source = TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 2))
        val old = async { loader.load(oldRequest) }
        runCurrent()
        val replacement = async { loader.load(newRequest) }
        runCurrent()
        assertEquals(1, decodes)

        release.complete(Unit)

        assertNull(old.await())
        assertSame(newBitmap, replacement.await())
        assertNull(loader.load(oldRequest))
        assertSame(newBitmap, loader.load(newRequest))
        assertEquals(2, decodes)
    }

    @Test
    fun cancelledNativeDecodeCannotPopulateCacheOrDelayCancellationOfWaitingRequests() = runTest {
        val release = CompletableDeferred<Unit>()
        val cancelledBitmap = smallBitmap(Color.RED)
        val nextBitmap = smallBitmap(Color.GREEN)
        var decodes = 0
        val loader = loader(StandardTestDispatcher(testScheduler), decoder = {
            decodes++
            if (decodes == 1) {
                // BitmapFactory itself is blocking; cancellation is observed
                // immediately after it returns, before publishing or caching.
                withContext(NonCancellable) { release.await(); cancelledBitmap }
            } else {
                nextBitmap
            }
        })
        val request = resourceRequest(1)
        val cancelled = async { loader.load(request) }
        runCurrent()
        val waiting = async { loader.load(resourceRequest(2)) }
        runCurrent()
        waiting.cancelAndJoin()
        cancelled.cancel()
        val next = async { loader.load(request) }
        runCurrent()
        assertEquals(1, decodes)

        release.complete(Unit)
        cancelled.join()

        assertTrue(cancelled.isCancelled)
        assertTrue(waiting.isCancelled)
        assertSame(nextBitmap, next.await())
        assertSame(nextBitmap, loader.load(request))
        assertEquals(2, decodes)
    }

    @Test
    fun cachedImageReturnsBeforeCancelledUnrelatedNativeDecodeFinishes() = runTest {
        val release = CompletableDeferred<Unit>()
        val cachedBitmap = smallBitmap(Color.GREEN)
        var decodes = 0
        val loader = loader(StandardTestDispatcher(testScheduler), decoder = { request ->
            decodes++
            if (request == resourceRequest(1)) {
                cachedBitmap
            } else {
                withContext(NonCancellable) { release.await(); smallBitmap(Color.RED) }
            }
        })
        val cachedRequest = resourceRequest(1)
        assertSame(cachedBitmap, loader.load(cachedRequest))
        val cancelled = async { loader.load(resourceRequest(2)) }
        runCurrent()
        assertEquals(2, decodes)
        cancelled.cancel()

        try {
            val restored = async { loader.load(cachedRequest) }
            runCurrent()

            assertTrue(restored.isCompleted)
            assertSame(cachedBitmap, restored.await())
            assertFalse(cancelled.isCompleted)
            assertEquals(2, decodes)
        } finally {
            release.complete(Unit)
            cancelled.join()
        }
        assertTrue(cancelled.isCancelled)
    }

    @Test
    fun inaccessibleMissingAndCorruptSourcesReturnNullAndCanRecoverOnNextRead() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val loader = loader(dispatcher)
        val request = TvImageRequest(TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1), 132, 68)
        assertNull(loader.load(request))
        storedFile().apply { parentFile!!.mkdirs(); writeText("not an image") }
        assertNull(loader.load(request))
        writeCustomImage(640, 360, Color.GREEN)
        assertNotNull(loader.load(request))
        assertNull(loader.load(resourceRequest(0)))

        var reads = 0
        val inaccessible = loader(dispatcher, decoder = {
            when (reads++) {
                0 -> throw IOException("unavailable")
                1 -> throw SecurityException("unavailable")
                else -> smallBitmap()
            }
        })
        assertNull(inaccessible.load(request))
        assertNull(inaccessible.load(request))
        assertNotNull(inaccessible.load(request))
    }

    private fun loader(
        dispatcher: CoroutineDispatcher,
        strongCacheByteLimit: Int = 8 * 1024 * 1024,
        weakCacheEntryLimit: Int = 32,
        decoder: (suspend (TvImageRequest) -> Bitmap?)? = null,
    ) = AndroidTvImageLoader(
        context = context,
        store = OperatorImageAssetStore(temporaryFolder.root),
        ioDispatcher = dispatcher,
        strongCacheByteLimit = strongCacheByteLimit,
        weakCacheEntryLimit = weakCacheEntryLimit,
        decoder = decoder,
    )

    private fun resourceRequest(id: Int) = TvImageRequest(TvImageSource.Resource(id), 4, 4)

    private fun smallBitmap(color: Int = Color.BLUE): Bitmap =
        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun storedFile() = File(temporaryFolder.root, "operator_images/${OperatorImageSlot.BACKGROUND.fileName}")

    private fun writeCustomImage(width: Int, height: Int, color: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        try {
            storedFile().apply { parentFile!!.mkdirs() }.outputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
            }
        } finally {
            bitmap.recycle()
        }
    }
}

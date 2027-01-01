package ru.namaztime.tv.presentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.view.View
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.namaztime.tv.R
import ru.namaztime.tv.data.snapshot.SnapshotBootstrapState
import ru.namaztime.tv.repository.CUSTOM_BACKGROUND_STYLE_ID
import ru.namaztime.tv.repository.CUSTOM_DONATION_IMAGE_STYLE_ID
import ru.namaztime.tv.repository.DataStoreOperatorPreferencesRepository
import ru.namaztime.tv.repository.LocalPrayerDay
import ru.namaztime.tv.repository.LocalPrayerSchedule
import ru.namaztime.tv.repository.OperatorDisplayMode
import ru.namaztime.tv.repository.OperatorDonationConfiguration
import ru.namaztime.tv.repository.OperatorImageAssetImporter
import ru.namaztime.tv.repository.OperatorImageImportResult
import ru.namaztime.tv.repository.OperatorImageReadPermission
import ru.namaztime.tv.repository.OperatorImageSelectionCapabilities
import ru.namaztime.tv.repository.OperatorImageSelectionEnvironment
import ru.namaztime.tv.repository.OperatorImageSlot
import ru.namaztime.tv.repository.OperatorMediaImage
import ru.namaztime.tv.repository.OperatorMediaImageCatalog
import ru.namaztime.tv.repository.OperatorMediaImagePage
import ru.namaztime.tv.repository.OperatorPreferences
import ru.namaztime.tv.repository.PrayerScheduleRepository
import ru.namaztime.tv.repository.TvImageLoader
import ru.namaztime.tv.repository.TvImageRequest
import ru.namaztime.tv.repository.TvImageSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TvImageLoadingUiTest {
    @get:Rule
    val compose = createComposeRule()
    private var hostView: View? = null

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun thumbnailRequestsPhysicalPixelsAt720p() = assertThumbnailSize(132, 68)

    @Test
    fun thumbnailRequestsPhysicalPixelsAt1080p() = assertThumbnailSize(264, 136)

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun thumbnailRequestsPhysicalPixelsAt4k() = assertThumbnailSize(396, 204)

    @Test
    fun unresolvedImageBoundsDoNotLoadUntilAFinitePositiveTargetArrives() {
        val loader = RecordingImageLoader()
        val target = mutableStateOf(IntSize(0, 68))
        compose.setContentWithImmediateSchedulePreparation {
            CompositionLocalProvider(LocalTvImageLoader provides loader) {
                NamazTvTheme {
                    rememberTvImage(
                        resourceId = R.drawable.tv_background_golden_dusk,
                        widthPx = target.value.width,
                        heightPx = target.value.height,
                    )
                }
            }
        }

        compose.waitForIdle()
        assertTrue(loader.requests.isEmpty())
        compose.runOnIdle { target.value = IntSize(132, Constraints.Infinity) }
        compose.waitForIdle()
        assertTrue(loader.requests.isEmpty())
        compose.runOnIdle { target.value = IntSize(132, 68) }
        compose.waitForIdle()
        compose.waitUntil { loader.requests.isNotEmpty() }
        assertEquals(
            listOf(TvImageRequest(TvImageSource.Resource(R.drawable.tv_background_golden_dusk), 132, 68)),
            loader.requests.toList(),
        )
    }

    @Test
    fun unselectedCustomSlotDoesNotStartCustomDecode() {
        val loader = RecordingImageLoader()
        compose.setContentWithImmediateSchedulePreparation {
            hostView = LocalView.current
            CompositionLocalProvider(LocalTvImageLoader provides loader) {
                NamazTvTheme {
                    TvLocalImage(
                        resourceId = R.drawable.tv_background_golden_dusk,
                        modifier = Modifier.size(132.dp, 68.dp).testTag(IMAGE_TAG),
                        slot = OperatorImageSlot.BACKGROUND,
                        customEnabled = false,
                    )
                }
            }
        }

        compose.waitUntil { loader.requests.isNotEmpty() }
        compose.onNodeWithTag(IMAGE_TAG).assertIsDisplayed()
        assertTrue(loader.requests.all { it.source is TvImageSource.Resource })
    }

    @Test
    fun missingCustomImageUsesPackagedFallbackAtTheSameTargetSize() {
        val fallback = solidBitmap(Color.GREEN)
        val loader = RecordingImageLoader { request ->
            if (request.source is TvImageSource.Custom) null else fallback
        }
        compose.setContentWithImmediateSchedulePreparation {
            hostView = LocalView.current
            CompositionLocalProvider(LocalTvImageLoader provides loader) {
                NamazTvTheme {
                    TvLocalImage(
                        resourceId = R.drawable.tv_background_golden_dusk,
                        modifier = Modifier.size(132.dp, 68.dp).testTag(IMAGE_TAG),
                        slot = OperatorImageSlot.BACKGROUND,
                        customEnabled = true,
                    )
                }
            }
        }

        compose.waitUntil { loader.requests.any { it.source is TvImageSource.Resource } }
        compose.waitForIdle()
        assertTrue(loader.requests.any { it.source == TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 0L) })
        assertTrue(loader.requests.all { it.widthPx == 264 && it.heightPx == 136 })
        assertEquals(Color.GREEN, displayedPixel())
    }

    @Test
    fun replacingCustomVersionCancelsOldConsumerAndKeepsTheNewPixels() {
        val firstCompletion = CompletableDeferred<Bitmap?>()
        val version = mutableLongStateOf(1L)
        val cancellations = AtomicInteger()
        val newBitmap = solidBitmap(Color.BLUE)
        val loader = RecordingImageLoader { request ->
            if (request.source == TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1L)) {
                try {
                    firstCompletion.await()
                } catch (cancelled: CancellationException) {
                    cancellations.incrementAndGet()
                    throw cancelled
                }
            } else {
                newBitmap
            }
        }
        compose.setContentWithImmediateSchedulePreparation {
            hostView = LocalView.current
            CompositionLocalProvider(LocalTvImageLoader provides loader) {
                NamazTvTheme {
                    TvLocalImage(
                        resourceId = R.drawable.tv_background_golden_dusk,
                        modifier = Modifier.size(132.dp, 68.dp).testTag(IMAGE_TAG),
                        slot = OperatorImageSlot.BACKGROUND,
                        assetVersion = version.longValue,
                        customEnabled = true,
                    )
                }
            }
        }

        compose.waitUntil { loader.requests.any { it.source == TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1L) } }
        compose.runOnIdle { version.longValue = 2L }
        // Dispatch Android's pending measure/subcomposition before observing
        // the effect launched by the new BoxWithConstraints content.
        compose.waitForIdle()
        compose.waitUntil { loader.requests.any { it.source == TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 2L) } }
        compose.waitForIdle()
        assertEquals(Color.BLUE, displayedPixel())
        compose.runOnIdle { firstCompletion.complete(solidBitmap(Color.RED)) }
        compose.waitForIdle()
        assertEquals(1, cancellations.get())
        assertEquals(Color.BLUE, displayedPixel())
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun donationDoesNotKeepTheScheduleBackdropAndSettingsRestoresIt() {
        val loader = RecordingImageLoader()
        var backDispatcher: OnBackPressedDispatcher? = null
        showApp(loader = loader, captureBackDispatcher = { backDispatcher = it })

        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(TV_ATMOSPHERIC_BACKGROUND_TAG).assertDoesNotExist()
        compose.waitUntil { loader.requests.any { it.source is TvImageSource.Custom && it.source.slot == OperatorImageSlot.DONATION } }

        compose.onNodeWithTag(DONATION_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(SETTINGS_SHELL_TAG).assertIsDisplayed()
        compose.onNodeWithTag(TV_ATMOSPHERIC_BACKGROUND_TAG).assertIsDisplayed()
        compose.waitUntil { loader.requests.any { it.source is TvImageSource.Custom && it.source.slot == OperatorImageSlot.BACKGROUND } }

        compose.runOnIdle { requireNotNull(backDispatcher).onBackPressed() }
        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(TV_ATMOSPHERIC_BACKGROUND_TAG).assertDoesNotExist()
    }

    @Test
    fun invalidScheduleRestoresBackdropEvenWhenDonationPreferencesRemainSelected() {
        val schedule = MutableStateFlow<LocalPrayerSchedule?>(syntheticSchedule())
        val loader = RecordingImageLoader()
        showApp(loader = loader, schedule = schedule)
        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(TV_ATMOSPHERIC_BACKGROUND_TAG).assertDoesNotExist()

        compose.runOnIdle {
            val previous = requireNotNull(schedule.value)
            schedule.value = previous.copy(days = previous.days.map { it.copy(fajr = "99:99") })
        }
        compose.onNodeWithText("Расписание недоступно").assertIsDisplayed()
        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertDoesNotExist()
        compose.onNodeWithTag(TV_ATMOSPHERIC_BACKGROUND_TAG).assertIsDisplayed()
        compose.waitUntil { loader.requests.any { it.source is TvImageSource.Custom && it.source.slot == OperatorImageSlot.BACKGROUND } }
    }

    @Test
    fun missingScheduleKeepsBackdropWithDonationPreferences() {
        val loader = RecordingImageLoader()
        showApp(loader = loader, schedule = MutableStateFlow(null))

        compose.onNodeWithText("Расписание недоступно").assertIsDisplayed()
        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertDoesNotExist()
        compose.onNodeWithTag(TV_ATMOSPHERIC_BACKGROUND_TAG).assertIsDisplayed()
        compose.waitUntil { loader.requests.any { it.source is TvImageSource.Custom && it.source.slot == OperatorImageSlot.BACKGROUND } }
        assertFalse(loader.requests.any { it.source is TvImageSource.Custom && it.source.slot == OperatorImageSlot.DONATION })
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun completedImportInvalidatesTheImageAfterPreferenceReadsFailWithoutWritingPreferences() {
        val initial = OperatorPreferences(
            lastSettingsDestination = SettingsDestination.APPEARANCE.route,
            backgroundStyleId = CUSTOM_BACKGROUND_STYLE_ID,
            screenRetentionShiftEnabled = false,
        )
        val readState = MutableStateFlow<OperatorPreferencesReadState>(OperatorPreferencesReadState.Ready(initial))
        val controller = object : OperatorPreferencesReadController {
            override val state = readState
            override fun retryRead() = Unit
        }
        val writes = AtomicInteger()
        val repository = memoryPreferencesRepository { writes.incrementAndGet() }
        val completion = CompletableDeferred<OperatorImageImportResult>()
        val imports = AtomicInteger()
        val importer = object : OperatorImageAssetImporter {
            override suspend fun import(slot: OperatorImageSlot, uri: Uri): OperatorImageImportResult {
                assertEquals(OperatorImageSlot.BACKGROUND, slot)
                imports.incrementAndGet()
                return completion.await()
            }
        }
        val environment = object : OperatorImageSelectionEnvironment {
            override fun capabilities() = OperatorImageSelectionCapabilities(
                sdkInt = 35,
                television = true,
                openDocumentResolvable = true,
                photoPickerAvailable = true,
                mediaReadPermissionGranted = true,
            )

            override fun permissionName(permission: OperatorImageReadPermission): String =
                "synthetic.permission.${permission.name}"
        }
        val catalog = object : OperatorMediaImageCatalog {
            override suspend fun loadPage(offset: Int, limit: Int) = OperatorMediaImagePage(
                items = listOf(OperatorMediaImage(
                    id = "synthetic-replacement",
                    contentUri = "content://synthetic/images/replacement",
                    displayName = "synthetic-replacement.jpg",
                    bucketId = "synthetic-pictures",
                    bucketName = "Synthetic pictures",
                )),
                nextOffset = null,
            )
        }
        val loader = RecordingImageLoader()
        compose.setContentWithImmediateSchedulePreparation {
            CompositionLocalProvider(LocalTvImageLoader provides loader) {
                NamazTvApp(
                    operatorPreferencesRepository = repository,
                    operatorPreferencesController = controller,
                    prayerScheduleRepository = object : PrayerScheduleRepository {
                        override fun observeActiveSchedule(): Flow<LocalPrayerSchedule?> = flowOf(syntheticSchedule())
                    },
                    bootstrapState = flowOf(SnapshotBootstrapState.Ready("synthetic-image-loading")),
                    clock = Clock.fixed(Instant.parse("2026-08-21T08:05:00Z"), ZoneOffset.UTC),
                    tickIntervalMillis = null,
                    imageSelectionEnvironment = environment,
                    imageAssetImporter = importer,
                    mediaImageCatalog = catalog,
                )
            }
        }

        compose.waitUntil { loader.requests.any { it.source == TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 0L) } }
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag("${MEDIA_IMAGE_PICKER_ITEM_TAG_PREFIX}synthetic-replacement")
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.waitForIdle()
        assertEquals(1, imports.get())
        assertEquals(0, writes.get())

        compose.runOnIdle { readState.value = OperatorPreferencesReadState.ReadError(initial) }
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
        compose.runOnIdle { completion.complete(OperatorImageImportResult.Imported) }
        compose.waitForIdle()
        compose.waitUntil { loader.requests.any { it.source == TvImageSource.Custom(OperatorImageSlot.BACKGROUND, 1L) } }
        assertEquals(0, writes.get())
        assertEquals(OperatorPreferencesReadState.ReadError(initial), readState.value)
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
    }

    private fun assertThumbnailSize(widthPx: Int, heightPx: Int) {
        val loader = RecordingImageLoader()
        compose.setContentWithImmediateSchedulePreparation {
            hostView = LocalView.current
            CompositionLocalProvider(LocalTvImageLoader provides loader) {
                NamazTvTheme {
                    TvLocalImage(
                        resourceId = R.drawable.tv_background_golden_dusk,
                        modifier = Modifier.size(132.dp, 68.dp).testTag(IMAGE_TAG),
                    )
                }
            }
        }

        compose.waitUntil { loader.requests.isNotEmpty() }
        compose.onNodeWithTag(IMAGE_TAG).assertIsDisplayed()
        assertEquals(
            listOf(TvImageRequest(TvImageSource.Resource(R.drawable.tv_background_golden_dusk), widthPx, heightPx)),
            loader.requests.toList(),
        )
    }

    private fun displayedPixel(): Int {
        val bounds = compose.onNodeWithTag(IMAGE_TAG).fetchSemanticsNode().boundsInRoot
        var color = Color.TRANSPARENT
        compose.runOnIdle {
            val view = requireNotNull(hostView)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                color = bitmap.getPixel(bounds.left.toInt() + 5, bounds.top.toInt() + 5)
            } finally {
                bitmap.recycle()
            }
        }
        return color
    }

    private fun showApp(
        loader: TvImageLoader,
        schedule: MutableStateFlow<LocalPrayerSchedule?> = MutableStateFlow(syntheticSchedule()),
        captureBackDispatcher: (OnBackPressedDispatcher) -> Unit = {},
    ) {
        val preferences = OperatorPreferences(
            screenRetentionShiftEnabled = false,
            backgroundStyleId = CUSTOM_BACKGROUND_STYLE_ID,
            displayMode = OperatorDisplayMode.DONATION,
            donationConfiguration = OperatorDonationConfiguration(
                httpsUrl = "https://example.org/synthetic-donation",
                recipient = "Синтетическая мечеть",
                imageStyleId = CUSTOM_DONATION_IMAGE_STYLE_ID,
            ),
        )
        val controller = object : OperatorPreferencesReadController {
            override val state = MutableStateFlow<OperatorPreferencesReadState>(OperatorPreferencesReadState.Ready(preferences))
            override fun retryRead() = Unit
        }
        val repository = memoryPreferencesRepository()
        compose.setContentWithImmediateSchedulePreparation {
            captureBackDispatcher(requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher)
            CompositionLocalProvider(LocalTvImageLoader provides loader) {
                NamazTvApp(
                    operatorPreferencesRepository = repository,
                    operatorPreferencesController = controller,
                    prayerScheduleRepository = object : PrayerScheduleRepository {
                        override fun observeActiveSchedule(): Flow<LocalPrayerSchedule?> = schedule
                    },
                    bootstrapState = flowOf(SnapshotBootstrapState.Ready("synthetic-image-loading")),
                    clock = Clock.fixed(Instant.parse("2026-08-21T08:05:00Z"), ZoneOffset.UTC),
                    tickIntervalMillis = null,
                )
            }
        }
    }

    private fun memoryPreferencesRepository(onWrite: () -> Unit = {}) =
        DataStoreOperatorPreferencesRepository(object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                onWrite()
                val updated = transform(data.value)
                data.value = updated
                return updated
            }
        })

    private fun syntheticSchedule() = LocalPrayerSchedule(
        snapshotId = "synthetic-image-loading",
        mosqueId = "synthetic-image-mosque",
        mosqueName = "Синтетическая мечеть",
        timezoneId = "Europe/Ulyanovsk",
        sourceKind = "manual_import",
        authorityName = "Synthetic test authority",
        coverageFrom = "2026-08-21",
        coverageTo = "2026-08-22",
        days = listOf(
            LocalPrayerDay("2026-08-21", "03:16", "05:25", "12:08", "16:43", "18:48", "20:55"),
            LocalPrayerDay("2026-08-22", "03:18", "05:27", "12:08", "16:41", "18:46", "20:53"),
        ),
    )

    private class RecordingImageLoader(
        private val decode: suspend (TvImageRequest) -> Bitmap? = { solidBitmap(Color.DKGRAY) },
    ) : TvImageLoader {
        val requests = CopyOnWriteArrayList<TvImageRequest>()
        override suspend fun load(request: TvImageRequest): Bitmap? {
            requests += request
            return decode(request)
        }
    }

    private companion object {
        const val IMAGE_TAG = "synthetic-local-image"

        fun solidBitmap(color: Int): Bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            .apply { eraseColor(color) }
    }
}

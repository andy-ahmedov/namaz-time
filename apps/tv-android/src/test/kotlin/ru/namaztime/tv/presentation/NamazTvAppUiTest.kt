package ru.namaztime.tv.presentation

import android.content.Context
import android.net.Uri
import android.view.View
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ApplicationProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.tv.material3.MaterialTheme
import ru.namaztime.tv.repository.OPERATOR_IQAMAH_PRAYER_IDS
import ru.namaztime.tv.repository.OperatorIqamahConfiguration
import ru.namaztime.tv.repository.OperatorPreferences
import ru.namaztime.tv.repository.OperatorPreferencesRepository
import ru.namaztime.tv.repository.OperatorQrConfiguration
import ru.namaztime.tv.repository.OperatorQrTextFitPolicy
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
import ru.namaztime.tv.repository.CUSTOM_BACKGROUND_STYLE_ID
import ru.namaztime.tv.repository.LocalPrayerDay
import ru.namaztime.tv.repository.LocalPrayerSchedule
import ru.namaztime.tv.repository.LocalJumuahSession
import ru.namaztime.tv.repository.LocalCampaign
import ru.namaztime.tv.repository.LocalSnapshotDiagnostics
import ru.namaztime.tv.repository.CorruptLocalSnapshotException
import ru.namaztime.tv.repository.PrayerScheduleRepository
import ru.namaztime.tv.repository.toTimeEngineInput
import ru.namaztime.tv.data.snapshot.SnapshotBootstrapState
import ru.namaztime.tv.domain.CampaignEngine
import ru.namaztime.tv.domain.PrayerTimeEngine
import ru.namaztime.tv.domain.PrayerTimeResolution
import ru.namaztime.tv.domain.QrCodeGenerator
import ru.namaztime.tv.sync.CanonicalCityCandidate
import ru.namaztime.tv.sync.DeviceCityScheduleChoiceSet
import ru.namaztime.tv.sync.DeviceScheduleAuthority
import ru.namaztime.tv.sync.DeviceScheduleChoice
import ru.namaztime.tv.sync.DeviceSchedulePreview
import ru.namaztime.tv.sync.DeviceSchedulePreviewPrayer
import ru.namaztime.tv.sync.DeviceSchedulePreviewRow
import ru.namaztime.tv.sync.DeviceScheduleSource
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class NamazTvAppUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun compactLightIsRemovedWhenSettingsOpensAndRestoredOnReturn() {
        val preferences = FakeOperatorPreferencesRepository()
        var view: View? = null
        compose.setContentWithImmediateSchedulePreparation {
            view = LocalView.current
            NamazTvApp(preferences, FakePrayerScheduleRepository(schedule()),
                MutableStateFlow(SnapshotBootstrapState.Ready(schedule().snapshotId)),
                clock = fixedClock, tickIntervalMillis = null)
        }
        fun corner(): Int {
            compose.waitForIdle()
            // Image decoding is asynchronous; compare loaded pixels, not the
            // temporary flat placeholder used while the request is pending.
            compose.waitUntil {
                compose.onNodeWithTag("$TV_BACKGROUND_STYLE_TAG_PREFIX${TvBackgroundStyle.GOLDEN_DUSK.id}")
                    .fetchSemanticsNode().config[TvImageLoadedKey]
            }
            var pixel = 0
            compose.runOnIdle {
                val root = requireNotNull(view)
                val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
                root.draw(android.graphics.Canvas(bitmap))
                pixel = bitmap.getPixel(20, 20)
                bitmap.recycle()
            }
            return pixel
        }
        val standard = corner()
        compose.runOnIdle { kotlinx.coroutines.runBlocking { preferences.setScheduleLayoutMode(ru.namaztime.tv.repository.ScheduleLayoutMode.RIGHT_SIDE_COMPACT) } }
        compose.onNodeWithTag(COMPACT_RIGHT_RAIL_TAG).assertIsDisplayed()
        val compact = corner()
        assertTrue("selected image is visibly less dimmed", androidx.core.graphics.ColorUtils.calculateLuminance(compact) > androidx.core.graphics.ColorUtils.calculateLuminance(standard))
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        assertEquals("Settings keeps the original scrim even with compact selected", standard, corner())
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG).performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.onNodeWithTag(COMPACT_RIGHT_RAIL_TAG).assertIsDisplayed()
        assertEquals("return restores only compact light", compact, corner())
        compose.runOnIdle { kotlinx.coroutines.runBlocking { preferences.setScheduleLayoutMode(ru.namaztime.tv.repository.ScheduleLayoutMode.STANDARD) } }
        assertEquals("Standard keeps the original selected-image pixels", standard, corner())
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun operatorCanToggleIqamahAndSelectCompactLayoutWithDpad() {
        val preferences = FakeOperatorPreferencesRepository()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = MutableStateFlow(SnapshotBootstrapState.Ready(schedule().snapshotId)),
                clock = fixedClock, tickIntervalMillis = null,
            )
        }
        openSettingsDestination(SettingsDestination.IQAMAH)
        compose.onNodeWithTag(SettingsDestination.IQAMAH.navigationTestTag)
            .performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionUp) }
        compose.onNodeWithTag("settings-show-iqamah").assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        assertFalse(preferences.currentPreferences.showIqamahOnSchedule)
        compose.onNodeWithTag("settings-show-iqamah")
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("${SETTINGS_IQAMAH_FIELD_TAG_PREFIX}fajr-reset").assertIsFocused()
        compose.onNodeWithTag(SettingsDestination.APPEARANCE.navigationTestTag)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionUp) }
        compose.onNodeWithTag(SCHEDULE_BLOCK_TRANSPARENCY_TAG).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithTag("settings-layout-standard").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag("settings-layout-right_side_compact").assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        assertEquals(ru.namaztime.tv.repository.ScheduleLayoutMode.RIGHT_SIDE_COMPACT,
            preferences.currentPreferences.scheduleLayoutMode)
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(COMPACT_RIGHT_RAIL_TAG).assertIsDisplayed()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun compactPresentation720p() = assertCompactPresentation()

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun compactPresentation1080p() = assertCompactPresentation()

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun compactPresentation4k() = assertCompactPresentation()

    private fun assertCompactPresentation() {
        val preferences = mutableStateOf(OperatorPreferences(
            scheduleLayoutMode = ru.namaztime.tv.repository.ScheduleLayoutMode.RIGHT_SIDE_COMPACT,
            iqamahConfiguration = OperatorIqamahConfiguration(fajrOffsetMinutes = 17),
        ))
        val now = mutableStateOf(Instant.parse("2026-08-19T23:20:00Z"))
        compose.setContentWithImmediateSchedulePreparation {
            AppLanguageProvider(preferences.value.languageTag) {
                NamazTvTheme {
                    ConnectedDisplayContent(
                        schedule = schedule(), currentInstant = now.value,
                        bootstrapState = SnapshotBootstrapState.Ready(schedule().snapshotId),
                        campaignEngine = CampaignEngine(), qrCodeGenerator = QrCodeGenerator(),
                        operatorPreferences = preferences.value, onOpenSettings = {},
                    )
                }
            }
        }
        for (language in listOf("ru", "en")) for (qr in listOf(false, true)) {
            for (iqamah in listOf(false, true)) for (shift in 0..5) {
                compose.runOnIdle {
                    preferences.value = preferences.value.copy(
                        languageTag = language, showIqamahOnSchedule = iqamah,
                        qrConfiguration = if (qr) OperatorQrConfiguration(
                            "https://example.org/sadaqah", "На развитие мечети", "") else OperatorQrConfiguration(),
                    )
                    now.value = Instant.parse("2026-08-19T23:20:00Z").plusSeconds(shift * 600L)
                }
                val root = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).getUnclippedBoundsInRoot()
                val rail = compose.onNodeWithTag("compact-right-rail").getUnclippedBoundsInRoot()
                assertTrue("protected half $rail / $root", rail.left >= (root.right - root.left) / 2)
                assertTrue(rail.right <= root.right)
                for (tag in listOf(MOSQUE_NAME_TEST_TAG, NEXT_EVENT_CARD_TAG, COUNTDOWN_TEST_TAG,
                    DATE_LABEL_TAG, WEEKDAY_LABEL_TAG, LOCAL_CLOCK_VALUE_TAG, PRAYER_LIST_CARD_TAG,
                    MAIN_DISPLAY_SETTINGS_TAG) + listOf("fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha")
                    .map { PRAYER_ROW_TEST_TAG_PREFIX + it }) {
                    val node = compose.onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
                    val bounds = node.getUnclippedBoundsInRoot()
                    assertTrue("$tag $bounds rail=$rail", bounds.left >= rail.left && bounds.right <= rail.right + 1.dp)
                    assertTrue("$tag vertical $bounds", bounds.top >= rail.top && bounds.bottom <= rail.bottom + 1.dp)
                }
                val prayerCard = compose.onNodeWithTag(PRAYER_LIST_CARD_TAG).getUnclippedBoundsInRoot()
                val nextCard = compose.onNodeWithTag(NEXT_EVENT_CARD_TAG).getUnclippedBoundsInRoot()
                val clockCard = compose.onNodeWithTag(LOCAL_CLOCK_CARD_TAG).getUnclippedBoundsInRoot()
                assertTrue("schedule must be left of next/date", prayerCard.right < nextCard.left)
                assertTrue("equal main columns", kotlin.math.abs((prayerCard.right - prayerCard.left).value - (nextCard.right - nextCard.left).value) <= 2f)
                assertTrue("schedule and next align at top", kotlin.math.abs(prayerCard.top.value - nextCard.top.value) <= 1f)
                assertTrue("schedule and clock align at bottom", kotlin.math.abs(prayerCard.bottom.value - clockCard.bottom.value) <= 1f)
                assertTrue("next above clock", nextCard.bottom < clockCard.top)
                compose.onNodeWithTag(BRAND_PILL_TEST_TAG).assertIsDisplayed()
                compose.onNodeWithText(if (language == "ru") "Расписание намазов" else "Prayer schedule").assertIsDisplayed()
                if (qr) {
                    val campaignCard = compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).getUnclippedBoundsInRoot()
                    assertTrue("campaign below main area", campaignCard.top > prayerCard.bottom)
                    assertTrue("campaign spans rail", kotlin.math.abs((campaignCard.right - campaignCard.left).value - (rail.right - rail.left).value) <= 1f)
                    val code = compose.onNodeWithTag(QR_CODE_IMAGE_TAG).getUnclippedBoundsInRoot()
                    val title = compose.onNodeWithTag(QR_CAMPAIGN_TITLE_TAG).getUnclippedBoundsInRoot()
                    assertTrue("campaign text beside QR", title.left > code.right)
                } else compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).assertDoesNotExist()
                val countdownBounds = compose.onNodeWithTag(COUNTDOWN_TEST_TAG).getUnclippedBoundsInRoot()
                val nextBounds = compose.onNodeWithTag(NEXT_EVENT_CARD_TAG).getUnclippedBoundsInRoot()
                assertTrue("countdown must fit its card $countdownBounds / $nextBounds", countdownBounds.bottom <= nextBounds.bottom - 4.dp)
                for (tag in listOf(COUNTDOWN_TEST_TAG, NEXT_EVENT_NAME_TAG, DATE_LABEL_TAG, WEEKDAY_LABEL_TAG, LOCAL_CLOCK_VALUE_TAG)) {
                    val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                    compose.onNodeWithTag(tag, useUnmergedTree = true)
                        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                    assertTrue("$tag has a measured text layout", layouts.isNotEmpty())
                    assertFalse("$tag text clipped", layouts.any { it.hasVisualOverflow })
                }
                if (qr) compose.onNodeWithTag(QR_CODE_IMAGE_TAG).assertIsDisplayed()
                else compose.onNodeWithTag(QR_CODE_IMAGE_TAG).assertDoesNotExist()
                if (iqamah) compose.onNodeWithText(if (language == "ru") "Икамат" else "Iqamah").assertIsDisplayed()
                else {
                    compose.onNodeWithText(if (language == "ru") "Икамат" else "Iqamah", substring = true).assertDoesNotExist()
                    compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertDoesNotExist()
                }
            }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun publicIqamahToggleRemovesSummaryAndValuesAndRestoresConfiguration() {
        val preferences = mutableStateOf(OperatorPreferences(
            iqamahConfiguration = OperatorIqamahConfiguration(fajrOffsetMinutes = 17),
        ))
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvTheme {
                ConnectedDisplayContent(
                    schedule = schedule(), currentInstant = Instant.parse("2026-08-19T23:20:00Z"),
                    bootstrapState = SnapshotBootstrapState.Ready(schedule().snapshotId),
                    campaignEngine = CampaignEngine(), qrCodeGenerator = QrCodeGenerator(),
                    operatorPreferences = preferences.value, onOpenSettings = {},
                )
            }
        }
        compose.onNodeWithTag(NEXT_EVENT_NAME_TAG).assertTextEquals("Фаджр")
        compose.onNodeWithTag(NEXT_EVENT_LABEL_TAG).assertTextContains("До икамата", substring = true)
        compose.runOnIdle { preferences.value = preferences.value.copy(showIqamahOnSchedule = false) }
        compose.onNodeWithText("Икамат", substring = true).assertDoesNotExist()
        compose.onNodeWithTag(NEXT_EVENT_NAME_TAG).assertTextEquals("Зухр")
        compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertDoesNotExist()
        compose.runOnIdle { preferences.value = preferences.value.copy(showIqamahOnSchedule = true) }
        compose.onNodeWithTag(NEXT_EVENT_NAME_TAG).assertTextEquals("Фаджр")
        compose.onNodeWithTag(NEXT_EVENT_LABEL_TAG).assertTextContains("До икамата", substring = true)
        assertEquals(17, preferences.value.iqamahConfiguration.fajrOffsetMinutes)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun donationDisplayKeepsSettingsReachableAndCanReturnToScheduleMode() {
        val configuration = OperatorDonationConfiguration(
            httpsUrl = "https://example.org/donate",
            recipient = "Местная религиозная организация",
            bank = "Тестовый банк",
            cardNumber = "0000 0000",
            phone = "+7 000 000-00-00",
        )
        val preferences = FakeOperatorPreferencesRepository(
            initialPreferences = OperatorPreferences(
                donationConfiguration = configuration,
                displayMode = OperatorDisplayMode.DONATION,
            ),
        )
        val schedule = schedule()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule),
                bootstrapState = flowOf(SnapshotBootstrapState.Ready(schedule.snapshotId)),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithText("20 августа 2026").assertIsDisplayed()
        compose.onNodeWithText("03:20").assertIsDisplayed()
        compose.onNodeWithText("Фаджр").assertIsDisplayed()
        compose.onNodeWithTag(DONATION_DISPLAY_SETTINGS_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        repeat(SettingsDestination.DONATION.ordinal) { index ->
            compose.onNodeWithTag(SettingsDestination.entries[index].navigationTestTag)
                .performKeyInput { pressKey(Key.DirectionDown) }
        }
        compose.onNodeWithTag(SettingsDestination.DONATION.navigationTestTag)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(SETTINGS_DONATION_URL_FIELD_TAG).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_DONATION_RECIPIENT_FIELD_TAG).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_DONATION_CARD_NUMBER_FIELD_TAG).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_DONATION_GRATITUDE_FIELD_TAG).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(
            "$SETTINGS_DONATION_IMAGE_TAG_PREFIX${DonationImageStyle.MOSQUE.id}",
        ).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_DONATION_PICKER_TAG).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(SETTINGS_DONATION_SAVE_TAG).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(SETTINGS_DONATION_MODE_TAG).assertIsFocused()
            .performKeyInput {
                pressKey(Key.Enter)
                pressKey(Key.DirectionDown)
            }
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG).assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()

        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertDoesNotExist()
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun donationDisplayFailsClosedWithoutAnActiveLocalSchedule() {
        val configuration = OperatorDonationConfiguration(
            httpsUrl = "https://example.org/donate",
            recipient = "Местная религиозная организация",
        )
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(
                    initialPreferences = OperatorPreferences(
                        donationConfiguration = configuration,
                        displayMode = OperatorDisplayMode.DONATION,
                    ),
                ),
                prayerScheduleRepository = FakePrayerScheduleRepository(null),
                bootstrapState = flowOf(SnapshotBootstrapState.Diagnostic("NO_LOCAL_SNAPSHOT")),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertDoesNotExist()
        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertIsDisplayed()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun dpadOpensSettingsAndRestoresDisplayFocusOnExit() {
        compose.setContentWithImmediateSchedulePreparation { NamazTvApp(FakeOperatorPreferencesRepository()) }

        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused().performKeyInput {
            pressKey(Key.Enter)
        }
        compose.onNodeWithTag(TV_ATMOSPHERIC_BACKGROUND_TAG).assertIsDisplayed()
        compose.onNodeWithTag(SETTINGS_SHELL_TAG).assertIsDisplayed()
        compose.onNodeWithTag(SETTINGS_NAVIGATION_PANEL_TAG).assertIsDisplayed()
        compose.onNodeWithTag(SETTINGS_CONTENT_PANEL_TAG).assertIsDisplayed()
        compose.onNodeWithTag(SettingsDestination.initial.navigationTestTag).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG).assertIsFocused().performKeyInput {
            pressKey(Key.Enter)
        }

        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun languageActionAppliesEnglishAcrossSettingsAndDisplayState() {
        val preferences = FakeOperatorPreferencesRepository()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        repeat(SettingsDestination.LANGUAGE.ordinal) { index ->
            compose.onNodeWithTag(SettingsDestination.entries[index].navigationTestTag)
                .performKeyInput { pressKey(Key.DirectionDown) }
        }
        compose.onNodeWithTag(SettingsDestination.LANGUAGE.navigationTestTag)
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(SETTINGS_LOCAL_ACTION_TEST_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }

        compose.onNodeWithTag(SettingsDestination.LANGUAGE.navigationTestTag)
            .assertTextEquals("Language")
        compose.onNodeWithText("Current language").assertIsDisplayed()
        compose.onNodeWithText("English").assertIsDisplayed()

        compose.onNodeWithTag(SETTINGS_LOCAL_ACTION_TEST_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithText("Until adhan  ·  12:08").assertIsDisplayed()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun screenOnFlagFollowsDisplayNavigationLifecycle() {
        lateinit var hostView: View
        compose.setContentWithImmediateSchedulePreparation {
            hostView = LocalView.current
            NamazTvApp(FakeOperatorPreferencesRepository())
        }

        compose.runOnIdle { assertTrue(hostView.keepScreenOn) }
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(SETTINGS_SHELL_TAG).assertIsDisplayed()
        compose.runOnIdle { assertFalse(hostView.keepScreenOn) }

        compose.onNodeWithTag(SettingsDestination.initial.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG).performKeyInput {
            pressKey(Key.Enter)
        }
        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertIsDisplayed()
        compose.runOnIdle { assertTrue(hostView.keepScreenOn) }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun preferenceWriteFailureDoesNotInterruptDpadNavigation() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(FakeOperatorPreferencesRepository(failWrites = true))
        }

        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(SettingsDestination.initial.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionDown)
        }

        compose.onNodeWithTag(SettingsDestination.SOURCE.navigationTestTag).assertIsFocused()
    }

    @Test
    fun activatedLocalSnapshotReplacesUnavailableDiagnostic() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithText("Синтетическая демонстрационная мечеть").assertExists()
        compose.onNodeWithText("Расписание намазов").assertExists()
        compose.onNodeWithText("Азан").assertDoesNotExist()
        compose.onNodeWithText("Икамат").assertDoesNotExist()
        listOf("fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha").forEach { prayer ->
            compose.onNodeWithTag("$PRAYER_ROW_TEST_TAG_PREFIX$prayer").assertExists()
        }
        compose.onNodeWithText("До азана  ·  12:08").assertExists()
        compose.onNodeWithText("До следующего события").assertDoesNotExist()
        compose.onNodeWithText("03:20:00").assertExists()
        compose.onNodeWithTag(NEXT_EVENT_CARD_TAG).assertIsDisplayed()
        compose.onNodeWithTag(LOCAL_CLOCK_CARD_TAG).assertIsDisplayed()
        compose.onNodeWithTag(PRAYER_LIST_CARD_TAG).assertIsDisplayed()
        compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertDoesNotExist()
        compose.onNodeWithText("Икамат · ближайший").assertDoesNotExist()
        compose.onNodeWithText("Не указан").assertDoesNotExist()
        compose.onNodeWithText("ТЕСТОВЫЕ ДАННЫЕ").assertExists()
        compose.onNodeWithContentDescription(
            "Фаджр, Азан 03:14",
        ).assertExists()
        compose.onNodeWithContentDescription(
            "Восход, Азан 05:23",
        ).assertExists()
        compose.onNodeWithText("Расписание недоступно").assertDoesNotExist()
        compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).assertDoesNotExist()
    }

    @Test
    fun approvedProductionScheduleKeepsTechnicalMarkersOffDisplay() {
        val approved = schedule().copy(
            mosqueId = "second-cathedral-mosque-ulyanovsk",
            mosqueName = "Вторая Соборная мечеть Ульяновска",
            locality = "Ульяновск, ул. Дзержинского, 18А",
            diagnostics = schedule().diagnostics?.copy(dataClassification = "production"),
        )
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(approved),
                bootstrapState = MutableStateFlow(SnapshotBootstrapState.Ready(approved.snapshotId)),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithText("Вторая Соборная Мечеть").assertIsDisplayed()
        compose.onNodeWithText("Ульяновск").assertIsDisplayed()
        compose.onNodeWithText("УТВЕРЖДЁННЫЕ ДАННЫЕ").assertDoesNotExist()
        compose.onNodeWithText("ТЕСТОВЫЕ ДАННЫЕ").assertDoesNotExist()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun mosqueSettingsChangeOnlyLocalDisplayedNameAndAddress() {
        val approved = schedule().copy(
            mosqueId = "second-cathedral-mosque-ulyanovsk",
            mosqueName = "Вторая Соборная мечеть Ульяновска",
            locality = "Ульяновск, ул. Дзержинского, 18А",
            diagnostics = schedule().diagnostics?.copy(dataClassification = "production"),
        )
        val preferences = FakeOperatorPreferencesRepository()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(approved),
                bootstrapState = MutableStateFlow(SnapshotBootstrapState.Ready(approved.snapshotId)),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        openSettingsDestination(SettingsDestination.MOSQUE)
        compose.onNodeWithTag(SettingsDestination.MOSQUE.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithTag(SETTINGS_MOSQUE_NAME_FIELD_TAG)
            .assertIsFocused()
            .performTextReplacement("Мечеть Аль-Ихлас")
        compose.onNodeWithTag(SETTINGS_MOSQUE_NAME_FIELD_TAG)
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_MOSQUE_ADDRESS_FIELD_TAG)
            .assertIsFocused()
            .performTextReplacement("ул. Мира, 10")
        compose.onNodeWithTag(SETTINGS_MOSQUE_ADDRESS_FIELD_TAG)
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_MOSQUE_IDENTITY_SAVE_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.onNodeWithTag(SETTINGS_MOSQUE_IDENTITY_SAVE_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }

        compose.onNodeWithText("Мечеть Аль-Ихлас").assertIsDisplayed()
        compose.onNodeWithText("ул. Мира, 10").assertIsDisplayed()
        assertEquals("second-cathedral-mosque-ulyanovsk", approved.mosqueId)
        assertEquals("Europe/Ulyanovsk", approved.timezoneId)
        assertEquals("Вторая Соборная мечеть Ульяновска", approved.mosqueName)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun mosqueSettingsKeepsLocalOnlyNoteAndReadOnlyContextAboveActions() {
        val approved = schedule().copy(
            mosqueId = "second-cathedral-mosque-ulyanovsk",
            mosqueName = "Вторая Соборная мечеть Ульяновска",
            locality = "Ульяновск",
            diagnostics = schedule().diagnostics?.copy(dataClassification = "production"),
        )
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(approved),
                bootstrapState = MutableStateFlow(SnapshotBootstrapState.Ready(approved.snapshotId)),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        openSettingsDestination(SettingsDestination.MOSQUE)

        var headingFontSize = 0f
        var headingLineHeight = 0f
        var headingLineCount = 0
        var headingEllipsized = true
        compose.onNode(
            hasText("Мечеть и местоположение") and
                SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit),
        ).assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            assertTrue(action(results))
            val result = results.single()
            headingFontSize = result.layoutInput.style.fontSize.value
            headingLineHeight = result.layoutInput.style.lineHeight.value
            headingLineCount = result.lineCount
            headingEllipsized = result.isLineEllipsized(0)
        }
        val note = compose.onNodeWithText(
            "Пустое поле использует утверждённое значение. Эти поля меняют только подписи на этом телевизоре.",
        ).assertIsDisplayed().getUnclippedBoundsInRoot()
        var contextLineCount = 0
        var contextLineHeight = Float.NaN
        var contextEllipsized = true
        val readOnlyContextNode = compose.onNodeWithText(
            "Источник: Ульяновск\nЧасовой пояс: Europe/Ulyanovsk (только чтение)",
        ).assertIsDisplayed()
        readOnlyContextNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            assertTrue(action(results))
            val result = results.single()
            contextLineCount = result.lineCount
            contextLineHeight = result.layoutInput.style.lineHeight.value
            contextEllipsized = (0 until result.lineCount).any(result::isLineEllipsized)
        }
        val readOnlyContext = readOnlyContextNode.getUnclippedBoundsInRoot()
        val save = compose.onNodeWithTag(SETTINGS_MOSQUE_IDENTITY_SAVE_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertEquals(1, headingLineCount)
        assertFalse(headingEllipsized)
        assertTrue("Compact Mosque heading font was ${headingFontSize}sp", headingFontSize <= 30f)
        assertTrue("Compact Mosque heading line was ${headingLineHeight}sp", headingLineHeight <= 36f)
        assertEquals(2, contextLineCount)
        assertFalse(contextEllipsized)
        assertTrue(
            "Compact read-only context line was ${contextLineHeight}sp",
            contextLineHeight.isFinite() && contextLineHeight <= 18f,
        )
        assert(note.bottom <= readOnlyContext.top)
        assert(readOnlyContext.bottom <= save.top)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun mosqueSettingsOpensDeviceScopedCanonicalCitySearch() {
        val approved = schedule().copy(
            mosqueId = "second-cathedral-mosque-ulyanovsk",
            mosqueName = "Вторая Соборная мечеть Ульяновска",
            locality = "Ульяновск, ул. Дзержинского, 18А",
        )
        val setupState = MutableStateFlow(DeviceSetupUiState())
        val setupController = object : DeviceSetupController {
            override val state = setupState

            override fun onQueryChanged(query: String) {
                setupState.value = setupState.value.copy(query = query)
            }

            override fun retrySearch() = Unit
            override fun selectCity(city: ru.namaztime.tv.sync.CanonicalCityCandidate) = Unit
            override fun retryScheduleChoices() = Unit
            override fun selectScheduleChoice(choice: ru.namaztime.tv.sync.DeviceScheduleChoice) = Unit
            override fun retryScheduleChoiceRequest() = Unit
            override fun backToSearch() = Unit
            override fun resetAfterExit() = Unit
        }
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(approved),
                bootstrapState = MutableStateFlow(SnapshotBootstrapState.Ready(approved.snapshotId)),
                deviceSetupController = setupController,
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        openSettingsDestination(SettingsDestination.MOSQUE)
        compose.onNodeWithTag(SettingsDestination.MOSQUE.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithTag(SETTINGS_MOSQUE_NAME_FIELD_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_MOSQUE_ADDRESS_FIELD_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_MOSQUE_IDENTITY_SAVE_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_DEVICE_SETUP_ACTION_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }

        compose.onNodeWithTag(DEVICE_SETUP_SCREEN_TAG).assertIsDisplayed()
        compose.onNodeWithTag(DEVICE_SETUP_SEARCH_FIELD_TAG).assertIsFocused()
        compose.onNodeWithText("Ульяновск").assertIsDisplayed()
        assertEquals(approved.snapshotId, schedule().snapshotId)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun successfulPreviewActivationReturnsToDisplayWithSelectedCity() {
        val original = schedule().copy(
            mosqueId = "second-cathedral-mosque-ulyanovsk",
            locality = "Ульяновск",
        )
        val selectedSchedule = original.copy(
            snapshotId = "synthetic-debug-active-omsk",
            mosqueId = "synthetic-debug-mosque-omsk",
            mosqueName = "Демо-организация Омск №1",
            locality = "Омск",
            timezoneId = "Asia/Omsk",
            authorityName = "Демо-организация Омск №1",
            diagnostics = original.diagnostics?.copy(
                dataClassification = "synthetic",
                approvalStatus = "proposal",
            ),
        )
        val repository = FakePrayerScheduleRepository(original)
        val city = setupOmskCity()
        val choice = setupOmskChoice()
        val setupState = MutableStateFlow(
            DeviceSetupUiState(
                query = "Омск",
                step = DeviceSetupStep.PREVIEW,
                search = CitySearchUiState.Results(listOf(city)),
                selectedCity = city,
                choices = ScheduleChoicesUiState.Available(
                    DeviceCityScheduleChoiceSet(
                        revisionId = "synthetic-debug-revision-v1",
                        revisionState = "staged",
                        status = "available",
                        automaticResolutionStatus = "resolved",
                        automaticResolutionReason = "resolved",
                        selectionRequired = false,
                        date = LocalDate.parse("2026-08-20"),
                        city = city,
                        choices = listOf(choice),
                        requestAllowed = false,
                    ),
                ),
                submission = ScheduleChoiceSubmissionUiState.Preview(
                    choice = choice,
                    schedule = requireNotNull(choice.localPreview),
                ),
            ),
        )
        val setupController = object : DeviceSetupController {
            override val state = setupState
            override fun onQueryChanged(query: String) = Unit
            override fun retrySearch() = Unit
            override fun selectCity(city: CanonicalCityCandidate) = Unit
            override fun retryScheduleChoices() = Unit
            override fun selectScheduleChoice(choice: DeviceScheduleChoice) = Unit
            override fun retryScheduleChoiceRequest() = Unit
            override fun activatePreview() {
                repository.setSchedule(selectedSchedule)
                setupState.value = setupState.value.copy(
                    activation = ScheduleActivationUiState.Activated(choice),
                )
            }
            override fun backToSearch() = Unit
            override fun resetAfterExit() {
                setupState.value = DeviceSetupUiState()
            }
        }
        val preferences = FakeOperatorPreferencesRepository(
            initialPreferences = OperatorPreferences(
                mosquePresentationIdentity =
                    ru.namaztime.tv.repository.OperatorMosquePresentationIdentity(
                        displayName = "Старое имя",
                        displayAddress = "Ульяновск",
                    ),
            ),
        )
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = repository,
                bootstrapState = MutableStateFlow(SnapshotBootstrapState.Ready(original.snapshotId)),
                deviceSetupController = setupController,
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        openSettingsDestination(SettingsDestination.MOSQUE)
        compose.onNodeWithTag(SettingsDestination.MOSQUE.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithTag(SETTINGS_MOSQUE_NAME_FIELD_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_MOSQUE_ADDRESS_FIELD_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_MOSQUE_IDENTITY_SAVE_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_DEVICE_SETUP_ACTION_TAG).performKeyInput {
            pressKey(Key.Enter)
        }
        compose.onNodeWithTag(DEVICE_SETUP_ACTIVATE_PREVIEW_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()

        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithText("Омск").assertIsDisplayed()
        compose.onNodeWithText("Демо-организация Омск №1").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun bothLayoutsRestoreIqamahOnlyWhenTheNewMosqueDayHasData() {
        val base = scheduleWithApprovedDhuhr()
        val local = base.copy(iqamahRules = listOf(base.iqamahRules.single().copy(validFrom = "2026-08-20")))
        val now = mutableStateOf(Instant.parse("2026-08-19T19:59:59Z"))
        val layout = mutableStateOf(ru.namaztime.tv.repository.ScheduleLayoutMode.STANDARD)
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvTheme {
                ConnectedDisplayContent(
                    schedule = local, currentInstant = now.value,
                    bootstrapState = SnapshotBootstrapState.Ready(local.snapshotId),
                    campaignEngine = CampaignEngine(), qrCodeGenerator = QrCodeGenerator(),
                    operatorPreferences = OperatorPreferences(scheduleLayoutMode = layout.value),
                    onOpenSettings = {},
                )
            }
        }
        for (mode in ru.namaztime.tv.repository.ScheduleLayoutMode.entries) {
            compose.runOnIdle {
                layout.value = mode
                now.value = Instant.parse("2026-08-19T19:59:59Z")
            }
            compose.onNodeWithText("Икамат").assertDoesNotExist()
            compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertDoesNotExist()
            compose.onNodeWithText("ТЕСТОВЫЕ ДАННЫЕ").assertIsDisplayed()
            compose.runOnIdle { now.value = now.value.plusSeconds(1) }
            compose.onNodeWithText("Икамат").assertIsDisplayed()
            if (mode == ru.namaztime.tv.repository.ScheduleLayoutMode.STANDARD) {
                compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertIsDisplayed()
            }
            compose.runOnIdle { now.value = Instant.parse("2026-08-21T19:59:59Z") }
            compose.onNodeWithText("Обновите расписание").assertIsDisplayed()
            compose.onNodeWithTag(COUNTDOWN_TEST_TAG).assertDoesNotExist()
            compose.runOnIdle { now.value = now.value.plusSeconds(1) }
            compose.onNodeWithText("Сегодня 2026-08-22", substring = true).assertIsDisplayed()
            compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun redesignedDisplayExposesBrandPrayerAndIqamahVisualAnchors() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(scheduleWithApprovedDhuhr()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithTag("brand-pill").assertIsDisplayed()
        compose.onNodeWithText("NamazTime").assertIsDisplayed()
        listOf("fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha").forEach { prayer ->
            compose.onNodeWithTag("prayer-icon-$prayer", useUnmergedTree = true).assertExists()
        }
        compose.onNodeWithTag("iqamah-icon").assertIsDisplayed()

        val sunriseTimeArea = compose.onNodeWithTag("prayer-time-area-sunrise", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val sunriseValue = compose.onNodeWithTag("sunrise-centered-time", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertEquals(
            (sunriseTimeArea.left + sunriseTimeArea.right) / 2f,
            (sunriseValue.left + sunriseValue.right) / 2f,
        )
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun displayCompositionMatchesTheReferenceProportions() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(scheduleWithApprovedDhuhr()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        val root = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val composition = compose.onNodeWithTag("reference-display-composition")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val next = compose.onNodeWithTag(NEXT_EVENT_CARD_TAG).getUnclippedBoundsInRoot()
        val clock = compose.onNodeWithTag(LOCAL_CLOCK_CARD_TAG).getUnclippedBoundsInRoot()
        val prayers = compose.onNodeWithTag(PRAYER_LIST_CARD_TAG).getUnclippedBoundsInRoot()
        val strip = compose.onNodeWithTag(IQAMAH_STRIP_TAG).getUnclippedBoundsInRoot()

        val rootWidth = root.right - root.left
        val rootHeight = root.bottom - root.top
        val compositionWidth = composition.right - composition.left
        val leftWidth = next.right - next.left
        val prayerWidth = prayers.right - prayers.left
        val prayerHeight = prayers.bottom - prayers.top
        val nextHeight = next.bottom - next.top
        val clockHeight = clock.bottom - clock.top
        val settings = compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue(compositionWidth >= rootWidth * 0.70f)
        assertTrue(compositionWidth <= rootWidth * 0.76f)
        assertTrue(kotlin.math.abs(leftWidth.value - prayerWidth.value) <= prayerWidth.value * 0.04f)
        assertTrue(nextHeight >= prayerHeight * 0.56f)
        assertTrue(nextHeight <= prayerHeight * 0.62f)
        assertTrue(clockHeight >= prayerHeight * 0.36f)
        assertTrue(clockHeight <= prayerHeight * 0.42f)
        assertEquals(composition.left, strip.left)
        assertEquals(composition.right, strip.right)
        assertTrue(kotlin.math.abs((settings.right - settings.left).value - (settings.bottom - settings.top).value) <= 2f)
        val settingsWidth = settings.right - settings.left
        val settingsRightMargin = root.right - settings.right
        val settingsTopMargin = settings.top - root.top
        assertTrue(settingsWidth >= rootWidth * 0.039f)
        assertTrue(settingsWidth <= rootWidth * 0.044f)
        assertTrue(settingsRightMargin >= rootWidth * 0.018f)
        assertTrue(settingsRightMargin <= rootWidth * 0.029f)
        assertTrue(settingsTopMargin >= rootHeight * 0.041f)
        assertTrue(settingsTopMargin <= rootHeight * 0.055f)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun referenceDecorativeAnchorsRemainVisibleAndSemantic() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    scheduleWithApprovedDhuhr().copy(locality = "Ульяновск, ул. Дзержинского, 18А"),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithTag("mosque-location-ornament").assertIsDisplayed()
        compose.onNodeWithTag("next-event-ornament-divider").assertIsDisplayed()
        compose.onNodeWithTag("clock-ornament-divider").assertIsDisplayed()
        compose.onNodeWithTag(NEXT_EVENT_WATERMARK_TAG, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(BOTTOM_STRIP_ORNAMENT_TAG, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("calendar-icon", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Настройки").assertIsFocused()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun nextPrayerLanternClearsPrayerTitleWithoutObscuringLongTitle() {
        assertLanternClearsPrayerTitle()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun nextPrayerLanternClearsPrayerTitleAt720p() {
        assertLanternClearsPrayerTitle()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun nextPrayerLanternClearsPrayerTitleAt4kDensity() {
        assertLanternClearsPrayerTitle()
    }

    private fun assertLanternClearsPrayerTitle() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    schedule().copy(campaigns = listOf(campaign())),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = Clock.fixed(
                    Instant.parse("2026-08-19T19:00:00Z"),
                    ZoneOffset.UTC,
                ),
                tickIntervalMillis = null,
            )
        }

        val card = compose.onNodeWithTag(NEXT_EVENT_CARD_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val watermark = compose.onNodeWithTag(NEXT_EVENT_WATERMARK_TAG, useUnmergedTree = true)
            .assertExists()
            .getUnclippedBoundsInRoot()
        val longTitle = compose.onNodeWithTag(NEXT_EVENT_NAME_TAG)
            .assertIsDisplayed()
            .assertTextEquals("Фаджр · завтра")
            .getUnclippedBoundsInRoot()

        assertTrue(watermark.left > card.left && watermark.top >= card.top)
        assertTrue(watermark.right <= longTitle.left && watermark.bottom < card.bottom)
        assertTrue(watermark.right - watermark.left >= 18.dp)
        assertTrue(longTitle.left >= card.left && longTitle.right <= card.right)
        assertTrue(longTitle.top >= card.top && longTitle.bottom <= card.bottom)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun qrCompositionKeepsTheFullEightDigitClockRegion() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    schedule().copy(campaigns = listOf(campaign())),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        val clockCard = compose.onNodeWithTag(LOCAL_CLOCK_CARD_TAG).getUnclippedBoundsInRoot()
        val clockValue = compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG, useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue(clockValue.right - clockValue.left >= 148.dp)
        assertTrue(clockValue.left >= clockCard.left && clockValue.right <= clockCard.right)
    }

    @Test
    fun originalImageBackgroundAssetsArePackagedForOfflineSelection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val goldenDusk = context.resources.getIdentifier(
            "tv_background_golden_dusk",
            "drawable",
            context.packageName,
        )
        val blueHour = context.resources.getIdentifier(
            "tv_background_blue_hour",
            "drawable",
            context.packageName,
        )
        val luminousDusk = context.resources.getIdentifier(
            "tv_background_luminous_dusk",
            "drawable",
            context.packageName,
        )

        assertTrue("golden dusk image resource must be packaged", goldenDusk != 0)
        assertTrue("blue hour image resource must be packaged", blueHour != 0)
        assertTrue("luminous dusk image resource must be packaged", luminousDusk != 0)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun appearanceCanSwitchThePersistedOfflineImageBackground() {
        val preferences = FakeOperatorPreferencesRepository()
        compose.setContentWithImmediateSchedulePreparation { NamazTvApp(preferences) }

        compose.onNodeWithTag("$TV_BACKGROUND_STYLE_TAG_PREFIX${ru.namaztime.tv.repository.DEFAULT_BACKGROUND_STYLE_ID}")
            .assertIsDisplayed()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        repeat(SettingsDestination.APPEARANCE.ordinal) { index ->
            compose.onNodeWithTag(SettingsDestination.entries[index].navigationTestTag)
                .performKeyInput { pressKey(Key.DirectionDown) }
        }
        compose.onNodeWithTag(SettingsDestination.APPEARANCE.navigationTestTag)
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(
            "$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX${ru.namaztime.tv.repository.DEFAULT_BACKGROUND_STYLE_ID}",
        ).performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle {
            assertEquals(ru.namaztime.tv.repository.DEFAULT_BACKGROUND_STYLE_ID, preferences.currentPreferences.backgroundStyleId)
        }
        val preview = appStringsFor(
            ApplicationProvider.getApplicationContext(), AppLanguage.RUSSIAN,
        ).get(TvBackgroundStyle.BLUE_HOUR.labelRes)
        compose.onNode(
            hasContentDescription(preview) and hasAnyAncestor(hasTestTag(SETTINGS_BACKGROUND_SELECTED_PREVIEW_TAG)),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        compose.onNodeWithTag(
            "$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX${ru.namaztime.tv.repository.BLUE_HOUR_BACKGROUND_STYLE_ID}",
        )
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }

        compose.onNodeWithTag("$TV_BACKGROUND_STYLE_TAG_PREFIX${ru.namaztime.tv.repository.BLUE_HOUR_BACKGROUND_STYLE_ID}")
            .assertIsDisplayed()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun appearanceShowsBuiltInPreviewsAndCustomPicker() {
        compose.setContentWithImmediateSchedulePreparation { NamazTvApp(FakeOperatorPreferencesRepository()) }

        openSettingsDestination(SettingsDestination.APPEARANCE)
        compose.onNodeWithTag(SETTINGS_BACKGROUND_SELECTED_PREVIEW_TAG).assertIsDisplayed()
        compose.onNodeWithTag(SETTINGS_BACKGROUND_FILMSTRIP_TAG).assertIsDisplayed()
        compose.onNodeWithTag(SettingsDestination.APPEARANCE.navigationTestTag)
            .performKeyInput { pressKey(Key.DirectionRight) }
        val builtInStyles = ru.namaztime.tv.repository.BUILT_IN_BACKGROUND_STYLE_IDS.toList()
        builtInStyles.forEachIndexed { index, styleId ->
            compose.onNodeWithTag("$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX$styleId")
                .assertIsDisplayed()
                .assertIsFocused()
            if (index < builtInStyles.lastIndex) {
                compose.onNodeWithTag("$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX$styleId")
                    .performKeyInput { pressKey(Key.DirectionRight) }
            }
        }
        compose.onNodeWithTag("$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX${builtInStyles.last()}")
            .performKeyInput { repeat(4) { pressKey(Key.DirectionLeft) } }
        builtInStyles.take(builtInStyles.size - 4).asReversed().forEachIndexed { index, styleId ->
            compose.onNodeWithTag("$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX$styleId")
                .assertIsDisplayed()
                .assertIsFocused()
            if (index < builtInStyles.size - 5) {
                compose.onNodeWithTag("$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX$styleId")
                    .performKeyInput { pressKey(Key.DirectionLeft) }
            }
        }
        compose.onNodeWithTag(
            "$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX${ru.namaztime.tv.repository.CUSTOM_BACKGROUND_STYLE_ID}",
        ).assertDoesNotExist()
        compose.onNodeWithTag("$SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX${builtInStyles.first()}")
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG).assertIsFocused()
    }

    @Test
    fun missingCustomBackgroundFallsBackToPackagedDefault() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                FakeOperatorPreferencesRepository(
                    initialPreferences = OperatorPreferences(
                        backgroundStyleId = ru.namaztime.tv.repository.CUSTOM_BACKGROUND_STYLE_ID,
                    ),
                ),
            )
        }

        compose.onNodeWithTag(
            "$TV_BACKGROUND_STYLE_TAG_PREFIX${ru.namaztime.tv.repository.DEFAULT_BACKGROUND_STYLE_ID}",
        ).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun activeCampaignFits1080pDensity() {
        assertActiveCampaignFitsDisplay()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun activeCampaignFits720p() {
        assertActiveCampaignFitsDisplay()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun activeCampaignFits4kDensity() {
        assertActiveCampaignFitsDisplay()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun acceptedLongQrMessageIsFullyVisibleWithoutEllipsisAt1080pDensity() {
        assertLongQrMessageIsFullyVisible()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun acceptedLongQrMessageIsFullyVisibleWithoutEllipsisAt720p() {
        assertLongQrMessageIsFullyVisible()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun acceptedLongQrMessageIsFullyVisibleWithoutEllipsisAt4kDensity() {
        assertLongQrMessageIsFullyVisible()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun activeCampaignMatchesCanonicalMainDisplayAnchors() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    scheduleWithApprovedDhuhr().copy(campaigns = listOf(campaign())),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        assertReferenceBounds(MAIN_DISPLAY_COMPOSITION_TAG, 102f, 27f, 858f, 513f)
        assertReferenceBounds(NEXT_EVENT_CARD_TAG, 102f, 119f, 366f, 309f)
        assertReferenceBounds(LOCAL_CLOCK_CARD_TAG, 102f, 316f, 366f, 448f)
        assertReferenceBounds(PRAYER_LIST_CARD_TAG, 373f, 119f, 636f, 448f)
        assertReferenceBounds(IQAMAH_STRIP_TAG, 102f, 461f, 636f, 513f)
        assertReferenceBounds(QR_CAMPAIGN_PANEL_TAG, 643f, 119f, 858f, 513f)

        val prayerCard = compose.onNodeWithTag(PRAYER_LIST_CARD_TAG).getUnclippedBoundsInRoot()
        val highlight = compose.onNodeWithTag("${PRAYER_ROW_TEST_TAG_PREFIX}asr")
            .getUnclippedBoundsInRoot()
        assertTrue(highlight.left - prayerCard.left <= 6.dp)
        assertTrue(prayerCard.right - highlight.right <= 6.dp)

        val nextCard = compose.onNodeWithTag(NEXT_EVENT_CARD_TAG).getUnclippedBoundsInRoot()
        val nextLabel = compose.onNodeWithTag(NEXT_EVENT_LABEL_TAG).getUnclippedBoundsInRoot()
        val date = compose.onNodeWithTag(DATE_LABEL_TAG).getUnclippedBoundsInRoot()
        val clockCard = compose.onNodeWithTag(LOCAL_CLOCK_CARD_TAG).getUnclippedBoundsInRoot()
        assertTrue(nextLabel.top - nextCard.top in 14.dp..27.dp)
        assertTrue(date.top - clockCard.top in 10.dp..24.dp)
    }

    private fun assertActiveCampaignFitsDisplay() {
        val campaign = campaign()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    schedule().copy(campaigns = listOf(campaign)),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        val root = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).getUnclippedBoundsInRoot()
        val panel = compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        compose.onNodeWithTag(QR_CODE_IMAGE_TAG).assertIsDisplayed()
        compose.onNodeWithText(campaign.title).assertIsDisplayed()
        compose.onNodeWithText(campaign.subtitle!!).assertIsDisplayed()
        compose.onNodeWithText(campaign.httpsUrl).assertDoesNotExist()
        assert(panel.left >= root.left && panel.right <= root.right)
        listOf("fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha").forEach { prayer ->
            compose.onNodeWithTag("$PRAYER_ROW_TEST_TAG_PREFIX$prayer").assertIsDisplayed()
        }
    }

    private fun assertLongQrMessageIsFullyVisible() {
        val message =
            "Тем же из вас, которые уверовали и расходовали, уготована великая награда."
        val preferences = FakeOperatorPreferencesRepository(
            initialPreferences = OperatorPreferences(
                qrConfiguration = OperatorQrConfiguration(
                    httpsUrl = "https://example.org/sadaqah",
                    title = "На строительство школы",
                    message = message,
                ),
            ),
        )
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithTag(QR_CAMPAIGN_SUBTITLE_TAG)
            .assert(SemanticsMatcher.expectValue(QrSubtitleFullyVisibleKey, true))
        val panel = compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).getUnclippedBoundsInRoot()
        val subtitle = compose.onNodeWithTag(QR_CAMPAIGN_SUBTITLE_TAG).getUnclippedBoundsInRoot()
        assertTrue(subtitle.left >= panel.left && subtitle.right <= panel.right)
        assertTrue(subtitle.top >= panel.top && subtitle.bottom <= panel.bottom)
    }

    @Test
    fun expiredCampaignIsHiddenWithoutBreakingPrayerDisplay() {
        assertCampaignIsSafelyHidden(campaign().copy(endsAt = "2026-08-19T23:00:00Z"))
    }

    @Test
    fun invalidCampaignIsHiddenWithoutBreakingPrayerDisplay() {
        assertCampaignIsSafelyHidden(campaign().copy(httpsUrl = "http://example.org/not-safe"))
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun futureCampaignCanBePreviewedFromDpadSettingsWithoutActivatingOnDisplay() {
        val longMessage =
            "Тем же из вас, которые уверовали и расходовали, уготована великая награда."
        val future = campaign().copy(
            subtitle = longMessage,
            startsAt = "2026-08-21T00:00:00Z",
            endsAt = "2026-08-22T00:00:00Z",
        )
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    schedule().copy(campaigns = listOf(future)),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).assertDoesNotExist()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        repeat(SettingsDestination.CAMPAIGNS.ordinal) {
            compose.onNodeWithTag(SettingsDestination.entries[it].navigationTestTag)
                .performKeyInput { pressKey(Key.DirectionDown) }
        }

        compose.onNodeWithTag(SettingsDestination.CAMPAIGNS.navigationTestTag).assertIsFocused()
        val panel = compose.onNodeWithTag(QR_CAMPAIGN_PREVIEW_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val action = compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        listOf(QR_CODE_IMAGE_TAG, QR_CAMPAIGN_TITLE_TAG, QR_CAMPAIGN_SUBTITLE_TAG).forEach { tag ->
            val child = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assert(child.left >= panel.left && child.right <= panel.right)
            assert(child.top >= panel.top && child.bottom <= panel.bottom)
        }
        compose.onNodeWithText(longMessage).assertIsDisplayed()
        compose.onNodeWithTag(QR_CAMPAIGN_SUBTITLE_TAG)
            .assert(SemanticsMatcher.expectValue(QrSubtitleFullyVisibleKey, true))
        assert(panel.bottom <= action.top)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun qrMessageThatCannotFitShowsValidationAndCannotBeSaved() {
        val firstRejectedWordCount = (1..OperatorQrTextFitPolicy.MAX_INPUT_CODE_POINTS).first {
            OperatorQrTextFitPolicy.fit("Ж ".repeat(it).trim()) == null
        }
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        openSettingsDestination(SettingsDestination.CAMPAIGNS)
        compose.onNodeWithTag(SettingsDestination.CAMPAIGNS.navigationTestTag)
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(SETTINGS_QR_URL_FIELD_TAG)
            .performTextReplacement("https://example.org/sadaqah")
        compose.onNodeWithTag(SETTINGS_QR_MESSAGE_FIELD_TAG)
            .performTextReplacement("Ж ".repeat(firstRejectedWordCount).trim())

        compose.onNodeWithText("Текст слишком длинный для блока QR").assertIsDisplayed()
        compose.onNodeWithTag(SETTINGS_QR_SAVE_TAG).assertIsNotEnabled()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun operatorCanEnterQrLinkPurposeAndMessageThenShowThemOnDisplay() {
        val preferences = FakeOperatorPreferencesRepository()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(scheduleWithApprovedDhuhr()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        openSettingsDestination(SettingsDestination.CAMPAIGNS)
        compose.onNodeWithTag(SettingsDestination.CAMPAIGNS.navigationTestTag)
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(SETTINGS_QR_URL_FIELD_TAG)
            .assertIsFocused()
            .performTextReplacement("https://example.org/sadaqah")
        compose.onNodeWithTag(SETTINGS_QR_TITLE_FIELD_TAG)
            .performTextReplacement("На ремонт мечети")
        compose.onNodeWithTag(SETTINGS_QR_MESSAGE_FIELD_TAG)
            .performTextReplacement("Спешите к благому — садака приносит пользу людям.")
        compose.onNodeWithTag(SETTINGS_QR_MESSAGE_FIELD_TAG).performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_QR_SAVE_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.onNodeWithTag(SETTINGS_QR_SAVE_TAG).performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }

        compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).assertIsDisplayed()
        compose.onNodeWithText("Садака").assertIsDisplayed()
        compose.onNodeWithTag(QR_ORNAMENT_DIVIDER_TAG).assertIsDisplayed()
        compose.onNodeWithTag(QR_ELEGANT_FRAME_TAG).assertIsDisplayed()
        compose.onNodeWithTag("qr-center-brand-badge").assertDoesNotExist()
        compose.onNodeWithTag(QR_BOTTOM_ORNAMENT_TAG).assertDoesNotExist()
        compose.onNodeWithText("На ремонт мечети").assertIsDisplayed()
        compose.onNodeWithText("Спешите к благому — садака приносит пользу людям.")
            .assertIsDisplayed()
        val qrPanel = compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).getUnclippedBoundsInRoot()
        val prayerPanel = compose.onNodeWithTag(PRAYER_LIST_CARD_TAG).getUnclippedBoundsInRoot()
        val strip = compose.onNodeWithTag(IQAMAH_STRIP_TAG).getUnclippedBoundsInRoot()
        assertEquals(prayerPanel.top, qrPanel.top)
        assertEquals(strip.bottom, qrPanel.bottom)
        assert(strip.right <= qrPanel.left)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun iqamahSettingsUseOneMinuteStepsAndOneFixedDhuhrJumuahSetting() {
        val preferences = FakeOperatorPreferencesRepository()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    schedule().copy(
                        iqamahRules = listOf(
                            ru.namaztime.tv.repository.LocalIqamahRule(
                                id = "approved-dhuhr-1315",
                                prayer = "dhuhr",
                                validFrom = "2026-08-19",
                                validTo = "2026-08-21",
                                weekdaysMask = 127,
                                priority = 100,
                                mode = "fixed_time",
                                fixedTime = "13:15",
                                offsetMinutes = null,
                                reason = "synthetic approved policy",
                            ),
                        ),
                    ),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        openSettingsDestination(SettingsDestination.IQAMAH)
        compose.onNodeWithTag(SettingsDestination.IQAMAH.navigationTestTag)
            .assertTextEquals("Икамат")
        compose.onNodeWithText("Пятничный намаз").assertDoesNotExist()
        compose.onNodeWithText("Зухр в пятницу").assertDoesNotExist()
        compose.onNodeWithText("Заменён одним намазом Джума").assertDoesNotExist()
        val expected = mapOf(
            "fajr" to (1 to "03:15"),
            "dhuhr" to (2 to "13:17"),
            "asr" to (3 to "16:48"),
            "maghrib" to (4 to "18:55"),
            "isha" to (5 to "21:03"),
        )
        compose.onNodeWithTag(SettingsDestination.IQAMAH.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }
        expected.entries.forEachIndexed { index, (prayerId, expectation) ->
            val prefix = "$SETTINGS_IQAMAH_FIELD_TAG_PREFIX$prayerId"
            compose.onNodeWithTag("$SETTINGS_IQAMAH_FIELD_TAG_PREFIX$prayerId")
                .assertIsDisplayed()
            compose.onNodeWithTag("$prefix-reset")
                .assertIsFocused()
                .performKeyInput {
                    pressKey(Key.DirectionRight)
                    pressKey(Key.DirectionRight)
                }
            compose.onNodeWithTag("$prefix-increment")
                .assertIsFocused()
                .performKeyInput {
                    repeat(expectation.first) { pressKey(Key.Enter) }
                    pressKey(Key.DirectionLeft)
                    pressKey(Key.DirectionLeft)
                    if (index < expected.size - 1) pressKey(Key.DirectionDown)
                }
        }
        compose.onNodeWithTag("${SETTINGS_IQAMAH_FIELD_TAG_PREFIX}isha-reset").performKeyInput {
            pressKey(Key.DirectionDown)
        }
        compose.onNodeWithTag(SETTINGS_IQAMAH_SAVE_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.onNodeWithTag(SETTINGS_IQAMAH_SAVE_TAG).performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }

        expected.forEach { (prayerId, expectation) ->
            compose.onNodeWithTag("$PRAYER_ROW_TEST_TAG_PREFIX$prayerId")
                .assertTextContains(expectation.second)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun compactIqamahEditorFitsAt720p() = assertCompactIqamahEditorFits()

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun compactIqamahEditorFitsAt1080pDensity() = assertCompactIqamahEditorFits()

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun compactIqamahEditorFitsAt4kDensity() = assertCompactIqamahEditorFits()

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun compactIqamahEnglishScheduleLabelsStaySingleLine() {
        setIqamahSettingsContent(
            FakeOperatorPreferencesRepository(
                initialPreferences = OperatorPreferences(languageTag = "en"),
            ),
        )
        openSettingsDestination(SettingsDestination.IQAMAH)

        compose.onNodeWithText("Configure iqamah times").assertIsDisplayed()
        compose.onNodeWithText("Use schedule · 13:15").assertIsDisplayed()
        OPERATOR_IQAMAH_PRAYER_IDS.forEach { prayerId ->
            compose.onNodeWithTag(
                "$SETTINGS_IQAMAH_FIELD_TAG_PREFIX${prayerId}-schedule-label",
                useUnmergedTree = true,
            ).assert(SemanticsMatcher.expectValue(IqamahScheduleLabelFullyVisibleKey, true))
        }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun everyIqamahControlIsDpadReachableWithoutUsingOrderAsAnAction() {
        setIqamahSettingsContent()
        openSettingsDestination(SettingsDestination.IQAMAH)
        compose.onNodeWithTag(SettingsDestination.IQAMAH.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }

        OPERATOR_IQAMAH_PRAYER_IDS.forEachIndexed { index, prayerId ->
            val prefix = "$SETTINGS_IQAMAH_FIELD_TAG_PREFIX$prayerId"
            compose.onNodeWithTag("$prefix-reset").assertIsFocused().performKeyInput {
                pressKey(Key.DirectionRight)
            }
            compose.onNodeWithTag("$prefix-decrement").assertIsFocused().performKeyInput {
                pressKey(Key.DirectionRight)
            }
            compose.onNodeWithTag("$prefix-increment").assertIsFocused().performKeyInput {
                pressKey(Key.DirectionLeft)
                pressKey(Key.DirectionLeft)
                if (index < OPERATOR_IQAMAH_PRAYER_IDS.lastIndex) pressKey(Key.DirectionDown)
            }
        }

        compose.onNodeWithTag("${SETTINGS_IQAMAH_FIELD_TAG_PREFIX}isha-reset")
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_IQAMAH_SAVE_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG).assertIsFocused()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun iqamahResetClearsOnlySelectedLocalOverridesBeforeSave() {
        val initial = OperatorIqamahConfiguration(
            fajrOffsetMinutes = 7,
            dhuhrFixedTimeMinutes = 13 * 60 + 20,
            asrOffsetMinutes = 9,
            maghribOffsetMinutes = 4,
            ishaOffsetMinutes = 11,
        )
        val preferences = FakeOperatorPreferencesRepository(
            initialPreferences = OperatorPreferences(iqamahConfiguration = initial),
        )
        setIqamahSettingsContent(preferences)
        openSettingsDestination(SettingsDestination.IQAMAH)
        compose.onNodeWithTag(SettingsDestination.IQAMAH.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithTag("${SETTINGS_IQAMAH_FIELD_TAG_PREFIX}fajr-reset")
            .assertIsFocused()
            .performKeyInput {
                pressKey(Key.Enter)
                pressKey(Key.DirectionDown)
            }
        compose.onNodeWithTag("${SETTINGS_IQAMAH_FIELD_TAG_PREFIX}dhuhr-reset")
            .assertIsFocused()
            .performKeyInput {
                pressKey(Key.Enter)
                repeat(4) { pressKey(Key.DirectionDown) }
            }
        compose.onNodeWithTag(SETTINGS_IQAMAH_SAVE_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()

        assertEquals(
            initial.copy(fajrOffsetMinutes = null, dhuhrFixedTimeMinutes = null),
            preferences.currentPreferences.iqamahConfiguration,
        )
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun iqamahPlusMinusUseOneMinuteAndResetRestoresScheduleState() {
        setIqamahSettingsContent()
        openSettingsDestination(SettingsDestination.IQAMAH)
        val prefix = "${SETTINGS_IQAMAH_FIELD_TAG_PREFIX}fajr"
        compose.onNodeWithTag(SettingsDestination.IQAMAH.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithTag("$prefix-reset").performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithTag("$prefix-increment").assertIsFocused().performKeyInput {
            pressKey(Key.Enter)
            pressKey(Key.DirectionLeft)
        }
        compose.onNodeWithTag("$prefix-value").assertTextEquals("+1 мин")
        compose.onNodeWithTag("$prefix-decrement").assertIsFocused().performKeyInput {
            pressKey(Key.Enter)
            pressKey(Key.DirectionLeft)
        }
        compose.onNodeWithTag("$prefix-value").assertTextEquals("+0 мин")
        compose.onNodeWithTag("$prefix-reset")
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
            .assertIsSelected()
        compose.onNodeWithTag("$prefix-value").assertTextEquals("—")
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun appearanceTransparencyIsReachableByDpadAndPersisted() {
        val preferences = FakeOperatorPreferencesRepository(
            initialPreferences = OperatorPreferences(lastSettingsDestination = "appearance"),
        )
        setImageSelectionContent(
            preferences, FakeOperatorImageAssetImporter(OperatorImageImportResult.Imported),
        )
        openPersistedSettingsDestination(SettingsDestination.APPEARANCE)
        compose.onNodeWithTag(SettingsDestination.APPEARANCE.navigationTestTag)
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag("${SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX}golden_dusk")
            .performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithTag(SCHEDULE_BLOCK_TRANSPARENCY_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitForIdle()
        assertEquals(25, preferences.currentPreferences.scheduleBlockTransparency)
        compose.onNodeWithText("Прозрачность блоков: 25%").assertIsDisplayed()
        compose.onNodeWithTag(SCHEDULE_BLOCK_TRANSPARENCY_TAG)
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("${SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX}golden_dusk")
            .assertIsFocused()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun lateBackgroundSelectionDoesNotImportAfterPreferenceReadFailure() =
        assertImageCallbackReadGuard(OperatorImageSlot.BACKGROUND, finishStartedImport = false)

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun lateDonationSelectionDoesNotImportAfterPreferenceReadFailure() =
        assertImageCallbackReadGuard(OperatorImageSlot.DONATION, finishStartedImport = false)

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun completedBackgroundImportDoesNotWritePreferencesAfterReadFailure() =
        assertImageCallbackReadGuard(OperatorImageSlot.BACKGROUND, finishStartedImport = true)

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun completedDonationImportDoesNotWritePreferencesAfterReadFailure() =
        assertImageCallbackReadGuard(OperatorImageSlot.DONATION, finishStartedImport = true)

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun lateIqamahSaveDoesNotWriteAfterPreferenceReadFailure() {
        val initial = OperatorPreferences(
            lastSettingsDestination = SettingsDestination.IQAMAH.route,
            iqamahConfiguration = OperatorIqamahConfiguration(fajrOffsetMinutes = 17),
        )
        val preferences = FakeOperatorPreferencesRepository(initialPreferences = initial)
        val readState = MutableStateFlow<OperatorPreferencesReadState>(OperatorPreferencesReadState.Ready(initial))
        val controller = object : OperatorPreferencesReadController {
            override val state = readState
            override fun retryRead() = Unit
        }
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(scheduleWithApprovedDhuhr()),
                bootstrapState = flowOf(SnapshotBootstrapState.Ready(schedule().snapshotId)),
                clock = fixedClock,
                tickIntervalMillis = null,
                operatorPreferencesController = controller,
            )
        }
        openPersistedSettingsDestination(SettingsDestination.IQAMAH)
        val field = "${SETTINGS_IQAMAH_FIELD_TAG_PREFIX}fajr"
        compose.onNodeWithTag("$field-increment")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag("$field-value").assertTextEquals("+18 мин")
        assertEquals(initial, preferences.currentPreferences)
        var delayedSave: (() -> Boolean)? = null
        compose.onNodeWithTag(SETTINGS_IQAMAH_SAVE_TAG)
            .performSemanticsAction(SemanticsActions.OnClick) { delayedSave = it }

        compose.runOnIdle { readState.value = OperatorPreferencesReadState.ReadError(initial) }
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
        compose.runOnIdle { requireNotNull(delayedSave).invoke() }
        compose.waitForIdle()

        assertEquals(initial, preferences.currentPreferences)
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun lateMediaPermissionResultDoesNotQueryOrImportAfterPreferenceReadFailure() {
        val initial = OperatorPreferences(lastSettingsDestination = SettingsDestination.APPEARANCE.route)
        val preferences = FakeOperatorPreferencesRepository(initialPreferences = initial)
        val readState = MutableStateFlow<OperatorPreferencesReadState>(OperatorPreferencesReadState.Ready(initial))
        val controller = object : OperatorPreferencesReadController {
            override val state = readState
            override fun retryRead() = Unit
        }
        var permissionRequestCode: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                assertTrue(contract is ActivityResultContracts.RequestPermission)
                permissionRequestCode = requestCode
            }
        }
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val environment = object : OperatorImageSelectionEnvironment {
            override fun capabilities() = OperatorImageSelectionCapabilities(
                sdkInt = 35,
                television = true,
                openDocumentResolvable = false,
                photoPickerAvailable = false,
                mediaReadPermissionGranted = false,
            )

            override fun permissionName(permission: OperatorImageReadPermission) =
                "synthetic.permission.${permission.name}"
        }
        var catalogQueries = 0
        val catalog = object : OperatorMediaImageCatalog {
            override suspend fun loadPage(offset: Int, limit: Int): OperatorMediaImagePage {
                catalogQueries++
                return FakeOperatorMediaImageCatalog.loadPage(offset, limit)
            }
        }
        val importer = FakeOperatorImageAssetImporter(OperatorImageImportResult.Imported)
        compose.setContentWithImmediateSchedulePreparation {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                NamazTvApp(
                    operatorPreferencesRepository = preferences,
                    prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                    bootstrapState = flowOf(SnapshotBootstrapState.Ready(schedule().snapshotId)),
                    clock = fixedClock,
                    tickIntervalMillis = null,
                    imageSelectionEnvironment = environment,
                    imageAssetImporter = importer,
                    mediaImageCatalog = catalog,
                    operatorPreferencesController = controller,
                )
            }
        }
        openPersistedSettingsDestination(SettingsDestination.APPEARANCE)
        compose.onNodeWithTag(SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            // Deliver before recomposition clears the pending slot: the callback
            // must check the controller's current value, not captured UI state.
            readState.value = OperatorPreferencesReadState.ReadError(initial)
            assertTrue(registry.dispatchResult(requireNotNull(permissionRequestCode), true))
        }
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
        assertEquals(0, catalogQueries)
        assertTrue(importer.importedSlots.isEmpty())
        assertEquals(initial, preferences.currentPreferences)
        compose.onNodeWithTag(OPERATOR_IMAGE_FEEDBACK_TAG).assertDoesNotExist()

        compose.runOnIdle { readState.value = OperatorPreferencesReadState.Ready(initial) }
        compose.onNodeWithTag(SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG).assertIsDisplayed()
        compose.onNodeWithTag(MEDIA_IMAGE_PICKER_TAG).assertDoesNotExist()
        assertEquals(0, catalogQueries)
        assertTrue(importer.importedSlots.isEmpty())
        assertEquals(initial, preferences.currentPreferences)
    }

    @OptIn(ExperimentalTestApi::class)
    private fun assertImageCallbackReadGuard(slot: OperatorImageSlot, finishStartedImport: Boolean) {
        val destination = if (slot == OperatorImageSlot.BACKGROUND) SettingsDestination.APPEARANCE else SettingsDestination.DONATION
        val pickerTag = if (slot == OperatorImageSlot.BACKGROUND) SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG else SETTINGS_DONATION_PICKER_TAG
        val initial = OperatorPreferences(lastSettingsDestination = destination.route)
        val preferences = FakeOperatorPreferencesRepository(initialPreferences = initial)
        val readState = MutableStateFlow<OperatorPreferencesReadState>(OperatorPreferencesReadState.Ready(initial))
        val controller = object : OperatorPreferencesReadController {
            override val state = readState
            override fun retryRead() = Unit
        }
        val completion = CompletableDeferred<OperatorImageImportResult>()
        var imports = 0
        val importer = object : OperatorImageAssetImporter {
            override suspend fun import(slot: OperatorImageSlot, uri: Uri): OperatorImageImportResult {
                imports++
                return completion.await()
            }
        }
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = flowOf(SnapshotBootstrapState.Ready(schedule().snapshotId)),
                clock = fixedClock,
                tickIntervalMillis = null,
                imageSelectionEnvironment = FakeOperatorImageSelectionEnvironment,
                imageAssetImporter = importer,
                mediaImageCatalog = FakeOperatorMediaImageCatalog,
                operatorPreferencesController = controller,
            )
        }
        openPersistedSettingsDestination(destination)
        compose.onNodeWithTag(pickerTag).performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.Enter) }
        var delayedSelection: (() -> Boolean)? = null
        compose.onNodeWithTag("${MEDIA_IMAGE_PICKER_ITEM_TAG_PREFIX}1")
            .performSemanticsAction(SemanticsActions.OnClick) { delayedSelection = it }
        if (finishStartedImport) {
            compose.runOnIdle { requireNotNull(delayedSelection).invoke() }
            compose.waitForIdle()
            assertEquals(1, imports)
        }
        compose.runOnIdle { readState.value = OperatorPreferencesReadState.ReadError(initial) }
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
        compose.runOnIdle {
            if (finishStartedImport) completion.complete(OperatorImageImportResult.Imported)
            else requireNotNull(delayedSelection).invoke()
        }
        compose.waitForIdle()
        assertEquals(if (finishStartedImport) 1 else 0, imports)
        assertEquals(initial, preferences.currentPreferences)
        compose.onNodeWithTag(OPERATOR_IMAGE_FEEDBACK_TAG).assertDoesNotExist()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun mediaStoreFallbackImportsBackgroundAndRestoresAppearanceFocus() {
        val preferences = FakeOperatorPreferencesRepository(
            initialPreferences = OperatorPreferences(lastSettingsDestination = "appearance"),
        )
        val importer = FakeOperatorImageAssetImporter(OperatorImageImportResult.Imported)
        setImageSelectionContent(preferences, importer)
        openPersistedSettingsDestination(SettingsDestination.APPEARANCE)
        compose.onNodeWithTag(SettingsDestination.APPEARANCE.navigationTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithTag("${SETTINGS_BACKGROUND_PREVIEW_TAG_PREFIX}golden_dusk")
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag(SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.onNodeWithTag("${MEDIA_IMAGE_PICKER_ITEM_TAG_PREFIX}1")
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()

        compose.onNodeWithText("Изображение выбрано").assertIsDisplayed()
        compose.onNodeWithTag(SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG).assertIsFocused()
        assertEquals(CUSTOM_BACKGROUND_STYLE_ID, preferences.currentPreferences.backgroundStyleId)
        assertEquals(listOf(OperatorImageSlot.BACKGROUND), importer.importedSlots)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun donationImageFailureIsLocalizedAndKeepsTheCurrentChoice() {
        val initial = OperatorPreferences(lastSettingsDestination = "donation")
        val preferences = FakeOperatorPreferencesRepository(
            initialPreferences = initial,
        )
        val importer = FakeOperatorImageAssetImporter(OperatorImageImportResult.TooLarge)
        setImageSelectionContent(preferences, importer)
        openPersistedSettingsDestination(SettingsDestination.DONATION)
        compose.onNodeWithTag(SETTINGS_DONATION_PICKER_TAG)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.onNodeWithTag("${MEDIA_IMAGE_PICKER_ITEM_TAG_PREFIX}1")
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()

        compose.onNodeWithTag(OPERATOR_IMAGE_FEEDBACK_TAG).assertIsDisplayed()
        compose.onNodeWithText("Файл слишком большой").assertExists()
        compose.onNodeWithTag(SETTINGS_DONATION_PICKER_TAG).assertIsFocused()
        assertEquals(
            initial.donationConfiguration.imageStyleId,
            preferences.currentPreferences.donationConfiguration.imageStyleId,
        )
        assertEquals(listOf(OperatorImageSlot.DONATION), importer.importedSlots)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun mediaStorePickerCancelIsSilentAndRestoresTheInvokingFocus() {
        val preferences = FakeOperatorPreferencesRepository(
            initialPreferences = OperatorPreferences(lastSettingsDestination = "appearance"),
        )
        setImageSelectionContent(
            preferences,
            FakeOperatorImageAssetImporter(OperatorImageImportResult.Imported),
        )
        openPersistedSettingsDestination(SettingsDestination.APPEARANCE)
        compose.onNodeWithTag(SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.onNodeWithTag("${MEDIA_IMAGE_PICKER_ITEM_TAG_PREFIX}1")
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithTag(MEDIA_IMAGE_PICKER_CANCEL_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()

        compose.onNodeWithTag(MEDIA_IMAGE_PICKER_TAG).assertDoesNotExist()
        compose.onNodeWithTag(OPERATOR_IMAGE_FEEDBACK_TAG).assertDoesNotExist()
        compose.onNodeWithTag(SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG).assertIsFocused()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun mainDisplayFits720pAndKeepsSettingsFocused() {
        assertResponsiveDisplayIsVisible()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun mainDisplayFits1080pDensityAndKeepsSettingsFocused() {
        assertResponsiveDisplayIsVisible()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun mainDisplayFits4kDensityAndKeepsSettingsFocused() {
        assertResponsiveDisplayIsVisible()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun retentionCycleMovesOnlySafeForegroundAndPreservesFocus() {
        val currentInstant = mutableStateOf(fixedClock.instant())
        val schedule = schedule()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvTheme {
                ConnectedDisplayContent(
                    schedule = schedule,
                    currentInstant = currentInstant.value,
                    bootstrapState = SnapshotBootstrapState.Ready(schedule.snapshotId),
                    campaignEngine = CampaignEngine(),
                    qrCodeGenerator = QrCodeGenerator(),
                    onOpenSettings = {},
                )
            }
        }

        val rootBefore = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG)
            .getUnclippedBoundsInRoot()
        val safeBefore = compose.onNodeWithTag(MAIN_DISPLAY_SAFE_CONTENT_TAG)
            .getUnclippedBoundsInRoot()
        compose.runOnIdle {
            currentInstant.value = currentInstant.value.plusSeconds(600L)
        }
        val rootAfter = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG)
            .getUnclippedBoundsInRoot()
        val safeAfter = compose.onNodeWithTag(MAIN_DISPLAY_SAFE_CONTENT_TAG)
            .getUnclippedBoundsInRoot()

        assertEquals(rootBefore, rootAfter)
        assertEquals(safeBefore.left - 4.dp, safeAfter.left)
        assertEquals(safeBefore.top, safeAfter.top)
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun everyRetentionPositionStaysInside720pSafeFrame() {
        assertEveryRetentionPositionStaysInsideSafeFrame()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun everyRetentionPositionStaysInside1080pDensitySafeFrame() {
        assertEveryRetentionPositionStaysInsideSafeFrame()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun everyRetentionPositionStaysInside4kDensitySafeFrame() {
        assertEveryRetentionPositionStaysInsideSafeFrame()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun acceleratedOfflineWeekRollsLocalDateAndFailsClosedAfterCoverage() {
        val localSchedule = schedule().copy(
            coverageFrom = "2026-08-20",
            coverageTo = "2026-08-26",
            days = (20..26).map { day ->
                LocalPrayerDay(
                    "2026-08-$day",
                    "03:14",
                    "05:23",
                    "12:08",
                    "16:45",
                    "18:51",
                    "20:58",
                )
            },
        )
        val currentInstant = mutableStateOf(Instant.parse("2026-08-20T08:00:00Z"))
        val campaignEngine = CampaignEngine()
        val qrCodeGenerator = QrCodeGenerator()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvTheme {
                ConnectedDisplayContent(
                    schedule = localSchedule,
                    currentInstant = currentInstant.value,
                    bootstrapState = SnapshotBootstrapState.Ready(localSchedule.snapshotId),
                    campaignEngine = campaignEngine,
                    qrCodeGenerator = qrCodeGenerator,
                    onOpenSettings = {},
                )
            }
        }

        (20..26).forEach { day ->
            compose.runOnIdle {
                currentInstant.value = Instant.parse("2026-08-${day}T08:00:00Z")
            }
            compose.onNodeWithText("$day августа 2026").assertIsDisplayed()
            compose.onNodeWithText("12:00:00").assertIsDisplayed()
            compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertDoesNotExist()

            val root = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val safeContent = compose.onNodeWithTag(MAIN_DISPLAY_SAFE_CONTENT_TAG)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val rootWidth = root.right - root.left
            val rootHeight = root.bottom - root.top
            assert(safeContent.left - root.left >= rootWidth * 0.04f)
            assert(root.right - safeContent.right >= rootWidth * 0.04f)
            assert(safeContent.top - root.top >= rootHeight * 0.04f)
            assert(root.bottom - safeContent.bottom >= rootHeight * 0.04f)
        }

        compose.runOnIdle {
            currentInstant.value = Instant.parse("2026-08-27T08:00:00Z")
        }
        compose.onNodeWithText("Расписание недоступно").assertIsDisplayed()
        compose.onNodeWithText(
            "Код поддержки: SCHEDULE_DATE_OUTSIDE_COVERAGE",
        ).assertIsDisplayed()
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun fridayJumuahSummaryKeepsAllPrayerRowsInBounds() {
        assertResponsiveDisplayIsVisible(
            localSchedule = schedule().copy(
                jumuahSessions = listOf(
                    LocalJumuahSession(
                        id = "first",
                        label = "Первая",
                        khutbahTime = "12:40",
                        salahTime = "13:00",
                        validFrom = "2026-08-01",
                        validTo = "2026-08-31",
                    ),
                    LocalJumuahSession(
                        id = "second",
                        label = "Вторая",
                        khutbahTime = "13:40",
                        salahTime = "14:00",
                        validFrom = "2026-08-01",
                        validTo = "2026-08-31",
                    ),
                ),
            ),
            displayClock = Clock.fixed(
                Instant.parse("2026-08-21T08:30:00Z"),
                ZoneOffset.UTC,
            ),
        )
        val root = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).getUnclippedBoundsInRoot()
        listOf("first", "second").forEach { id ->
            val bounds = compose.onNodeWithTag("$JUMUAH_SESSION_TEST_TAG_PREFIX$id")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assert(bounds.left >= root.left && bounds.right <= root.right)
            assert(bounds.top >= root.top && bounds.bottom <= root.bottom)
        }
    }

    @Test
    fun longMixedArabicRussianMosqueNameDoesNotHidePrimaryAction() {
        val mixedName = "المسجد الجامع الثاني — Вторая Соборная мечеть Ульяновска"
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    schedule().copy(mosqueName = mixedName),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithText(mixedName).assertExists()
        val mosqueBounds = compose.onNodeWithTag(MOSQUE_NAME_TEST_TAG).getUnclippedBoundsInRoot()
        val settingsBounds = compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG)
            .getUnclippedBoundsInRoot()
        assert(mosqueBounds.right <= settingsBounds.left)
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun countdownRegionKeepsStableWidthAcrossRepresentativeValues() {
        val schedule = schedule()
        val resolution = PrayerTimeEngine().resolve(
            schedule.toTimeEngineInput(),
            fixedClock.instant(),
        ) as PrayerTimeResolution.Available
        val state = mutableStateOf(
            schedule.toPrayerDisplayUiState(
                resolution,
                appStringsFor(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.RUSSIAN),
            ).copy(countdown = "—:——:——"),
        )
        compose.setContentWithImmediateSchedulePreparation {
            MaterialTheme {
                MainPrayerDisplay(
                    state = state.value,
                    onOpenSettings = {},
                    requestInitialFocus = false,
                )
            }
        }
        val placeholderBounds = compose.onNodeWithTag(COUNTDOWN_TEST_TAG)
            .getUnclippedBoundsInRoot()
        val placeholderWidth = placeholderBounds.right - placeholderBounds.left

        compose.runOnIdle {
            state.value = state.value.copy(countdown = "12:34:56")
        }

        val valueBounds = compose.onNodeWithTag(COUNTDOWN_TEST_TAG)
            .getUnclippedBoundsInRoot()
        val valueWidth = valueBounds.right - valueBounds.left
        assertEquals(placeholderWidth, valueWidth)
    }

    @Test
    fun corruptBundledSnapshotShowsSafeSupportCodeAndKeepsSettingsReachable() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(null),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Diagnostic("SNAPSHOT_INVALID_TIMEZONE"),
                ),
            )
        }

        compose.onNodeWithText("Расписание недоступно").assertExists()
        compose.onNodeWithText("Код поддержки: SNAPSHOT_INVALID_TIMEZONE").assertExists()
        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertIsDisplayed()
        compose.onNodeWithTag(UNAVAILABLE_PANEL_TAG).assertIsDisplayed()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun unavailableScreenKeeps720pSafeFrame() = assertUnavailableScreenSafeFrame()

    @Test
    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun unavailableScreenKeeps1080pDensitySafeFrame() = assertUnavailableScreenSafeFrame()

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun unavailableScreenKeeps4kDensitySafeFrame() = assertUnavailableScreenSafeFrame()

    @Test
    fun mosqueLocalDateOutsideCoverageShowsSafeDiagnosticAndSettings() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = Clock.fixed(
                    Instant.parse("2026-08-22T00:00:00Z"),
                    ZoneOffset.UTC,
                ),
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithText("Расписание недоступно").assertExists()
        compose.onNodeWithText("Код поддержки: SCHEDULE_DATE_OUTSIDE_COVERAGE").assertExists()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    fun previousSnapshotRecoveryIsVisibleWithoutHidingLocalSchedule() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready(
                        "synthetic-ulsk-demo-2026-08-v1",
                        recoveryCode = "SNAPSHOT_PREVIOUS_RESTORED",
                    ),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithText("Синтетическая демонстрационная мечеть").assertExists()
        compose.onNodeWithText("Код поддержки: SNAPSHOT_PREVIOUS_RESTORED").assertExists()
    }

    @Test
    fun corruptLocalScheduleFlowShowsBoundedSupportCode() {
        val corruptRepository = object : PrayerScheduleRepository {
            override fun observeActiveSchedule(): Flow<LocalPrayerSchedule?> = flow {
                throw CorruptLocalSnapshotException("invalid_prayer_day_flags")
            }
        }

        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = corruptRepository,
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithText("Расписание недоступно").assertExists()
        compose.onNodeWithText(
            "Код поддержки: SNAPSHOT_LOCAL_INVALID_PRAYER_DAY_FLAGS",
        ).assertExists()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    private fun assertCompactIqamahEditorFits() {
        setIqamahSettingsContent()
        openSettingsDestination(SettingsDestination.IQAMAH)
        compose.onNodeWithText("Настроить время Икамата").assertIsDisplayed()
        val panel = compose.onNodeWithTag(SETTINGS_CONTENT_PANEL_TAG).getUnclippedBoundsInRoot()
        OPERATOR_IQAMAH_PRAYER_IDS.forEach { prayerId ->
            val prefix = "$SETTINGS_IQAMAH_FIELD_TAG_PREFIX$prayerId"
            listOf(prefix, "$prefix-reset", "$prefix-decrement", "$prefix-value", "$prefix-increment")
                .forEach { tag ->
                    val bounds = compose.onNodeWithTag(tag)
                        .assertIsDisplayed()
                        .getUnclippedBoundsInRoot()
                    assertTrue("$tag left", bounds.left >= panel.left)
                    assertTrue("$tag right", bounds.right <= panel.right)
                    assertTrue("$tag top", bounds.top >= panel.top)
                    assertTrue("$tag bottom", bounds.bottom <= panel.bottom)
                }
            compose.onNodeWithTag("$prefix-schedule-label", useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(IqamahScheduleLabelFullyVisibleKey, true))
        }
        compose.onNodeWithText("По расписанию · 13:15").assertIsDisplayed()
        listOf(SETTINGS_IQAMAH_SAVE_TAG, SETTINGS_PAGE_ACTION_TEST_TAG).forEach { tag ->
            val bounds = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$tag left", bounds.left >= panel.left)
            assertTrue("$tag right", bounds.right <= panel.right)
            assertTrue("$tag top", bounds.top >= panel.top)
            assertTrue("$tag bottom", bounds.bottom <= panel.bottom)
        }
    }

    private fun setIqamahSettingsContent(
        preferences: FakeOperatorPreferencesRepository = FakeOperatorPreferencesRepository(),
    ) {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(scheduleWithApprovedDhuhr()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }
    }

    private fun setImageSelectionContent(
        preferences: FakeOperatorPreferencesRepository,
        importer: FakeOperatorImageAssetImporter,
    ) {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferences,
                prayerScheduleRepository = FakePrayerScheduleRepository(schedule()),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
                imageSelectionEnvironment = FakeOperatorImageSelectionEnvironment,
                imageAssetImporter = importer,
                mediaImageCatalog = FakeOperatorMediaImageCatalog,
            )
        }
    }

    private fun scheduleWithApprovedDhuhr() = schedule().copy(
        iqamahRules = listOf(
            ru.namaztime.tv.repository.LocalIqamahRule(
                id = "approved-dhuhr-1315",
                prayer = "dhuhr",
                validFrom = "2026-08-19",
                validTo = "2026-08-21",
                weekdaysMask = 127,
                priority = 100,
                mode = "fixed_time",
                fixedTime = "13:15",
                offsetMinutes = null,
                reason = "synthetic approved policy",
            ),
        ),
    )

    private fun assertResponsiveDisplayIsVisible(
        localSchedule: LocalPrayerSchedule = schedule(),
        displayClock: Clock = fixedClock,
    ) {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(localSchedule),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = displayClock,
                tickIntervalMillis = null,
            )
        }

        val rootBounds = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val contentBounds = compose.onNodeWithTag(MAIN_DISPLAY_SAFE_CONTENT_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val rootWidth = rootBounds.right - rootBounds.left
        val rootHeight = rootBounds.bottom - rootBounds.top
        assert(contentBounds.left - rootBounds.left >= rootWidth * 0.04f)
        assert(rootBounds.right - contentBounds.right >= rootWidth * 0.04f)
        assert(contentBounds.top - rootBounds.top >= rootHeight * 0.04f)
        assert(rootBounds.bottom - contentBounds.bottom >= rootHeight * 0.04f)
        listOf(
            NEXT_EVENT_CARD_TAG,
            LOCAL_CLOCK_CARD_TAG,
            PRAYER_LIST_CARD_TAG,
        ).forEach { tag ->
            val bounds = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assert(bounds.left >= contentBounds.left && bounds.right <= contentBounds.right)
            assert(bounds.top >= contentBounds.top && bounds.bottom <= contentBounds.bottom)
        }
        var previousBounds: DpRect? = null
        listOf("fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha").forEach { prayer ->
            val rowBounds = compose.onNodeWithTag("$PRAYER_ROW_TEST_TAG_PREFIX$prayer")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assert(rowBounds.left >= rootBounds.left)
            assert(rowBounds.right <= rootBounds.right)
            assert(rowBounds.top >= rootBounds.top)
            assert(rowBounds.bottom <= rootBounds.bottom)
            previousBounds?.let { previous -> assert(previous.bottom <= rowBounds.top) }
            previousBounds = rowBounds
        }
        val settingsBounds = compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG)
            .assertIsDisplayed()
            .assertIsFocused()
            .getUnclippedBoundsInRoot()
        assert(settingsBounds.left >= rootBounds.left && settingsBounds.right <= rootBounds.right)
        assert(settingsBounds.top >= rootBounds.top && settingsBounds.bottom <= rootBounds.bottom)
    }

    private fun assertEveryRetentionPositionStaysInsideSafeFrame() {
        val currentInstant = mutableStateOf(Instant.parse("2026-08-19T23:00:00Z"))
        val schedule = schedule()
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvTheme {
                ConnectedDisplayContent(
                    schedule = schedule,
                    currentInstant = currentInstant.value,
                    bootstrapState = SnapshotBootstrapState.Ready(schedule.snapshotId),
                    campaignEngine = CampaignEngine(),
                    qrCodeGenerator = QrCodeGenerator(),
                    onOpenSettings = {},
                )
            }
        }

        val root = compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG)
            .getUnclippedBoundsInRoot()
        val insets = TvSafeFrameInsets.forSize(
            width = root.right - root.left,
            height = root.bottom - root.top,
        )
        repeat(6) { slot ->
            compose.runOnIdle {
                currentInstant.value = Instant.parse("2026-08-19T23:00:00Z")
                    .plusSeconds(slot * 600L)
            }
            val safeContent = compose.onNodeWithTag(MAIN_DISPLAY_SAFE_CONTENT_TAG)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assert(safeContent.left >= root.left + insets.horizontal)
            assert(safeContent.right <= root.right - insets.horizontal)
            assert(safeContent.top >= root.top + insets.vertical)
            assert(safeContent.bottom <= root.bottom - insets.vertical)
            compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    private fun openSettingsDestination(destination: SettingsDestination) {
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        repeat(destination.ordinal) { index ->
            compose.onNodeWithTag(SettingsDestination.entries[index].navigationTestTag)
                .performKeyInput { pressKey(Key.DirectionDown) }
        }
        compose.onNodeWithTag(destination.navigationTestTag).assertIsFocused()
    }

    @OptIn(ExperimentalTestApi::class)
    private fun openPersistedSettingsDestination(destination: SettingsDestination) {
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(destination.navigationTestTag).assertIsFocused()
    }

    private fun assertUnavailableScreenSafeFrame() {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(null),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Diagnostic("SNAPSHOT_INVALID_TIMEZONE"),
                ),
            )
        }

        val root = compose.onNodeWithTag(TV_ATMOSPHERIC_BACKGROUND_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val safeContent = compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val rootWidth = root.right - root.left
        val rootHeight = root.bottom - root.top
        assert(safeContent.left - root.left >= rootWidth * 0.04f)
        assert(root.right - safeContent.right >= rootWidth * 0.04f)
        assert(safeContent.top - root.top >= rootHeight * 0.04f)
        assert(root.bottom - safeContent.bottom >= rootHeight * 0.04f)
        val panel = compose.onNodeWithTag(UNAVAILABLE_PANEL_TAG)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assert(panel.left >= safeContent.left && panel.right <= safeContent.right)
        assert(panel.top >= safeContent.top && panel.bottom <= safeContent.bottom)
    }

    private fun schedule() = LocalPrayerSchedule(
        snapshotId = "synthetic-ulsk-demo-2026-08-v1",
        mosqueId = "mosque-demo-ulsk",
        mosqueName = "Синтетическая демонстрационная мечеть",
        timezoneId = "Europe/Ulyanovsk",
        sourceKind = "manual_import",
        authorityName = "Synthetic test fixture — not an official authority",
        coverageFrom = "2026-08-19",
        coverageTo = "2026-08-21",
        diagnostics = LocalSnapshotDiagnostics(
            dataClassification = "synthetic",
            rawSha256 = "1".repeat(64),
            parserVersion = "synthetic/1",
            approvalId = "approval-test",
            approvalStatus = "approved",
            signingKeyId = "test-placeholder-key",
        ),
        days = listOf(
            LocalPrayerDay("2026-08-19", "03:12", "05:21", "12:08", "16:47", "18:53", "21:01"),
            LocalPrayerDay("2026-08-20", "03:14", "05:23", "12:08", "16:45", "18:51", "20:58"),
            LocalPrayerDay("2026-08-21", "03:16", "05:25", "12:08", "16:43", "18:48", "20:55"),
        ),
    )

    private val fixedClock: Clock = Clock.fixed(
        Instant.parse("2026-08-19T23:20:00Z"),
        ZoneOffset.UTC,
    )

    private fun assertCampaignIsSafelyHidden(campaign: LocalCampaign) {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = FakeOperatorPreferencesRepository(),
                prayerScheduleRepository = FakePrayerScheduleRepository(
                    schedule().copy(campaigns = listOf(campaign)),
                ),
                bootstrapState = MutableStateFlow(
                    SnapshotBootstrapState.Ready("synthetic-ulsk-demo-2026-08-v1"),
                ),
                clock = fixedClock,
                tickIntervalMillis = null,
            )
        }

        compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).assertDoesNotExist()
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
    }

    private fun campaign() = LocalCampaign(
        id = "campaign",
        kind = "website",
        httpsUrl = "https://example.org/mosque",
        title = "Расписание мечети",
        subtitle = "Откройте на телефоне",
        startsAt = "2026-08-19T00:00:00Z",
        endsAt = "2026-08-21T00:00:00Z",
        placement = "with_prayer_times",
    )

    private fun assertReferenceBounds(
        tag: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        tolerance: Float = 8f,
    ) {
        val actual = compose.onNodeWithTag(tag)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("$tag left=${actual.left.value}", kotlin.math.abs(actual.left.value - left) <= tolerance)
        assertTrue("$tag top=${actual.top.value}", kotlin.math.abs(actual.top.value - top) <= tolerance)
        assertTrue("$tag right=${actual.right.value}", kotlin.math.abs(actual.right.value - right) <= tolerance)
        assertTrue("$tag bottom=${actual.bottom.value}", kotlin.math.abs(actual.bottom.value - bottom) <= tolerance)
    }
}

private class FakeOperatorPreferencesRepository(
    private val failWrites: Boolean = false,
    initialPreferences: OperatorPreferences = OperatorPreferences(),
) : OperatorPreferencesRepository {
    private val state = MutableStateFlow(initialPreferences)

    override val preferences: Flow<OperatorPreferences> = state

    val currentPreferences: OperatorPreferences
        get() = state.value

    override suspend fun setLastSettingsDestination(route: String) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(lastSettingsDestination = route)
    }

    override suspend fun setShowIqamahOnSchedule(enabled: Boolean) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(showIqamahOnSchedule = enabled)
    }

    override suspend fun setScheduleBlockTransparency(percent: Int) {
        state.value = state.value.copy(scheduleBlockTransparency = percent)
    }

    override suspend fun setScheduleLayoutMode(mode: ru.namaztime.tv.repository.ScheduleLayoutMode) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(scheduleLayoutMode = mode)
    }

    override suspend fun setReducedMotion(enabled: Boolean) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(reducedMotion = enabled)
    }

    override suspend fun setLanguageTag(languageTag: String) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(languageTag = languageTag)
    }

    override suspend fun setScreenRetentionShiftEnabled(enabled: Boolean) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(screenRetentionShiftEnabled = enabled)
    }

    override suspend fun setMosquePresentationIdentity(
        identity: ru.namaztime.tv.repository.OperatorMosquePresentationIdentity,
    ) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(mosquePresentationIdentity = identity)
    }

    override suspend fun setBackgroundStyleId(styleId: String) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(backgroundStyleId = styleId)
    }

    override suspend fun setQrConfiguration(configuration: OperatorQrConfiguration) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(qrConfiguration = configuration)
    }

    override suspend fun setIqamahOffset(prayerId: String, offsetMinutes: Int?) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(
            iqamahConfiguration = state.value.iqamahConfiguration
                .withEditorValue(prayerId, offsetMinutes),
        )
    }

    override suspend fun setIqamahConfiguration(
        configuration: ru.namaztime.tv.repository.OperatorIqamahConfiguration,
    ) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(iqamahConfiguration = configuration)
    }

    override suspend fun setDonationConfiguration(
        configuration: ru.namaztime.tv.repository.OperatorDonationConfiguration,
    ) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(donationConfiguration = configuration)
    }

    override suspend fun setDonationImageStyleId(styleId: String) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(
            donationConfiguration = state.value.donationConfiguration.copy(imageStyleId = styleId),
        )
    }

    override suspend fun setDisplayMode(
        mode: ru.namaztime.tv.repository.OperatorDisplayMode,
    ) {
        if (failWrites) throw IOException("synthetic preference storage failure")
        state.value = state.value.copy(displayMode = mode)
    }
}

private class FakePrayerScheduleRepository(schedule: LocalPrayerSchedule?) : PrayerScheduleRepository {
    private val state = MutableStateFlow(schedule)

    override fun observeActiveSchedule(): Flow<LocalPrayerSchedule?> = state

    fun setSchedule(schedule: LocalPrayerSchedule?) {
        state.value = schedule
    }
}

private fun setupOmskCity() = CanonicalCityCandidate(
    id = "synthetic-debug-omsk",
    canonicalName = "Омск",
    aliases = listOf("Omsk"),
    federalSubjectCode = "RU-OMS",
    federalSubjectName = "Демо-каталог · Омская область",
    settlementType = "city",
    timezone = "Asia/Omsk",
    latitude = 0.0,
    longitude = 0.0,
    geographicSourceId = "synthetic-debug-only",
    geographicRevision = "fixture-v1",
    geographicLicense = "synthetic-test-only",
)

private fun setupOmskChoice(): DeviceScheduleChoice {
    val preview = DeviceSchedulePreview(
        date = LocalDate.parse("2026-08-20"),
        timezone = "Asia/Omsk",
        evidenceLabel = "PROPOSAL",
        rows = DeviceSchedulePreviewPrayer.entries.mapIndexed { index, prayer ->
            DeviceSchedulePreviewRow(
                prayer = prayer,
                adhan = LocalTime.of(4 + index * 2, 20),
                iqamah = if (prayer == DeviceSchedulePreviewPrayer.SUNRISE) {
                    null
                } else {
                    LocalTime.of(4 + index * 2, 35)
                },
            )
        },
    )
    return DeviceScheduleChoice(
        id = "schedule-choice-${"1".repeat(64)}",
        displayLabel = "Омск — Демо-организация Омск №1",
        authorityLabel = "Демо-организация Омск №1",
        tier = "exact_city_timetable",
        selectable = true,
        executable = false,
        requestable = false,
        policyId = "synthetic-debug-policy-omsk",
        policyKind = "timetable",
        approvalId = "synthetic-debug-approval-1",
        effectiveFrom = LocalDate.parse("2025-08-20"),
        effectiveTo = LocalDate.parse("2027-08-20"),
        scopeId = "synthetic-debug-scope-omsk",
        scopeKind = "city",
        scopeDescription = "Демонстрационные данные — не реальное расписание",
        authorities = listOf(
            DeviceScheduleAuthority(
                id = "synthetic-debug-authority-omsk",
                name = "Демо-организация Омск №1",
                evidenceLabel = "PROPOSAL",
            ),
        ),
        source = DeviceScheduleSource(
            id = "synthetic-debug-source-omsk",
            kind = "manual_import",
            status = "synthetic_debug",
            canonicalUrl = null,
            freshThrough = null,
        ),
        scheduleId = "synthetic-debug-timetable-omsk",
        scheduleKind = "timetable",
        scheduleTimezone = "Asia/Omsk",
        publishedSnapshotId = null,
        localPreview = preview,
        activationAllowed = true,
    )
}

private object FakeOperatorImageSelectionEnvironment : OperatorImageSelectionEnvironment {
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

private object FakeOperatorMediaImageCatalog : OperatorMediaImageCatalog {
    override suspend fun loadPage(offset: Int, limit: Int): OperatorMediaImagePage =
        OperatorMediaImagePage(
            items = if (offset == 0) {
                listOf(
                    OperatorMediaImage(
                        id = "1",
                        contentUri = "content://synthetic/images/1",
                        displayName = "owner-image.jpg",
                        bucketId = "pictures",
                        bucketName = "Pictures",
                    ),
                )
            } else {
                emptyList()
            },
            nextOffset = null,
        )
}

private class FakeOperatorImageAssetImporter(
    private val result: OperatorImageImportResult,
) : OperatorImageAssetImporter {
    val importedSlots = mutableListOf<OperatorImageSlot>()

    override suspend fun import(slot: OperatorImageSlot, uri: Uri): OperatorImageImportResult {
        importedSlots += slot
        return result
    }
}

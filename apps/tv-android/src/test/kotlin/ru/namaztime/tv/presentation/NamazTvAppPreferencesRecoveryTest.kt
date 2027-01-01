package ru.namaztime.tv.presentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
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
import ru.namaztime.tv.data.snapshot.SnapshotBootstrapState
import ru.namaztime.tv.repository.LocalCampaign
import ru.namaztime.tv.repository.LocalIqamahRule
import ru.namaztime.tv.repository.LocalJumuahSession
import ru.namaztime.tv.repository.LocalPrayerDay
import ru.namaztime.tv.repository.LocalPrayerSchedule
import ru.namaztime.tv.repository.LocalSnapshotDiagnostics
import ru.namaztime.tv.repository.OperatorDisplayMode
import ru.namaztime.tv.repository.OperatorDonationConfiguration
import ru.namaztime.tv.repository.OperatorIqamahConfiguration
import ru.namaztime.tv.repository.OperatorMosquePresentationIdentity
import ru.namaztime.tv.repository.OperatorPreferences
import ru.namaztime.tv.repository.OperatorPreferencesRepository
import ru.namaztime.tv.repository.OperatorQrConfiguration
import ru.namaztime.tv.repository.PrayerScheduleRepository
import ru.namaztime.tv.repository.ScheduleLayoutMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
class NamazTvAppPreferencesRecoveryTest {
    @get:Rule
    val compose = createComposeRule()

    private val preferencesRepository = RejectingPreferencesRepository()
    private var hostView: View? = null

    @Test
    fun coldLoadingAndUnknownReadErrorShowOnlyAdhanAndKeepSourceWarning() {
        val controller = ControlledPreferences(OperatorPreferencesReadState.Loading)
        showApp(controller)

        compose.onNodeWithText("Загрузка локальных настроек…").assertIsDisplayed()
        assertOnlyAdhanShown()
        compose.onNodeWithText("ТЕСТОВЫЕ ДАННЫЕ").assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_WARNING_TAG)
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))

        compose.runOnIdle { controller.state.value = OperatorPreferencesReadState.ReadError(null) }
        compose.onNodeWithText("Не удалось прочитать настройки. Показано только время азана.")
            .assertIsDisplayed()
        assertOnlyAdhanShown()
        compose.onNodeWithText("ТЕСТОВЫЕ ДАННЫЕ").assertIsDisplayed()
        assertEquals(0, preferencesRepository.writes)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun unknownSettingsRecoveryOffersRetryAndDpadBackWithoutWritingDefaults() {
        val controller = ControlledPreferences(OperatorPreferencesReadState.ReadError(null))
        showApp(controller)
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }

        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG).assertDoesNotExist()
        compose.onNodeWithText("Код поддержки: OPERATOR_PREFERENCES_READ_FAILED").assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RETRY_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, controller.retries)
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RETRY_TAG)
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(OPERATOR_PREFERENCES_BACK_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }

        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertDoesNotExist()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
        assertOnlyAdhanShown()
        assertEquals(0, preferencesRepository.writes)
    }

    @Test
    fun readErrorRetainsCustomIqamahAndUnknownStateClearsItUntilReadyReturns() {
        val known = customPreferences()
        val controller = ControlledPreferences(OperatorPreferencesReadState.Ready(known))
        showApp(controller)

        assertCustomIqamahShown()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_WARNING_TAG).assertDoesNotExist()
        compose.runOnIdle { controller.state.value = OperatorPreferencesReadState.ReadError(known) }
        assertCustomIqamahShown()
        compose.onNodeWithText("Не удалось прочитать настройки. Используются последние сохранённые значения.")
            .assertIsDisplayed()
        compose.onNodeWithText("ТЕСТОВЫЕ ДАННЫЕ").assertIsDisplayed()

        compose.runOnIdle { controller.state.value = OperatorPreferencesReadState.ReadError(null) }
        assertOnlyAdhanShown()
        compose.runOnIdle { controller.state.value = OperatorPreferencesReadState.Ready(known) }
        assertCustomIqamahShown()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_WARNING_TAG).assertDoesNotExist()
        assertEquals(0, preferencesRepository.writes)
    }

    @Test
    fun midnightRolloverKeepsLastKnownIqamahAndRecoveryDiagnosticWhileFridayEnds() {
        val error = OperatorPreferencesReadState.ReadError(customPreferences())
        val controller = ControlledPreferences(error)
        val now = mutableStateOf(Instant.parse("2026-08-21T19:59:50Z"))
        showApp(
            controller,
            clock = { Clock.fixed(now.value, ZoneOffset.UTC) },
            recoveryCode = "SYNTHETIC_SNAPSHOT_RECOVERY",
        )

        compose.onNodeWithTag(DATE_LABEL_TAG).assertTextEquals("21 августа 2026")
        compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG).assertTextEquals("23:59:50")
        assertPrayerTimes("fajr", "03:16", "03:33")
        assertPrayerTimes("dhuhr", "12:08", "12:45")
        compose.onNodeWithTag(JUMUAH_SESSION_TEST_TAG_PREFIX + "synthetic-friday").assertIsDisplayed()
        compose.onNodeWithText("Код поддержки: SYNTHETIC_SNAPSHOT_RECOVERY").assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_WARNING_TAG).assertIsDisplayed()

        compose.runOnIdle { now.value = Instant.parse("2026-08-21T20:00:10Z") }

        compose.onNodeWithTag(DATE_LABEL_TAG).assertTextEquals("22 августа 2026")
        compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG).assertTextEquals("00:00:10")
        assertPrayerTimes("fajr", "03:18", "03:35")
        assertPrayerTimes("dhuhr", "12:08", "12:45")
        compose.onNodeWithTag(JUMUAH_SESSION_TEST_TAG_PREFIX + "synthetic-friday").assertDoesNotExist()
        compose.onNodeWithText("Код поддержки: SYNTHETIC_SNAPSHOT_RECOVERY").assertIsDisplayed()
        compose.onNodeWithText("Не удалось прочитать настройки. Используются последние сохранённые значения.")
            .assertIsDisplayed()
        assertEquals(error, controller.state.value)
        assertEquals(0, preferencesRepository.writes)
    }

    @Test
    fun donationContinuesWithKnownSettingsAndIsHiddenWhenPreferencesAreUnknown() {
        val known = customPreferences().copy(
            displayMode = OperatorDisplayMode.DONATION,
            donationConfiguration = OperatorDonationConfiguration(
                httpsUrl = "https://example.org/synthetic-donation",
                recipient = "Синтетическая мечеть",
            ),
        )
        val controller = ControlledPreferences(OperatorPreferencesReadState.Ready(known))
        showApp(controller)
        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertIsDisplayed()

        compose.runOnIdle { controller.state.value = OperatorPreferencesReadState.ReadError(known) }
        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_WARNING_TAG).assertIsDisplayed()
        compose.runOnIdle { controller.state.value = OperatorPreferencesReadState.ReadError(null) }
        assertOnlyAdhanShown()
        compose.runOnIdle { controller.state.value = OperatorPreferencesReadState.Ready(known) }
        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_WARNING_TAG).assertDoesNotExist()
        assertEquals(0, preferencesRepository.writes)
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun errorLayoutsFit720pInBothLanguages() = assertErrorLayoutsFit("720p")

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun errorLayoutsFit1080pInBothLanguages() = assertErrorLayoutsFit("1080p")

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun errorLayoutsFit4kInBothLanguages() = assertErrorLayoutsFit("4k")

    private fun assertErrorLayoutsFit(profile: String) {
        val controller = ControlledPreferences(OperatorPreferencesReadState.ReadError(customPreferences()))
        showApp(controller)
        ScheduleLayoutMode.entries.forEach { layout ->
            listOf("ru", "en").forEach { language ->
                compose.runOnIdle {
                    controller.state.value = OperatorPreferencesReadState.ReadError(
                        customPreferences().copy(scheduleLayoutMode = layout, languageTag = language),
                    )
                }
                compose.waitForIdle()
                captureOptionalScreenshot("$profile-${layout.id}-$language")
                val root = compose.onRoot().getUnclippedBoundsInRoot()
                val warning = compose.onNodeWithTag(OPERATOR_PREFERENCES_WARNING_TAG)
                    .assertIsDisplayed().getUnclippedBoundsInRoot()
                assertWithin("warning", warning, root)
                listOf(PRAYER_LIST_CARD_TAG, LOCAL_CLOCK_CARD_TAG, NEXT_EVENT_CARD_TAG, MAIN_DISPLAY_SETTINGS_TAG,
                    QR_CAMPAIGN_PANEL_TAG).forEach { tag ->
                    val bounds = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
                    assertWithin(tag, bounds, root)
                    assertTrue("$profile/$layout/$language: warning overlaps $tag", !intersects(warning, bounds))
                }
                compose.onNodeWithText(if (language == "ru") "ТЕСТОВЫЕ ДАННЫЕ" else "TEST DATA").assertIsDisplayed()
                assertCountdownFitsItsCard("$profile/${layout.id}/$language")
                if (layout == ScheduleLayoutMode.STANDARD) {
                    val secondaryLayouts = mutableListOf<TextLayoutResult>()
                    compose.onNodeWithTag(IQAMAH_STRIP_COUNTDOWN_TAG, useUnmergedTree = true)
                        .assertTextEquals("00:40:00")
                        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(secondaryLayouts) }
                    assertFalse("$profile/$language secondary countdown overflows", secondaryLayouts.single().hasVisualOverflow)
                }
            }
        }
        assertEquals(0, preferencesRepository.writes)
    }

    private fun assertCountdownFitsItsCard(scenario: String) {
        val countdown = compose.onNodeWithTag(COUNTDOWN_TEST_TAG, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        countdown.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("$scenario has one countdown text layout", 1, layouts.size)
        val layout = layouts.single()
        assertFalse("$scenario countdown text overflows its measured area", layout.hasVisualOverflow)

        // Ancestor clipping can shorten semantic bounds without overflowing the
        // Text itself. Reconstruct its full measured rectangle in physical pixels.
        val textBounds = countdown.fetchSemanticsNode().boundsInRoot
        val cardBounds = compose.onNodeWithTag(NEXT_EVENT_CARD_TAG).fetchSemanticsNode().boundsInRoot
        val measuredRight = textBounds.left + layout.size.width
        val measuredBottom = textBounds.top + layout.size.height
        assertTrue("$scenario countdown begins inside its card", textBounds.left >= cardBounds.left && textBounds.top >= cardBounds.top)
        assertTrue("$scenario countdown width is clipped by its card: $measuredRight > ${cardBounds.right}",
            measuredRight <= cardBounds.right + 1f)
        assertTrue("$scenario countdown height is clipped by its card: $measuredBottom > ${cardBounds.bottom}",
            measuredBottom <= cardBounds.bottom + 1f)
    }

    private fun assertOnlyAdhanShown() {
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithText("03:16").assertIsDisplayed()
        compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG).assertIsDisplayed()
        compose.onNodeWithTag(PRAYER_ROW_TEST_TAG_PREFIX + "fajr").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Фаджр, Азан 03:16")),
        )
        compose.onNodeWithText("03:25").assertDoesNotExist()
        compose.onNodeWithText("03:33").assertDoesNotExist()
        compose.onNodeWithText("12:45").assertDoesNotExist()
        compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertDoesNotExist()
        compose.onNodeWithTag(JUMUAH_SESSION_TEST_TAG_PREFIX + "synthetic-friday").assertDoesNotExist()
        compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).assertDoesNotExist()
        compose.onNodeWithTag(DONATION_DISPLAY_TAG).assertDoesNotExist()
    }

    private fun assertCustomIqamahShown() {
        compose.onNodeWithText("03:33").assertIsDisplayed()
        assertPrayerTimes("fajr", "03:16", "03:33")
        assertPrayerTimes("dhuhr", "12:08", "12:45")
        compose.onNodeWithTag(JUMUAH_SESSION_TEST_TAG_PREFIX + "synthetic-friday").assertIsDisplayed()
        compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).assertIsDisplayed()
    }

    private fun assertPrayerTimes(prayer: String, adhan: String, iqamah: String) {
        compose.onNodeWithTag(PRAYER_ROW_TEST_TAG_PREFIX + prayer).assertIsDisplayed().assert(
            SemanticsMatcher("$prayer retains adhan $adhan and iqamah $iqamah") { node ->
                node.config.contains(SemanticsProperties.ContentDescription) &&
                    node.config[SemanticsProperties.ContentDescription]
                        .any { description ->
                            val fields = description.split(", ")
                            "азан $adhan" in fields && "икамат $iqamah" in fields
                        }
            },
        )
    }

    private fun showApp(
        controller: ControlledPreferences,
        clock: () -> Clock = { Clock.fixed(Instant.parse("2026-08-21T08:05:00Z"), ZoneOffset.UTC) },
        recoveryCode: String? = null,
    ) {
        val schedule = syntheticSchedule()
        compose.setContentWithImmediateSchedulePreparation {
            hostView = LocalView.current
            NamazTvApp(
                operatorPreferencesRepository = preferencesRepository,
                operatorPreferencesController = controller,
                prayerScheduleRepository = object : PrayerScheduleRepository {
                    override fun observeActiveSchedule(): Flow<LocalPrayerSchedule?> = flowOf(schedule)
                },
                bootstrapState = flowOf(SnapshotBootstrapState.Ready(schedule.snapshotId, recoveryCode)),
                clock = clock(),
                tickIntervalMillis = null,
            )
        }
    }

    private fun captureOptionalScreenshot(name: String) {
        val directory = System.getenv("NAMAZTIME_A01_SCREENSHOT_DIR")?.takeIf(String::isNotBlank)?.let(::File)
            ?: return
        require(directory.isAbsolute) { "Screenshot output directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        compose.waitForIdle()
        compose.waitUntil {
            compose.onAllNodes(SemanticsMatcher.expectValue(TvImageLoadedKey, true), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle {
            val view = requireNotNull(hostView)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                File(directory, "$name.png").outputStream().use { stream ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun assertWithin(name: String, bounds: DpRect, outer: DpRect) {
        assertTrue("$name starts inside frame", bounds.left >= outer.left && bounds.top >= outer.top)
        assertTrue("$name ends inside frame", bounds.right <= outer.right && bounds.bottom <= outer.bottom)
    }

    private fun intersects(first: DpRect, second: DpRect): Boolean =
        first.left < second.right && first.right > second.left && first.top < second.bottom && first.bottom > second.top

    private fun customPreferences() = OperatorPreferences(
        screenRetentionShiftEnabled = false,
        iqamahConfiguration = OperatorIqamahConfiguration(fajrOffsetMinutes = 17, dhuhrFixedTimeMinutes = 12 * 60 + 45),
    )

    private fun syntheticSchedule() = LocalPrayerSchedule(
        snapshotId = "synthetic-preferences-recovery-2026",
        mosqueId = "synthetic-preferences-mosque",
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
        iqamahRules = listOf(
            LocalIqamahRule("synthetic-fajr", "fajr", "2026-08-21", "2026-08-22", 127, 1,
                "offset_after_adhan", null, 9, null),
        ),
        jumuahSessions = listOf(
            LocalJumuahSession("synthetic-friday", "Джума", "12:30", "13:40", "2026-08-21", "2026-08-22"),
        ),
        campaigns = listOf(
            LocalCampaign("synthetic-campaign", "website", "https://example.org/synthetic-mosque",
                "Расписание", null, "2026-08-20T00:00:00Z", "2026-08-23T00:00:00Z", "with_prayer_times"),
        ),
        diagnostics = LocalSnapshotDiagnostics(
            dataClassification = "synthetic",
            rawSha256 = "a".repeat(64),
            parserVersion = "synthetic-preferences/1",
            approvalId = "synthetic-approval",
            signingKeyId = "synthetic-key",
        ),
    )
}

private class ControlledPreferences(initial: OperatorPreferencesReadState) : OperatorPreferencesReadController {
    override val state = MutableStateFlow(initial)
    var retries = 0
        private set

    override fun retryRead() {
        retries++
    }
}

private class RejectingPreferencesRepository : OperatorPreferencesRepository {
    var writes = 0
        private set
    override val preferences = flow<OperatorPreferences> { error("Injected controller owns preference reads") }

    private fun rejectWrite(): Unit {
        writes++
        error("Preference recovery must not write defaults or edit retained values")
    }

    override suspend fun setLastSettingsDestination(route: String) = rejectWrite()
    override suspend fun setShowIqamahOnSchedule(enabled: Boolean) = rejectWrite()
    override suspend fun setScheduleBlockTransparency(percent: Int) = rejectWrite()
    override suspend fun setScheduleLayoutMode(mode: ScheduleLayoutMode) = rejectWrite()
    override suspend fun setReducedMotion(enabled: Boolean) = rejectWrite()
    override suspend fun setLanguageTag(languageTag: String) = rejectWrite()
    override suspend fun setScreenRetentionShiftEnabled(enabled: Boolean) = rejectWrite()
    override suspend fun setMosquePresentationIdentity(identity: OperatorMosquePresentationIdentity) = rejectWrite()
    override suspend fun setBackgroundStyleId(styleId: String) = rejectWrite()
    override suspend fun setQrConfiguration(configuration: OperatorQrConfiguration) = rejectWrite()
    override suspend fun setIqamahOffset(prayerId: String, offsetMinutes: Int?) = rejectWrite()
    override suspend fun setIqamahConfiguration(configuration: OperatorIqamahConfiguration) = rejectWrite()
    override suspend fun setDonationConfiguration(configuration: OperatorDonationConfiguration) = rejectWrite()
    override suspend fun setDonationImageStyleId(styleId: String) = rejectWrite()
    override suspend fun setDisplayMode(mode: OperatorDisplayMode) = rejectWrite()
}

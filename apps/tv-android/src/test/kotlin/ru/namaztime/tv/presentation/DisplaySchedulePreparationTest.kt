package ru.namaztime.tv.presentation

import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import java.time.Instant
import java.time.LocalDate
import java.util.Collections
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.namaztime.tv.data.snapshot.SnapshotBootstrapState
import ru.namaztime.tv.domain.CampaignEngine
import ru.namaztime.tv.domain.CountdownPolicy
import ru.namaztime.tv.domain.PrayerSchedulePreparation
import ru.namaztime.tv.domain.QrCodeGenerator
import ru.namaztime.tv.repository.LocalIqamahRule
import ru.namaztime.tv.repository.LocalJumuahSession
import ru.namaztime.tv.repository.LocalPrayerDay
import ru.namaztime.tv.repository.LocalPrayerSchedule
import ru.namaztime.tv.repository.OperatorIqamahConfiguration
import ru.namaztime.tv.repository.OperatorPreferences

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
class DisplaySchedulePreparationTest {
    @get:Rule
    val compose = createComposeRule()

    private val preparer = ControlledPreparer()
    private val schedule = mutableStateOf(syntheticSchedule())
    private val now = mutableStateOf(Instant.parse("2026-08-20T23:20:00Z"))
    private val preferences = mutableStateOf(OperatorPreferences(
        screenRetentionShiftEnabled = false,
        iqamahConfiguration = OperatorIqamahConfiguration(fajrOffsetMinutes = 17),
    ))
    private val preferencesKnown = mutableStateOf(true)
    private var settingsOpened = 0

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun preparationShowsLocalizedLoadingAndDpadSettingsRemainUsable() {
        showDisplay()

        assertLoading()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG)
            .assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, settingsOpened)
        compose.runOnIdle { preferences.value = preferences.value.copy(languageTag = "en") }
        compose.onNodeWithText("Loading local schedule").assertIsDisplayed()
        assertEquals(1, preparer.calls.size)

        complete(0)
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertDoesNotExist()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    fun sameMosqueDayTicksReusePreparationAndAdvanceClockAndCountdown() {
        showDisplay()
        complete(0)
        compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG).assertTextEquals("03:20:00")
        compose.onNodeWithTag(COUNTDOWN_TEST_TAG, useUnmergedTree = true).assertTextEquals("00:13:00")

        repeat(3) { index ->
            compose.runOnIdle { now.value = now.value.plusSeconds(1) }
            compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG).assertTextEquals("03:20:0${index + 1}")
            compose.onNodeWithTag(COUNTDOWN_TEST_TAG, useUnmergedTree = true)
                .assertTextEquals("00:12:${59 - index}")
            assertEquals("A clock tick must not reproject or revalidate the snapshot", 1, preparer.calls.size)
        }
    }

    @Test
    fun mosqueMidnightReprojectsEvenWhenUtcDateDoesNotChange() {
        now.value = Instant.parse("2026-08-21T19:59:59Z")
        showDisplay()
        complete(0)
        compose.onNodeWithTag(DATE_LABEL_TAG).assertTextEquals("21 августа 2026")
        assertEquals(LocalDate.parse("2026-08-21"), preparer.calls[0].request.localDate)

        compose.runOnIdle { now.value = now.value.plusSeconds(1) }
        assertLoading()
        assertEquals(2, preparer.calls.size)
        assertEquals(LocalDate.parse("2026-08-22"), preparer.calls[1].request.localDate)
        complete(1)

        compose.onNodeWithTag(DATE_LABEL_TAG).assertTextEquals("22 августа 2026")
        compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG).assertTextEquals("00:00:00")
        assertPrayerRow("03:18", "03:35")
    }

    @Test
    fun iqamahConfigurationChangeHidesOldScheduleUntilNewPreparationCompletes() {
        showDisplay()
        complete(0)
        assertPrayerRow("03:16", "03:33")

        compose.runOnIdle {
            preferences.value = preferences.value.copy(
                iqamahConfiguration = OperatorIqamahConfiguration(fajrOffsetMinutes = 25),
            )
        }
        assertLoading()
        compose.onNodeWithText("03:33").assertDoesNotExist()
        assertEquals(25, preparer.calls[1].request.iqamahConfiguration.fajrOffsetMinutes)
        complete(1)
        assertPrayerRow("03:16", "03:41")
    }

    @Test
    fun unknownPreferencesInvalidatePreparedIqamahAndJumuahUntilKnownAgain() {
        showDisplay()
        complete(0)
        assertPrayerRow("03:16", "03:33")
        compose.onNodeWithTag(JUMUAH_SESSION_TEST_TAG_PREFIX + "synthetic-friday").assertIsDisplayed()

        compose.runOnIdle { preferencesKnown.value = false }
        assertLoading()
        assertFalse(preparer.calls[1].request.preferencesKnown)
        assertEquals(CountdownPolicy(includeIqamah = false, includeJumuah = false),
            preparer.calls[1].request.countdownPolicy)
        complete(1)
        compose.onNodeWithTag(PRAYER_ROW_TEST_TAG_PREFIX + "fajr").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Фаджр, Азан 03:16")),
        )
        compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertDoesNotExist()
        compose.onNodeWithTag(JUMUAH_SESSION_TEST_TAG_PREFIX + "synthetic-friday").assertDoesNotExist()

        compose.runOnIdle { preferencesKnown.value = true }
        assertLoading()
        complete(2)
        assertPrayerRow("03:16", "03:33")
    }

    @Test
    fun countdownPolicyChangeInvalidatesPreparedEventSelection() {
        showDisplay()
        complete(0)
        compose.onNodeWithTag(NEXT_EVENT_NAME_TAG).assertTextEquals("Фаджр · икамат")

        compose.runOnIdle { preferences.value = preferences.value.copy(showIqamahOnSchedule = false) }
        assertLoading()
        assertEquals(CountdownPolicy(includeIqamah = false, includeJumuah = true),
            preparer.calls[1].request.countdownPolicy)
        complete(1)
        // The fixture is Friday: hiding iqamah preserves its explicit Jumu'ah.
        compose.onNodeWithTag(NEXT_EVENT_NAME_TAG).assertTextEquals("Джума")
        compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertDoesNotExist()
    }

    @Test
    fun sameSnapshotIdContentChangesInvalidateAndLateCancelledResultsNeverReplaceCurrentWork() {
        showDisplay()
        complete(0)
        assertPrayerRow("03:16", "03:33")
        val snapshotId = schedule.value.snapshotId

        changeFajr("03:17")
        assertLoading()
        changeFajr("03:18")
        assertLoading()
        assertEquals(3, preparer.calls.size)
        assertTrue("The superseded preparation is cancelled", preparer.calls[1].cancelled)
        assertEquals(snapshotId, preparer.calls[2].request.schedule.snapshotId)

        // Deliberately ignore cancellation at the fake CPU boundary. Even a late
        // successful result must neither render nor unblock the newer request.
        complete(1)
        assertLoading()
        complete(2)
        assertPrayerRow("03:18", "03:35")

        changeFajr("03:19")
        assertLoading()
        changeFajr("03:20")
        assertLoading()
        complete(4)
        assertPrayerRow("03:20", "03:37")
        complete(3)
        assertPrayerRow("03:20", "03:37")
        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertDoesNotExist()
    }

    @Test
    fun invalidPreparedScheduleShowsDiagnosticAndKeepsSettingsReachable() {
        showDisplay()
        compose.runOnIdle {
            preparer.calls.single().complete(PrayerSchedulePreparation.Invalid("SCHEDULE_DATE_GAP"))
        }

        compose.onNodeWithText("Код поддержки: SCHEDULE_DATE_GAP").assertIsDisplayed()
        compose.onNodeWithText("Загрузка локального расписания").assertDoesNotExist()
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertDoesNotExist()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    fun malformedTimezoneFailsClosedWithoutCrashingComposition() {
        schedule.value = schedule.value.copy(timezoneId = "Invalid/Synthetic-zone")
        showDisplay()
        assertLoading()
        assertEquals(null, preparer.calls.single().request.localDate)
        complete(0)

        compose.onNodeWithText("Код поддержки: SCHEDULE_INVALID_LOCAL_VALUE").assertIsDisplayed()
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertDoesNotExist()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
    }

    @Test
    fun defaultPreparerReadsAndProjectsScheduleAwayFromAndroidMainThread() {
        val readThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val days = syntheticSchedule().days
        val observedDays = object : AbstractList<LocalPrayerDay>() {
            override val size: Int get() = days.size
            override fun get(index: Int): LocalPrayerDay {
                readThreads += Thread.currentThread()
                return days[index]
            }
        }
        val request = DisplaySchedulePreparationRequest(
            schedule = syntheticSchedule().copy(days = observedDays),
            iqamahConfiguration = OperatorIqamahConfiguration(fajrOffsetMinutes = 17),
            localDate = LocalDate.parse("2026-08-21"),
            preferencesKnown = true,
            countdownPolicy = CountdownPolicy(),
        )
        compose.setContent { }
        compose.runOnIdle {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            val mainThread = Thread.currentThread()
            val prepared = runBlocking { DefaultDisplaySchedulePreparer().prepare(request) }
            assertTrue(prepared is PrayerSchedulePreparation.Ready)
            assertTrue("Projection must actually visit the supplied rows", readThreads.isNotEmpty())
            assertTrue("Schedule reads must occur on the preparation dispatcher",
                readThreads.all { it !== mainThread })
        }
    }

    private fun showDisplay() {
        val campaignEngine = CampaignEngine()
        val qrCodeGenerator = QrCodeGenerator()
        compose.setContent {
            CompositionLocalProvider(LocalDisplaySchedulePreparer provides preparer) {
                AppLanguageProvider(preferences.value.languageTag) {
                    NamazTvTheme {
                        ConnectedDisplayContent(
                            schedule = schedule.value,
                            currentInstant = now.value,
                            bootstrapState = SnapshotBootstrapState.Ready(schedule.value.snapshotId),
                            campaignEngine = campaignEngine,
                            qrCodeGenerator = qrCodeGenerator,
                            operatorPreferences = preferences.value,
                            operatorPreferencesKnown = preferencesKnown.value,
                            screenRetentionShiftEnabled = false,
                            onOpenSettings = { settingsOpened++ },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertLoading() {
        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertIsDisplayed()
        compose.onNodeWithText("Загрузка локального расписания").assertIsDisplayed()
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertDoesNotExist()
    }

    private fun assertPrayerRow(adhan: String, iqamah: String) {
        compose.onNodeWithTag(PRAYER_ROW_TEST_TAG_PREFIX + "fajr").assertIsDisplayed().assert(
            SemanticsMatcher("Fajr contains adhan $adhan and iqamah $iqamah") { node ->
                node.config[SemanticsProperties.ContentDescription].any { description ->
                    val fields = description.split(", ")
                    "азан $adhan" in fields && "икамат $iqamah" in fields
                }
            },
        )
    }

    private fun changeFajr(value: String) {
        compose.runOnIdle {
            schedule.value = schedule.value.copy(days = schedule.value.days.mapIndexed { index, day ->
                if (index == 0) day.copy(fajr = value) else day
            })
        }
    }

    private fun complete(index: Int) {
        compose.runOnIdle {
            val call = preparer.calls[index]
            val result = runBlocking { DefaultDisplaySchedulePreparer().prepare(call.request) }
            call.complete(result)
        }
        compose.waitForIdle()
    }

    private class ControlledPreparer : DisplaySchedulePreparer {
        val calls = mutableListOf<Call>()

        override suspend fun prepare(request: DisplaySchedulePreparationRequest): PrayerSchedulePreparation =
            suspendCoroutine { continuation -> calls += Call(request, continuation) }
    }

    private class Call(
        val request: DisplaySchedulePreparationRequest,
        private val continuation: Continuation<PrayerSchedulePreparation>,
    ) {
        val cancelled: Boolean get() = continuation.context[Job]?.isCancelled == true

        fun complete(result: PrayerSchedulePreparation) {
            continuation.resume(result)
        }
    }

    private fun syntheticSchedule() = LocalPrayerSchedule(
        snapshotId = "synthetic-preparation-2026",
        mosqueId = "synthetic-preparation-mosque",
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
        iqamahRules = listOf(LocalIqamahRule(
            "synthetic-fajr", "fajr", "2026-08-21", "2026-08-22", 127, 1,
            "offset_after_adhan", null, 9, null,
        )),
        jumuahSessions = listOf(LocalJumuahSession(
            "synthetic-friday", "Джума", "12:30", "13:40", "2026-08-21", "2026-08-22",
        )),
    )
}

package ru.namaztime.tv.presentation

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.namaztime.tv.data.snapshot.SnapshotBootstrapState
import ru.namaztime.tv.repository.CorruptLocalSnapshotException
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

/** UI retry wiring only; persisted signature/recovery checks live in Room tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
class NamazTvAppSnapshotRecoveryTest {
    @get:Rule
    val compose = createComposeRule()

    private val recoveredSchedule = syntheticSchedule()
    private val preferencesRepository = SnapshotRecoveryPreferencesRepository()
    private val bootstrap = MutableStateFlow<SnapshotBootstrapState>(SnapshotBootstrapState.Pending)
    private val now = mutableStateOf(Instant.parse("2026-08-20T06:00:00Z"))
    private val preferences = object : OperatorPreferencesReadController {
        override val state = MutableStateFlow<OperatorPreferencesReadState>(
            OperatorPreferencesReadState.Ready(OperatorPreferences(screenRetentionShiftEnabled = false)),
        )
        override fun retryRead() = Unit
    }

    @Test
    fun clockRealignsAfterLateFramesAndClockCorrections() {
        val midnight = Instant.parse("2027-01-31T20:00:00Z")
        assertEquals(1L, millisToNextDisplayTick(midnight.minusMillis(1), 1_000))
        assertEquals(1_000L, millisToNextDisplayTick(midnight, 1_000))
        assertEquals(233L, millisToNextDisplayTick(midnight.plusMillis(267), 250))
        var now = midnight
        repeat(7_200) { elapsed ->
            val tick = now.plusMillis(millisToNextDisplayTick(now, 1_000))
            assertEquals(midnight.plusSeconds(elapsed + 1L), tick)
            now = tick.plusMillis(17)
        }
        assertEquals(900L, millisToNextDisplayTick(now.minusSeconds(120).plusMillis(83), 1_000))
    }

    @Test
    fun failedProjectionBeforeBootstrapRetriesWhenVerifiedPreviousBecomesReady() {
        assertBootstrapRecovers(
            CorruptLocalSnapshotException("invalid_snapshot_content"),
            "SNAPSHOT_LOCAL_INVALID_SNAPSHOT_CONTENT",
        )
    }

    @Test
    fun failedDatabaseReadBeforeBootstrapRetriesWhenVerifiedPreviousBecomesReady() {
        assertBootstrapRecovers(IOException("synthetic initial database read failure"), "SNAPSHOT_DATABASE_READ_FAILED")
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun clockPreferencesAndSettingsNavigationReuseTheActiveScheduleCollector() {
        val repository = RecoverableScheduleRepository(initialFailure = null)
        showApp(repository)

        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        assertEquals(1, repository.collections)
        compose.runOnIdle { bootstrap.value = SnapshotBootstrapState.Ready(recoveredSchedule.snapshotId) }
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        assertEquals(2, repository.collections)
        repeat(3) { tick ->
            compose.runOnIdle { now.value = now.value.plusSeconds(1) }
            compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG).assertTextEquals("10:00:0${tick + 1}")
            assertEquals("Clock recomposition must not repeat authentication", 2, repository.collections)
        }
        compose.runOnIdle {
            preferences.state.value = OperatorPreferencesReadState.Ready(
                OperatorPreferences(screenRetentionShiftEnabled = false, scheduleBlockTransparency = 35),
            )
        }
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        assertEquals("Preference recomposition must not repeat authentication", 2, repository.collections)

        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG)
            .assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(SETTINGS_SHELL_TAG).assertIsDisplayed()
        assertEquals("Entering settings must retain the collector", 2, repository.collections)
        compose.onNodeWithTag(SETTINGS_PAGE_ACTION_TEST_TAG)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
        assertEquals("Returning to display must retain the collector", 2, repository.collections)
    }

    @Test
    fun boundedRetriesRecoverOrStopAndNeverRetryCorruptData() = runTest {
        val failed = RecoverableScheduleRepository(IOException())
        val states = failed.observeForDisplay(retryTransient = true).toList()
        assertEquals(3, failed.collections)
        assertEquals(List(3) { DisplayScheduleState.Diagnostic("SNAPSHOT_DATABASE_READ_FAILED") }, states)

        val recovered = RecoverableScheduleRepository(IOException())
        val result = recovered.observeForDisplay(retryTransient = true).first {
            recovered.recovered = true
            it is DisplayScheduleState.Available
        }
        assertEquals(DisplayScheduleState.Available(recoveredSchedule), result)
        assertEquals(2, recovered.collections)

        val corrupt = RecoverableScheduleRepository(CorruptLocalSnapshotException("invalid_snapshot_content"))
        assertEquals(1, corrupt.observeForDisplay(retryTransient = true).toList().size)
        assertEquals(1, corrupt.collections)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun remoteRetriesLocalReadWithoutRestartingActivity() {
        val repository = RecoverableScheduleRepository(IOException())
        showApp(repository)
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.runOnIdle { repository.recovered = true }
        compose.onNodeWithTag("schedule-retry").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        assertEquals(2, repository.collections)
    }

    private fun assertBootstrapRecovers(failure: Exception, supportCode: String) {
        val repository = RecoverableScheduleRepository(failure)
        showApp(repository)

        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertIsDisplayed()
        compose.onNodeWithText("Код поддержки: $supportCode").assertIsDisplayed()
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertDoesNotExist()
        assertEquals("The failed cold flow must not immediately resubscribe", 1, repository.collections)

        compose.runOnIdle { now.value = now.value.plusSeconds(1) }
        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertIsDisplayed()
        assertEquals("Unrelated recomposition must not retry a failed collector", 1, repository.collections)

        compose.runOnIdle {
            repository.recovered = true
            bootstrap.value = SnapshotBootstrapState.Ready(
                recoveredSchedule.snapshotId,
                recoveryCode = "SNAPSHOT_PREVIOUS_RESTORED",
            )
        }
        compose.onNodeWithTag(MAIN_PRAYER_DISPLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(DISPLAY_UNAVAILABLE_TAG).assertDoesNotExist()
        compose.onNodeWithText("Код поддержки: $supportCode").assertDoesNotExist()
        compose.onNodeWithText("Код поддержки: SNAPSHOT_PREVIOUS_RESTORED").assertIsDisplayed()
        compose.onNodeWithText("Синтетическое восстановленное расписание").assertIsDisplayed()
        compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).assertIsFocused()
        assertEquals("Bootstrap completion must retry the cold flow exactly once", 2, repository.collections)
    }

    private fun showApp(repository: PrayerScheduleRepository) {
        compose.setContentWithImmediateSchedulePreparation {
            NamazTvApp(
                operatorPreferencesRepository = preferencesRepository,
                operatorPreferencesController = preferences,
                prayerScheduleRepository = repository,
                bootstrapState = bootstrap,
                clock = Clock.fixed(now.value, ZoneOffset.UTC),
                tickIntervalMillis = null,
            )
        }
    }

    private inner class RecoverableScheduleRepository(
        private val initialFailure: Exception?,
    ) : PrayerScheduleRepository {
        var recovered = initialFailure == null
        var collections = 0
            private set

        override fun observeActiveSchedule(): Flow<LocalPrayerSchedule?> = flow {
            collections++
            if (!recovered) throw requireNotNull(initialFailure)
            emit(recoveredSchedule)
            awaitCancellation()
        }
    }

    private fun syntheticSchedule() = LocalPrayerSchedule(
        snapshotId = "synthetic-recovered-previous-2026",
        mosqueId = "synthetic-recovery-mosque",
        mosqueName = "Синтетическое восстановленное расписание",
        timezoneId = "Europe/Ulyanovsk",
        sourceKind = "manual_import",
        authorityName = "Synthetic recovery fixture",
        coverageFrom = "2026-08-20",
        coverageTo = "2026-08-21",
        days = listOf(
            LocalPrayerDay("2026-08-20", "03:12", "05:20", "12:08", "16:45", "18:50", "20:57"),
            LocalPrayerDay("2026-08-21", "03:14", "05:22", "12:08", "16:43", "18:48", "20:55"),
        ),
        diagnostics = LocalSnapshotDiagnostics(
            dataClassification = "synthetic",
            rawSha256 = "a".repeat(64),
            parserVersion = "synthetic-recovery/1",
            approvalId = "synthetic-approval",
            signingKeyId = "synthetic-key",
        ),
    )
}

private class SnapshotRecoveryPreferencesRepository : OperatorPreferencesRepository {
    override val preferences = flowOf(OperatorPreferences())
    override suspend fun setLastSettingsDestination(route: String) = Unit
    override suspend fun setShowIqamahOnSchedule(enabled: Boolean) = unexpectedWrite()
    override suspend fun setScheduleBlockTransparency(percent: Int) = unexpectedWrite()
    override suspend fun setScheduleLayoutMode(mode: ScheduleLayoutMode) = unexpectedWrite()
    override suspend fun setReducedMotion(enabled: Boolean) = unexpectedWrite()
    override suspend fun setLanguageTag(languageTag: String) = unexpectedWrite()
    override suspend fun setScreenRetentionShiftEnabled(enabled: Boolean) = unexpectedWrite()
    override suspend fun setMosquePresentationIdentity(identity: OperatorMosquePresentationIdentity) = unexpectedWrite()
    override suspend fun setBackgroundStyleId(styleId: String) = unexpectedWrite()
    override suspend fun setQrConfiguration(configuration: OperatorQrConfiguration) = unexpectedWrite()
    override suspend fun setIqamahOffset(prayerId: String, offsetMinutes: Int?) = unexpectedWrite()
    override suspend fun setIqamahConfiguration(configuration: OperatorIqamahConfiguration) = unexpectedWrite()
    override suspend fun setDonationConfiguration(configuration: OperatorDonationConfiguration) = unexpectedWrite()
    override suspend fun setDonationImageStyleId(styleId: String) = unexpectedWrite()
    override suspend fun setDisplayMode(mode: OperatorDisplayMode) = unexpectedWrite()

    private fun unexpectedWrite(): Unit = error("Snapshot recovery does not edit operator preferences")
}

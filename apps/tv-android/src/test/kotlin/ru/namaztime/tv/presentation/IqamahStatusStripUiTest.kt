package ru.namaztime.tv.presentation

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.namaztime.tv.domain.QrCodeGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IqamahStatusStripUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun completeSecondaryCountdownAt720p() = assertCountdownFits()

    @Test
    fun completeSecondaryCountdownAt1080p() = assertCountdownFits()

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun completeSecondaryCountdownAt4k() = assertCountdownFits()

    private fun assertCountdownFits() {
        val state = mutableStateOf(fixture())
        val language = mutableStateOf("ru")
        val campaign = QrCampaignUiState(
            "synthetic-strip-campaign", "website", "Садака", null,
            QrCodeGenerator().generate("https://example.org/synthetic-strip"), preview = false,
        )
        compose.setContent {
            AppLanguageProvider(language.value) {
                NamazTvTheme {
                    MainPrayerDisplay(state.value, onOpenSettings = {}, requestInitialFocus = false)
                }
            }
        }

        var sawEllipsizedLabel = false
        for (lang in listOf("ru", "en")) for (qr in listOf(false, true)) {
            for (warning in listOf("none", "source", "recovery")) for (value in listOf("00:40:00", "125:34:56", "—:——:——")) {
                val label = if (lang == "ru") "До следующего пятничного джума-намаза" else "Until the next Friday Jumu’ah prayer"
                compose.runOnIdle {
                    language.value = lang
                    state.value = fixture().copy(
                        countdown = value,
                        nextEventKindLabel = label,
                        campaign = campaign.takeIf { qr },
                        sourceRequiresAttention = warning == "source",
                        supportCode = "SNAPSHOT_PREVIOUS_RESTORED".takeIf { warning == "recovery" },
                        sourceLabel = if (lang == "ru") "ТЕСТОВЫЕ ДАННЫЕ" else "TEST DATA",
                    )
                }
                val scenario = "$lang/qr=$qr/warning=$warning/$value"
                val countdown = compose.onNodeWithTag(IQAMAH_STRIP_COUNTDOWN_TAG, useUnmergedTree = true)
                    .assertIsDisplayed().assertTextEquals(value)
                val layouts = mutableListOf<TextLayoutResult>()
                countdown.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val text = layouts.single()
                assertFalse("$scenario: complete countdown must fit", text.hasVisualOverflow)
                assertEquals("$scenario: all digits laid out", value.length, text.getLineEnd(0, visibleEnd = true))
                val bounds = countdown.fetchSemanticsNode().boundsInRoot
                val strip = compose.onNodeWithTag(IQAMAH_STRIP_TAG).fetchSemanticsNode().boundsInRoot
                assertTrue("$scenario: countdown starts inside strip", bounds.left >= strip.left && bounds.top >= strip.top)
                assertTrue("$scenario: no ancestor clipping", bounds.left + text.size.width <= strip.right + 1f &&
                    bounds.top + text.size.height <= strip.bottom + 1f)

                val event = compose.onNodeWithTag(IQAMAH_STRIP_EVENT_LABEL_TAG, useUnmergedTree = true)
                    .assertIsDisplayed().assertTextEquals(label)
                val labelLayouts = mutableListOf<TextLayoutResult>()
                event.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(labelLayouts) }
                val labelLayout = labelLayouts.single()
                assertTrue("$scenario: retain room for event label", labelLayout.size.width > 0)
                assertTrue("$scenario: label and digits do not overlap", event.fetchSemanticsNode().boundsInRoot.right <= bounds.left)
                sawEllipsizedLabel = sawEllipsizedLabel || labelLayout.isLineEllipsized(0)
                compose.onNodeWithTag(JUMUAH_SESSION_TEST_TAG_PREFIX + "synthetic-friday").assertIsDisplayed()
                if (qr) compose.onNodeWithTag(QR_CAMPAIGN_PANEL_TAG).assertIsDisplayed()
                if (warning == "source") compose.onNodeWithText(state.value.sourceLabel).assertIsDisplayed()
                if (warning == "recovery") {
                    val prefix = if (lang == "ru") "Код поддержки: " else "Support code: "
                    compose.onNodeWithText(prefix + state.value.supportCode).assertIsDisplayed()
                }
            }
        }
        assertTrue("Constrained labels should ellipsize while countdowns remain complete", sawEllipsizedLabel)
    }

    private fun fixture() = PrayerDisplayUiState(
        mosqueName = "Синтетическая мечеть",
        location = null,
        dateLabel = "21 августа 2026",
        weekdayLabel = "Пятница",
        mosqueLocalTime = "12:00:00",
        currentPrayerLabel = "Зухр",
        nextPrayerLabel = "Джума",
        nextEventKindLabel = "До джума-намаза",
        nextEventTime = "12:40",
        countdown = "00:40:00",
        iqamahSummary = IqamahSummaryUiState("Икамат · Зухр", "12:15", null),
        sourceLabel = "ТЕСТОВЫЕ ДАННЫЕ",
        sourceDescription = "Synthetic source for layout tests",
        sourceRequiresAttention = true,
        jumuahSessions = listOf(JumuahDisplaySession("synthetic-friday", "Джума 12:40")),
        rows = listOf("fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha").map {
            PrayerDisplayRow(it, it, "12:00", "12:15")
        },
    )
}

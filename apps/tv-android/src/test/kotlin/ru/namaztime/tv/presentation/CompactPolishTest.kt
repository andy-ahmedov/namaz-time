package ru.namaztime.tv.presentation

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
class CompactPolishTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun compactDisplayShowsExactSecondsAndUpdatesAcrossMinuteBoundary() {
        val state = mutableStateOf(fixture().copy(mosqueLocalTime = "16:58:59", countdown = "00:01:00"))
        compose.setContent {
            AppLanguageProvider("ru") {
                NamazTvTheme { CompactPrayerDisplay(state.value, {}, requestInitialFocus = false) }
            }
        }
        compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG, useUnmergedTree = true)
            .assertTextEquals("16:58:59")
            .assertContentDescriptionEquals("16:58:59")
        compose.onNodeWithTag(COUNTDOWN_TEST_TAG, useUnmergedTree = true)
            .assertTextEquals("00:01:00")
        compose.runOnIdle {
            state.value = state.value.copy(mosqueLocalTime = "16:59:00", countdown = "00:00:59")
        }
        compose.onNodeWithTag(LOCAL_CLOCK_VALUE_TAG, useUnmergedTree = true)
            .assertTextEquals("16:59:00")
        compose.onNodeWithTag(COUNTDOWN_TEST_TAG, useUnmergedTree = true)
            .assertTextEquals("00:00:59")
            .assertContentDescriptionEquals("До следующего события 00:00:59")
        compose.runOnIdle { state.value = state.value.copy(countdown = "—:——:——") }
        compose.onNodeWithTag(COUNTDOWN_TEST_TAG, useUnmergedTree = true)
            .assertTextEquals("—:——:——")
    }

    @Test
    fun longMosqueIdentityUsesTwoReadableLinesWithoutTouchingSettings() {
        val longName = "Синтетическая Местная религиозная организация мусульман Города"
        compose.setContent {
            NamazTvTheme {
                CompactPrayerDisplay(fixture().copy(mosqueName = longName), {}, requestInitialFocus = false)
            }
        }

        val layouts = textLayouts(MOSQUE_NAME_TEST_TAG)
        val layout = layouts.single()
        val name = compose.onNodeWithTag(MOSQUE_NAME_TEST_TAG).fetchSemanticsNode().boundsInRoot
        val brand = compose.onNodeWithTag(BRAND_PILL_TEST_TAG).fetchSemanticsNode().boundsInRoot
        val header = compose.onNodeWithTag(COMPACT_HEADER_TAG).fetchSemanticsNode().boundsInRoot
        val settings = compose.onNodeWithTag(MAIN_DISPLAY_SETTINGS_TAG).fetchSemanticsNode().boundsInRoot
        assertEquals("long identity should use a deliberate two-line hero", 2, layout.lineCount)
        assertFalse(
            "long identity overflow: size=${layout.size}, font=${layout.layoutInput.style.fontSize}, " +
                "lineHeight=${layout.layoutInput.style.lineHeight}, bounds=$name",
            layout.hasVisualOverflow,
        )
        assertTrue("long identity must stay above secondary type", layout.layoutInput.style.fontSize.value >= 18f)
        assertTrue("brand must remain inside header: brand=$brand header=$header", brand.top >= header.top)
        assertTrue("brand must not overlap the identity: brand=$brand name=$name", brand.bottom <= name.top)
        for (index in layout.layoutInput.text.text.indices.filter { layout.layoutInput.text.text[it] != '\n' }) {
            assertFalse(layout.getBoundingBox(index).translate(name.topLeft).overlaps(settings))
        }
    }

    @Test
    fun typographyKeepsRegularInformationSeparateFromHeroValues() {
        compose.setContent { NamazTvTheme { CompactPrayerDisplay(fixture(), {}, requestInitialFocus = false) } }

        assertEquals(FontWeight.Normal, textLayouts("compact-prayer-name-fajr").single().layoutInput.style.fontWeight)
        assertEquals(FontWeight.Normal, textLayouts(DATE_LABEL_TAG).single().layoutInput.style.fontWeight)
        assertEquals(FontWeight.Normal, textLayouts(WEEKDAY_LABEL_TAG).single().layoutInput.style.fontWeight)
        assertEquals(FontWeight.Bold, textLayouts(NEXT_EVENT_NAME_TAG).single().layoutInput.style.fontWeight)
        assertEquals(FontWeight.SemiBold, textLayouts(COUNTDOWN_TEST_TAG).single().layoutInput.style.fontWeight)
        assertEquals(FontWeight.SemiBold, textLayouts(LOCAL_CLOCK_VALUE_TAG).single().layoutInput.style.fontWeight)
    }

    @Test
    fun warningIsABoundedHeaderChipAndApprovedStateAddsNothing() {
        val approved = fixture()
        val state = mutableStateOf(approved)
        compose.setContent { NamazTvTheme { CompactPrayerDisplay(state.value, {}, requestInitialFocus = false) } }
        compose.onNodeWithTag(COMPACT_SOURCE_STATUS_TAG).assertDoesNotExist()

        compose.runOnIdle {
            state.value = approved.copy(sourceRequiresAttention = true, sourceLabel = "НЕ ОДОБРЕНО")
        }
        val chip = compose.onNodeWithTag(COMPACT_SOURCE_STATUS_TAG).assertIsDisplayed()
        chip.assertContentDescriptionEquals("НЕ ОДОБРЕНО")
        val chipBounds = chip.fetchSemanticsNode().boundsInRoot
        val header = compose.onNodeWithTag(COMPACT_HEADER_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(chipBounds.left >= header.left && chipBounds.right <= header.right)
        assertTrue(chipBounds.top >= header.top && chipBounds.bottom <= header.bottom)
    }

    @Test
    fun sixLineCampaignCopyGrowsInsteadOfBecomingMicrocopy() {
        val message = "Первая строка\nВторая строка\nТретья строка\nЧетвёртая строка\nПятая строка\nШестая строка"
        compose.setContent {
            NamazTvTheme {
                CompactPrayerDisplay(
                    fixture().copy(campaign = fixture().campaign!!.copy(subtitle = message)),
                    {},
                    requestInitialFocus = false,
                )
            }
        }

        val layout = textLayouts(QR_CAMPAIGN_SUBTITLE_TAG).single()
        assertFalse(layout.hasVisualOverflow)
        assertTrue("accepted campaign copy must remain TV-readable", layout.layoutInput.style.fontSize.value >= 12f)
        compose.onNodeWithTag(QR_CAMPAIGN_SUBTITLE_TAG).assertTextEquals(message)
    }

    @Test
    fun bothReferencesKeepTheEmphasizedTimeAndArtworkClearOfTheCode() {
        val compact = mutableStateOf(false)
        val state = fixture().copy(
            showIqamahOnSchedule = false,
            campaign = fixture().campaign!!.copy(title = "На нужды мечети", subtitle = null),
        )
        compose.setContent {
            NamazTvTheme {
                if (compact.value) CompactPrayerDisplay(state, {}, requestInitialFocus = false)
                else MainPrayerDisplay(state, {}, requestInitialFocus = false)
            }
        }
        for (right in listOf(false, true)) {
            compose.runOnIdle { compact.value = right }
            val prefix = if (right) "compact" else "standard"
            fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
                .assertIsDisplayed().getUnclippedBoundsInRoot()
            val frame = bounds(QR_ELEGANT_FRAME_TAG)
            val art = bounds(QR_BOTTOM_ORNAMENT_TAG)
            val list = bounds(PRAYER_LIST_CARD_TAG)
            val next = bounds(NEXT_EVENT_CARD_TAG)
            if (right) {
                assertTrue(frame.right < art.left)
                assertTrue(list.right < next.left)
                assertTrue(list.bottom < frame.top)
            } else {
                assertTrue(frame.bottom < art.top)
                assertTrue(next.right < list.left && list.right < frame.left)
                assertTrue(kotlin.math.abs(list.bottom.value - 484f) <= 3f)
            }
            assertEquals(1, textLayouts(MOSQUE_NAME_TEST_TAG).single().lineCount)
            assertEquals(ScheduleVisualStyle.accent, textLayouts("$prefix-adhan-asr").single().layoutInput.style.color)
            assertEquals(ScheduleVisualStyle.accent, textLayouts("$prefix-prayer-name-asr").single().layoutInput.style.color)
            assertEquals(ScheduleVisualStyle.textPrimary, textLayouts("$prefix-adhan-fajr").single().layoutInput.style.color)
            assertEquals(right, textLayouts(COUNTDOWN_TEST_TAG).single().layoutInput.text.spanStyles.isNotEmpty())
            compose.onNodeWithTag(IQAMAH_STRIP_TAG).assertDoesNotExist()
        }
    }

    private fun textLayouts(tag: String): List<TextLayoutResult> {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts
    }

    private fun fixture() = PrayerDisplayUiState(
        mosqueName = "Вторая Соборная Мечеть",
        location = "Ульяновск",
        dateLabel = "6 сентября 2026",
        weekdayLabel = "Воскресенье",
        mosqueLocalTime = "16:58:10",
        currentPrayerLabel = "Зухр",
        nextPrayerLabel = "Аср",
        nextEventKindLabel = "Азан",
        nextEventTime = "17:19",
        countdown = "00:20:50",
        iqamahSummary = null,
        sourceLabel = "ОДОБРЕНО",
        sourceDescription = "Fixture",
        sourceRequiresAttention = false,
        campaign = QrCampaignUiState(
            "fixture",
            "donation",
            "На развитие мечети",
            "Поддержка нашей общины",
            QrCodeGenerator().generate("https://example.org/sadaqah"),
            false,
        ),
        rows = listOf("fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha").zip(
            listOf("Фаджр", "Восход", "Зухр", "Аср", "Магриб", "Иша"),
        ).map { (id, label) ->
            PrayerDisplayRow(
                id,
                label,
                "12:00",
                if (id == "sunrise") null else "12:05",
                isNextEvent = id == "asr",
            )
        },
    )
}

package ru.namaztime.tv.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import ru.namaztime.tv.R
import ru.namaztime.tv.domain.PrayerEventKind
import ru.namaztime.tv.domain.PrayerTimeResolution
import ru.namaztime.tv.repository.LocalPrayerDay
import ru.namaztime.tv.repository.LocalPrayerSchedule
import ru.namaztime.tv.repository.hasPublicSourceQualification
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

const val MAIN_PRAYER_DISPLAY_TAG = "main-prayer-display"
const val MAIN_DISPLAY_SAFE_CONTENT_TAG = "main-display-safe-content"
const val MAIN_DISPLAY_SETTINGS_TAG = "main-display-settings"
const val NEXT_EVENT_CARD_TAG = "next-event-card"
const val LOCAL_CLOCK_CARD_TAG = "local-clock-card"
const val PRAYER_LIST_CARD_TAG = "prayer-list-card"
const val IQAMAH_STRIP_TAG = "iqamah-strip"
const val PRAYER_ROW_TEST_TAG_PREFIX = "prayer-row-"
const val MOSQUE_NAME_TEST_TAG = "mosque-name"
const val COUNTDOWN_TEST_TAG = "next-prayer-countdown"
const val JUMUAH_SESSION_TEST_TAG_PREFIX = "jumuah-session-"
const val BRAND_PILL_TEST_TAG = "brand-pill"
const val PRAYER_TIME_AREA_TEST_TAG_PREFIX = "prayer-time-area-"
const val SUNRISE_CENTERED_TIME_TEST_TAG = "sunrise-centered-time"
const val MAIN_DISPLAY_COMPOSITION_TAG = "reference-display-composition"
const val MOSQUE_LOCATION_ORNAMENT_TAG = "mosque-location-ornament"
const val NEXT_EVENT_DIVIDER_TAG = "next-event-ornament-divider"
const val CLOCK_DIVIDER_TAG = "clock-ornament-divider"
const val CALENDAR_ICON_TAG = "calendar-icon"
const val LOCAL_CLOCK_VALUE_TAG = "mosque-local-clock"
const val NEXT_EVENT_WATERMARK_TAG = "next-event-watermark"
const val BOTTOM_STRIP_ORNAMENT_TAG = "bottom-strip-ornament"
const val NEXT_EVENT_LABEL_TAG = "next-event-label"
const val NEXT_EVENT_NAME_TAG = "next-event-name"
const val DATE_LABEL_TAG = "mosque-local-date"
const val WEEKDAY_LABEL_TAG = "mosque-local-weekday"

internal enum class IqamahPresentation {
    MISSING,
    NOT_APPLICABLE,
}

internal data class PrayerDisplayRow(
    val id: String,
    val label: String,
    val adhan: String,
    val iqamah: String? = null,
    val iqamahPresentation: IqamahPresentation = IqamahPresentation.MISSING,
    val isNextEvent: Boolean = false,
)

internal data class IqamahSummaryUiState(
    val label: String,
    val time: String,
    val countdownLabel: String?,
)

internal data class PrayerDisplayUiState(
    val mosqueName: String,
    val location: String?,
    val dateLabel: String,
    val weekdayLabel: String,
    val mosqueLocalTime: String,
    val currentPrayerLabel: String,
    val nextPrayerLabel: String,
    val nextEventKindLabel: String,
    val nextEventTime: String?,
    val countdown: String,
    val iqamahSummary: IqamahSummaryUiState?,
    val showIqamahOnSchedule: Boolean = true,
    val sourceLabel: String,
    val sourceDescription: String,
    val sourceRequiresAttention: Boolean,
    val supportCode: String? = null,
    val jumuahSessions: List<JumuahDisplaySession> = emptyList(),
    val campaign: QrCampaignUiState? = null,
    val rows: List<PrayerDisplayRow>,
) {
    val eventHeading: String
        get() = nextEventTime?.let { "$nextEventKindLabel  ·  $it" } ?: nextEventKindLabel
}

internal data class JumuahDisplaySession(val id: String, val text: String)

@Composable
internal fun MainPrayerDisplay(
    state: PrayerDisplayUiState,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    requestInitialFocus: Boolean = true,
    retentionOffset: DpOffset = DpOffset.Zero,
) {
    val settingsFocusRequester = remember { FocusRequester() }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().testTag(MAIN_PRAYER_DISPLAY_TAG),
    ) {
        val metrics = MainDisplayMetrics.forHeight(maxHeight)
        TvSafeFrame(
            testTag = MAIN_DISPLAY_SAFE_CONTENT_TAG,
            contentOffset = retentionOffset,
            contentShiftBudget = SCREEN_RETENTION_SHIFT_BUDGET,
        ) {
            Box(Modifier.fillMaxSize()) {
                val compositionWidth = if (state.campaign == null) 0.79f else 0.882f
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth(compositionWidth)
                        .fillMaxHeight()
                        .testTag(MAIN_DISPLAY_COMPOSITION_TAG),
                ) {
                    DisplayHeader(state, metrics)
                    Spacer(Modifier.height(metrics.bodyTopGap))
                    Row(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(metrics.sectionGap),
                    ) {
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            Row(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(metrics.sectionGap),
                            ) {
                                MainLeftColumn(state, metrics, Modifier.weight(1f).fillMaxHeight())
                                PrayerListCard(state, metrics, Modifier.weight(1f).fillMaxHeight())
                            }
                            if (state.showIqamahOnSchedule || state.sourceRequiresAttention || state.supportCode != null) {
                                Spacer(Modifier.height(metrics.stripGap))
                                IqamahStatusStrip(
                                    state,
                                    metrics,
                                    Modifier.fillMaxWidth().height(
                                        if (state.showIqamahOnSchedule) metrics.iqamahStripHeight else metrics.iqamahStripHeight / 2,
                                    ),
                                )
                            }
                        }
                        state.campaign?.let { campaign ->
                            QrCampaignPanel(
                                state = campaign,
                                qrSize = metrics.qrSize,
                                modifier = Modifier.width(metrics.campaignPanelWidth).fillMaxHeight(),
                            )
                        }
                    }
                    if (!state.showIqamahOnSchedule && !state.sourceRequiresAttention && state.supportCode == null) {
                        Spacer(Modifier.height(metrics.bottomBreathingRoom))
                    }
                }
            }
        }
        SettingsButton(
            metrics = metrics,
            settingsFocusRequester = settingsFocusRequester,
            requestInitialFocus = requestInitialFocus,
            onOpenSettings = onOpenSettings,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = metrics.settingsTopMargin, end = metrics.settingsEndMargin),
        )
    }
}

@Composable
private fun MainLeftColumn(
    state: PrayerDisplayUiState,
    metrics: MainDisplayMetrics,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        NextEventCard(state, metrics.scale, Modifier.weight(1f).fillMaxWidth())
        Spacer(Modifier.height(metrics.sectionGap))
        LocalClockCard(
            state,
            metrics.scale,
            Modifier.fillMaxWidth().height(metrics.clockCardHeight),
        )
    }
}

@Composable
private fun DisplayHeader(
    state: PrayerDisplayUiState,
    metrics: MainDisplayMetrics,
) {
    val colors = ScheduleVisualStyle
    Column(
        modifier = Modifier.fillMaxWidth().height(metrics.headerHeight).offset(y = (-12 * metrics.scale).dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.testTag(BRAND_PILL_TEST_TAG)
                .background(colors.surfaceStrong.scheduleBlockColor(), RoundedCornerShape(50))
                .border(.8.dp, colors.textPrimary.copy(alpha = .26f), RoundedCornerShape(50))
                .padding(horizontal = (14 * metrics.scale).dp, vertical = (4 * metrics.scale).dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((5 * metrics.scale).dp),
        ) {
            BrandMark(Modifier.size(metrics.brandIconSize), tint = colors.accent)
            Text("NamazTime", color = colors.textPrimary, fontSize = metrics.brandSize,
                fontWeight = FontWeight.Medium, lineHeight = (18 * metrics.scale).sp)
        }
        FittedDisplayText(state.mosqueName, MOSQUE_NAME_TEST_TAG, metrics.mosqueNameSize.value,
            Modifier.fillMaxWidth().weight(1f).padding(top = (4 * metrics.scale).dp).semantics { heading() }, weight = FontWeight.SemiBold,
            minSize = 14 * metrics.scale, accessibilityDescription = state.mosqueName)
        state.location?.let { ScheduleLocation(it, metrics.scale, compact = false) }
    }
}

@Composable
internal fun SettingsButton(
    metrics: MainDisplayMetrics,
    settingsFocusRequester: FocusRequester,
    requestInitialFocus: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = NamazTvTheme.colors
    val settingsLabel = appString(R.string.open_settings)
    var focused by remember { mutableStateOf(false) }
    val settingsShape = RoundedCornerShape(metrics.settingsCornerRadius)
    LaunchedEffect(requestInitialFocus, settingsFocusRequester) {
        if (requestInitialFocus) {
            withFrameNanos { }
            withFrameNanos { }
            runCatching { settingsFocusRequester.requestFocus() }
        }
    }
    Button(
        onClick = onOpenSettings,
        colors = ButtonDefaults.colors(
            containerColor = colors.surfaceStrong.copy(alpha = 0.46f),
            contentColor = colors.textPrimary,
            focusedContainerColor = colors.surfaceStrong.copy(alpha = 0.76f),
            focusedContentColor = colors.textPrimary,
        ),
        shape = ButtonDefaults.shape(
            shape = settingsShape,
            focusedShape = settingsShape,
            pressedShape = settingsShape,
        ),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        contentPadding = PaddingValues(0.dp),
        modifier = modifier
            .size(metrics.settingsHeight)
            .testTag(MAIN_DISPLAY_SETTINGS_TAG)
            .focusRequester(settingsFocusRequester)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = settingsLabel }
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) ScheduleVisualStyle.accent else ScheduleVisualStyle.surfaceOutline,
                shape = settingsShape,
            ),
    ) {
        SettingsGlyph(
            tint = ScheduleVisualStyle.accent,
            modifier = Modifier.size(metrics.settingsIconSize),
        )
    }
}

@Composable
internal fun ScheduleLocation(location: String, scale: Float, compact: Boolean) {
    Row(Modifier.fillMaxWidth().height(((if (compact) 19 else 21) * scale).dp)
        .testTag(MOSQUE_LOCATION_ORNAMENT_TAG),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        val rule = Modifier.width((66 * scale).dp).height((7 * scale).dp)
        LocationRule(rule)
        FittedDisplayText(location, "schedule-locality", (if (compact) 16 else 18) * scale,
            Modifier.weight(1f, fill = false).padding(horizontal = (15 * scale).dp),
            lineHeightMultiplier = 1.05f, wrapWidth = true)
        LocationRule(rule)
    }
}

@Composable
internal fun CalendarGlyph(
    modifier: Modifier = Modifier,
    tint: Color = NamazTvTheme.colors.accent,
) {
    Canvas(modifier) {
        val strokeWidth = size.minDimension * 0.045f
        val stroke = Stroke(strokeWidth, cap = StrokeCap.Round)
        val left = size.width * 0.14f
        val top = size.height * 0.22f
        val right = size.width * 0.86f
        val bottom = size.height * 0.88f
        drawRoundRect(
            color = tint,
            topLeft = Offset(left, top),
            size = Size(right - left, bottom - top),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.minDimension * 0.09f),
            style = stroke,
        )
        drawLine(tint, Offset(left, size.height * 0.38f), Offset(right, size.height * 0.38f), strokeWidth)
        listOf(0.34f, 0.52f, 0.70f).forEach { x ->
            listOf(0.55f, 0.72f).forEach { y ->
                drawCircle(tint, size.minDimension * 0.025f, Offset(size.width * x, size.height * y))
            }
        }
        drawLine(tint, Offset(size.width * 0.32f, size.height * 0.12f), Offset(size.width * 0.32f, size.height * 0.30f), strokeWidth, StrokeCap.Round)
        drawLine(tint, Offset(size.width * 0.68f, size.height * 0.12f), Offset(size.width * 0.68f, size.height * 0.30f), strokeWidth, StrokeCap.Round)
    }
}

@Composable
internal fun SettingsGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = Stroke(size.minDimension * .065f, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        val gear = Path()
        repeat(8) { tooth ->
            for ((angle, radius) in listOf(-22.5 to .32f, -10.0 to .35f, -6.0 to .43f, 6.0 to .43f, 10.0 to .35f)) {
                val radians = Math.toRadians(angle + tooth * 45.0)
                val x = center.x + kotlin.math.cos(radians).toFloat() * radius * size.minDimension
                val y = center.y + kotlin.math.sin(radians).toFloat() * radius * size.minDimension
                if (tooth == 0 && angle == -22.5) gear.moveTo(x, y) else gear.lineTo(x, y)
            }
        }
        gear.close()
        drawPath(gear, tint, style = stroke)
        drawCircle(tint, size.minDimension * .15f, center, style = stroke)
    }
}

@Composable
internal fun NextEventCard(
    state: PrayerDisplayUiState,
    scale: Float,
    modifier: Modifier,
    compact: Boolean = false,
) {
    val colors = ScheduleVisualStyle
    val hasTime = state.nextEventTime != null
    ScheduleGlassPanel(
        modifier.testTag(NEXT_EVENT_CARD_TAG),
        radius = ((if (compact) 12 else 18) * scale).dp,
        role = ScheduleGlassRole.HERO,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val lanternWidth = minOf(maxWidth * .115f, maxHeight * .19f)
            HangingLantern(Modifier.padding(start = maxWidth * .072f, top = maxHeight * .04f)
                .width(lanternWidth).fillMaxHeight(if (compact) .60f else .53f)
                .testTag(NEXT_EVENT_WATERMARK_TAG))
            Column(
                Modifier.fillMaxSize().padding(top = maxHeight * (if (compact) .055f else .075f),
                    bottom = maxHeight * (if (compact) .085f else .09f)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Leave the lantern its own gutter, even for tomorrow and recovery labels.
                Column(Modifier.fillMaxWidth().weight(if (compact) .55f else .51f)
                    .padding(start = this@BoxWithConstraints.maxWidth * .20f, end = this@BoxWithConstraints.maxWidth * .09f),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    FittedDisplayText(state.eventHeading, NEXT_EVENT_LABEL_TAG, (if (compact) 15 else 20) * scale,
                        Modifier.fillMaxWidth().weight(.4f), color = colors.accent, weight = FontWeight.Medium,
                        minSize = 9 * scale, lineHeightMultiplier = 1.05f)
                    FittedDisplayText(state.nextPrayerLabel, NEXT_EVENT_NAME_TAG, (if (compact) 27 else 36) * scale,
                        Modifier.fillMaxWidth().weight(.6f), weight = FontWeight.Bold, minSize = 11 * scale,
                        maxLines = if (hasTime) 1 else 2)
                }
                if (!hasTime) return@Column
                TvFadingDiamondDivider(
                    Modifier.padding(start = this@BoxWithConstraints.maxWidth * .1f).fillMaxWidth(.65f)
                        .height(((if (compact) 7 else 11) * scale).dp).testTag(NEXT_EVENT_DIVIDER_TAG),
                    tint = colors.accent, filledDiamond = true,
                )
                FittedDisplayText(state.countdown, COUNTDOWN_TEST_TAG, (if (compact) 43 else 55) * scale,
                    Modifier.fillMaxWidth(.96f).weight(if (compact) .45f else .49f),
                    color = colors.accent, weight = FontWeight.SemiBold, minSize = 20 * scale,
                    displayNumeral = compact, tracking = (if (compact) .9f else .3f) * scale, lineHeightMultiplier = 1.05f,
                    accessibilityDescription = appString(R.string.countdown_accessibility, state.countdown))
            }
        }
    }
}

@Composable
internal fun LocalClockCard(
    state: PrayerDisplayUiState,
    scale: Float,
    modifier: Modifier,
    compact: Boolean = false,
) {
    ScheduleGlassPanel(modifier.testTag(LOCAL_CLOCK_CARD_TAG), radius = ((if (compact) 12 else 18) * scale).dp) {
        Column(Modifier.fillMaxSize().padding(
            horizontal = (8 * scale).dp, vertical = ((if (compact) 7 else 13) * scale).dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(if (compact) .96f else .82f).weight(.45f),
                verticalAlignment = Alignment.CenterVertically) {
                CalendarGlyph(Modifier.size(((if (compact) 34 else 39) * scale).dp)
                    .testTag(CALENDAR_ICON_TAG), tint = ScheduleVisualStyle.accent)
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    FittedDisplayText(state.dateLabel, DATE_LABEL_TAG, (if (compact) 16 else 19) * scale,
                        Modifier.fillMaxWidth().weight(1.15f), tracking = .35f * scale)
                    FittedDisplayText(state.weekdayLabel, WEEKDAY_LABEL_TAG, (if (compact) 14 else 16) * scale,
                        Modifier.fillMaxWidth().weight(1f), tracking = .3f * scale)
                }
            }
            if (!compact) TvFadingDiamondDivider(
                Modifier.padding(start = (36 * scale).dp).fillMaxWidth(.6f).height((10 * scale).dp)
                    .testTag(CLOCK_DIVIDER_TAG), tint = ScheduleVisualStyle.accent, filledDiamond = true,
            )
            FittedDisplayText(state.mosqueLocalTime, LOCAL_CLOCK_VALUE_TAG, 39 * scale,
                Modifier.fillMaxWidth().weight(.55f), weight = if (compact) FontWeight.SemiBold else FontWeight.Normal,
                minSize = 20 * scale, displayNumeral = compact, tracking = 1.6f * scale,
                accessibilityDescription = state.mosqueLocalTime)
        }
    }
}

@Composable
internal fun PrayerListCard(
    state: PrayerDisplayUiState,
    metrics: MainDisplayMetrics,
    modifier: Modifier,
) {
    val colors = NamazTvTheme.colors
    ScheduleGlassPanel(
        modifier = modifier.testTag(PRAYER_LIST_CARD_TAG),
        radius = metrics.cardRadius,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (state.showIqamahOnSchedule) metrics.rowHighlightHorizontalInset else (9 * metrics.scale).dp,
                ).padding(
                    top = metrics.gridVerticalPadding,
                    bottom = if (state.showIqamahOnSchedule) metrics.gridVerticalPadding else (55 * metrics.scale).dp,
                ),
        ) {
            if (!state.showIqamahOnSchedule) {
                FittedDisplayText(appString(R.string.compact_prayer_schedule), "schedule-heading", 20 * metrics.scale,
                    Modifier.fillMaxWidth().height((35 * metrics.scale).dp).semantics { heading() },
                    color = ScheduleVisualStyle.accent, weight = FontWeight.SemiBold)
                TvFadingDiamondDivider(Modifier.fillMaxWidth().height((11 * metrics.scale).dp),
                    tint = ScheduleVisualStyle.accent, filledDiamond = true)
            } else PrayerGridHeader(
                metrics,
                Modifier.padding(horizontal = metrics.gridHorizontalPadding),
            )
            state.rows.forEachIndexed { index, row ->
                PrayerGridRow(row, metrics, Modifier.weight(1f), showIqamah = state.showIqamahOnSchedule)
                if (index < state.rows.lastIndex || !state.showIqamahOnSchedule) {
                    TvFadingHairline(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = metrics.gridHorizontalPadding)
                            .height(1.dp),
                        color = ScheduleVisualStyle.separator,
                    )
                }
            }
            if (state.jumuahSessions.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(metrics.jumuahHeight),
                    horizontalArrangement = Arrangement.spacedBy(metrics.inlineGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    state.jumuahSessions.forEach { session ->
                        Text(
                            session.text,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("$JUMUAH_SESSION_TEST_TAG_PREFIX${session.id}")
                                .background(
                                    colors.accentSoft.copy(alpha = 0.16f),
                                    RoundedCornerShape(metrics.rowRadius),
                                )
                                .padding(horizontal = metrics.cellPadding, vertical = 3.dp),
                            color = colors.accent,
                            fontSize = metrics.captionSize,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PrayerGridRow(
    row: PrayerDisplayRow,
    metrics: MainDisplayMetrics,
    modifier: Modifier,
    showIqamah: Boolean,
) {
    val colors = NamazTvTheme.colors
    val iqamahText = row.iqamah ?: "—"
    val spokenIqamah = row.iqamah ?: appString(
        when (row.iqamahPresentation) {
            IqamahPresentation.MISSING -> R.string.iqamah_missing_spoken
            IqamahPresentation.NOT_APPLICABLE -> R.string.iqamah_not_applicable_spoken
        },
    )
    val accessibilitySuffix = if (row.isNextEvent) {
        appString(R.string.next_event_accessibility_suffix)
    } else {
        ""
    }
    val rowDescription = if (!showIqamah) "${row.label}, ${appString(R.string.adhan_column)} ${row.adhan}$accessibilitySuffix" else appString(
        R.string.prayer_row_accessibility,
        row.label,
        row.adhan,
        spokenIqamah,
        accessibilitySuffix,
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .testTag("$PRAYER_ROW_TEST_TAG_PREFIX${row.id}")
            .highlightPrayer(row.isNextEvent, metrics.rowRadius)
            .semantics(mergeDescendants = true) {
                contentDescription = rowDescription
            },
    ) {
        if (!showIqamah) {
            SingleTimePrayerRow(row, metrics.scale, compact = false)
        } else PrayerGridColumns(
            row = row,
            iqamahText = iqamahText,
            metrics = metrics,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = metrics.gridHorizontalPadding),
        )
    }
}

@Composable
private fun PrayerGridHeader(
    metrics: MainDisplayMetrics,
    modifier: Modifier = Modifier,
) {
    val colors = NamazTvTheme.colors
    Row(
        modifier = modifier.fillMaxWidth().height(metrics.gridHeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(metrics.prayerIconSize + metrics.inlineGap))
        Spacer(Modifier.weight(1.25f))
        Row(
            modifier = Modifier.weight(1.55f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GridText(
                appString(R.string.adhan_column),
                1f,
                metrics,
                header = true,
                alignment = TextAlign.Center,
            )
            GridText(
                appString(R.string.iqamah_column),
                1f,
                metrics,
                header = true,
                alignment = TextAlign.Center,
            )
        }
    }
    TvFadingHairline(
        modifier = modifier.fillMaxWidth().height(1.dp),
        color = colors.separator,
    )
}

@Composable
private fun PrayerGridColumns(
    row: PrayerDisplayRow,
    iqamahText: String,
    metrics: MainDisplayMetrics,
    modifier: Modifier = Modifier,
) {
    val colors = NamazTvTheme.colors
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PrayerIcon(
            prayerId = row.id,
            modifier = Modifier.width(metrics.prayerIconSize).height(metrics.prayerIconSize),
        )
        Spacer(Modifier.width(metrics.inlineGap))
        GridText(
            row.label,
            1.25f,
            metrics,
            header = false,
            alignment = TextAlign.Start,
            emphasized = row.isNextEvent,
        )
        Row(
            modifier = Modifier
                .weight(1.55f)
                .fillMaxHeight()
                .testTag("$PRAYER_TIME_AREA_TEST_TAG_PREFIX${row.id}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (row.id == "sunrise") {
                Text(
                    row.adhan,
                    modifier = Modifier.fillMaxWidth().testTag(SUNRISE_CENTERED_TIME_TEST_TAG),
                    color = if (row.isNextEvent) colors.accent else colors.textPrimary,
                    fontSize = metrics.prayerRowSize,
                    fontWeight = if (row.isNextEvent) FontWeight.Medium else FontWeight.Normal,
                    fontFamily = FontFamily.SansSerif,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            } else {
                GridText(
                    row.adhan,
                    1f,
                    metrics,
                    header = false,
                    alignment = TextAlign.Center,
                    emphasized = row.isNextEvent,
                    numeric = true,
                )
                GridText(
                    iqamahText,
                    1f,
                    metrics,
                    header = false,
                    alignment = TextAlign.Center,
                    emphasized = row.isNextEvent,
                    numeric = true,
                )
            }
        }
    }
}

@Composable
private fun RowScope.GridText(
    value: String,
    weight: Float,
    metrics: MainDisplayMetrics,
    header: Boolean,
    alignment: TextAlign,
    emphasized: Boolean = false,
    numeric: Boolean = false,
) {
    val colors = NamazTvTheme.colors
    Text(
        value,
        modifier = Modifier.weight(weight).padding(horizontal = metrics.cellPadding),
        color = when {
            emphasized -> colors.accent
            header -> colors.textSecondary
            else -> colors.textPrimary
        },
        fontSize = if (header) metrics.gridHeaderSize else metrics.prayerRowSize,
        fontWeight = when {
            header -> FontWeight.Normal
            emphasized -> FontWeight.SemiBold
            numeric -> FontWeight.Normal
            else -> FontWeight.Normal
        },
        fontFamily = if (numeric) FontFamily.SansSerif else null,
        textAlign = alignment,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun IqamahStatusStrip(
    state: PrayerDisplayUiState,
    metrics: MainDisplayMetrics,
    modifier: Modifier,
) {
    if (!state.showIqamahOnSchedule) {
        if (state.sourceRequiresAttention || state.supportCode != null) {
            Text(
                state.supportCode?.let { appString(R.string.support_code, it) } ?: state.sourceLabel,
                color = NamazTvTheme.colors.warning,
                fontSize = metrics.secondarySize,
                textAlign = TextAlign.Center,
                modifier = modifier,
            )
        }
        return
    }
    val colors = NamazTvTheme.colors
    TvGlassPanel(
        modifier = modifier.testTag(IQAMAH_STRIP_TAG),
        radius = metrics.cardRadius,
    ) {
        Box(Modifier.fillMaxSize()) {
            TvIslamicGeometricPattern(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(metrics.stripOrnamentWidth)
                    .fillMaxHeight()
                    .testTag(BOTTOM_STRIP_ORNAMENT_TAG),
                intensity = 0.12f,
            )
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = metrics.cardPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(metrics.sectionGap),
            ) {
                IqamahIcon(
                    Modifier.width(metrics.iqamahIconSize).height(metrics.iqamahIconSize),
                    exposeTestTag = true,
                )
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(metrics.inlineGap),
                ) {
                    val summary = state.iqamahSummary
                    if (summary == null) {
                        Text(
                            appString(R.string.iqamah_finished),
                            color = colors.textPrimary,
                            fontSize = metrics.captionSize,
                        )
                    } else {
                        Text(
                            summary.label,
                            color = colors.textSecondary,
                            fontSize = metrics.captionSize,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            summary.time,
                            modifier = Modifier.testTag("iqamah-summary-time"),
                            color = colors.accent,
                            fontSize = metrics.iqamahSize,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.SansSerif,
                            maxLines = 1,
                        )
                    }
                }
                if (state.sourceRequiresAttention || state.supportCode != null) {
                    Text(
                        state.supportCode?.let { appString(R.string.support_code, it) }
                            ?: state.sourceLabel,
                        color = colors.warning,
                        fontSize = metrics.sourceDescriptionSize,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

internal fun LocalPrayerSchedule.toPrayerDisplayUiState(
    resolution: PrayerTimeResolution.Available,
    strings: AppStrings,
    displayIdentity: MosqueDisplayIdentity = toMosqueDisplayIdentity(),
    showIqamahOnSchedule: Boolean = true,
): PrayerDisplayUiState {
    val day = requireNotNull(days.firstOrNull { it.localDate == resolution.localDate.toString() }) {
        "resolved date is outside the local snapshot"
    }
    val dateLabel = resolution.localDate.format(
        DateTimeFormatter.ofPattern("d MMMM yyyy", strings.locale),
    )
    val weekdayLabel = resolution.localDate
        .format(DateTimeFormatter.ofPattern("EEEE", strings.locale))
        .replaceFirstChar { character -> character.titlecase(strings.locale) }
    val qualifiedFreshThrough = diagnostics?.qualification?.freshThrough?.let { value ->
        runCatching { LocalDate.parse(value) }.getOrNull()
    }
    val qualificationNeedsRefresh = hasPublicSourceQualification &&
        (qualifiedFreshThrough == null || resolution.localDate.isAfter(qualifiedFreshThrough))
    val sourceLabel = when {
        diagnostics == null -> strings.get(R.string.source_unverified)
        !hasPublicSourceQualification && diagnostics.approvalStatus != "approved" -> strings.get(R.string.source_not_approved)
        diagnostics.dataClassification == "synthetic" -> strings.get(R.string.source_test_data)
        sourceKind == "calculation_profile" -> strings.get(R.string.source_calculated_unofficial)
        qualificationNeedsRefresh -> strings.get(R.string.source_qualification_stale)
        hasPublicSourceQualification && diagnostics.dataClassification == "production" -> strings.get(R.string.source_qualified)
        diagnostics.dataClassification == "production" -> strings.get(R.string.source_approved)
        else -> strings.get(R.string.source_unverified)
    }
    val sourceRequiresAttention = diagnostics == null ||
        (!hasPublicSourceQualification && diagnostics.approvalStatus != "approved") ||
        qualificationNeedsRefresh ||
        diagnostics.dataClassification != "production" ||
        sourceKind == "calculation_profile"
    val nextEvent = resolution.nextEvent
    // Visibility belongs to the resolved mosque day. Keep the operator preference intact.
    val showIqamahToday = showIqamahOnSchedule && resolution.prayers.values.any { it.iqamah != null }
    return PrayerDisplayUiState(
        mosqueName = displayIdentity.name,
        location = displayIdentity.locality,
        dateLabel = dateLabel,
        weekdayLabel = weekdayLabel,
        mosqueLocalTime = resolution.localTime.format(CLOCK_FORMAT),
        currentPrayerLabel = prayerLabel(resolution.currentPrayer, strings),
        nextPrayerLabel = nextEvent?.let { event ->
            val label = resolution.eventLabel(event, strings)
            if (event.localDate != resolution.localDate) {
                strings.get(R.string.event_tomorrow_label, label)
            } else {
                label
            }
        } ?: strings.get(R.string.no_future_event),
        nextEventKindLabel = when (nextEvent?.kind) {
            PrayerEventKind.ADHAN -> strings.get(R.string.until_adhan)
            PrayerEventKind.IQAMAH -> strings.get(R.string.until_iqamah)
            PrayerEventKind.JUMUAH -> strings.get(R.string.until_jumuah)
            null -> strings.get(R.string.events_completed)
        },
        nextEventTime = nextEvent?.localTime?.format(PRAYER_TIME_FORMAT),
        countdown = resolution.countdownSeconds?.let(::formatCountdown) ?: "—:——:——",
        showIqamahOnSchedule = showIqamahToday,
        iqamahSummary = if (showIqamahToday) resolution.nextIqamahSummary(strings) else null,
        sourceLabel = sourceLabel,
        sourceDescription = attribution ?: authorityName,
        sourceRequiresAttention = sourceRequiresAttention,
        supportCode = null,
        jumuahSessions = resolution.jumuahSessions.map { session ->
            JumuahDisplaySession(
                id = session.id,
                text = "${session.label} ${session.salahTime.format(PRAYER_TIME_FORMAT)}",
            )
        },
        rows = day.toDisplayRows(resolution, strings).map { row ->
            if (showIqamahToday) row else row.copy(iqamah = null)
        },
    )
}

private fun PrayerTimeResolution.Available.nextIqamahSummary(strings: AppStrings): IqamahSummaryUiState? {
    if (nextEvent?.localDate != localDate) return null
    val preferred = nextEvent.prayer
        ?.let(prayers::get)
        ?.takeIf { prayer -> prayer.iqamah?.isBefore(localTime) == false }
        ?: prayers.values.asSequence()
            .filter { prayer -> prayer.iqamah?.isBefore(localTime) == false }
            .sortedBy { prayer -> prayer.iqamah }
            .firstOrNull()
        ?: return null
    val time = preferred.iqamah ?: return null
    val isCountdownTarget = nextEvent.kind == PrayerEventKind.IQAMAH &&
        nextEvent.prayer == preferred.id && nextEvent.localTime == time
    return IqamahSummaryUiState(
        label = strings.get(R.string.iqamah_for_prayer, prayerLabel(preferred.id, strings)),
        time = time.format(PRAYER_TIME_FORMAT),
        countdownLabel = if (isCountdownTarget) {
            countdownSeconds?.let { strings.get(R.string.iqamah_countdown, formatCountdown(it)) }
        } else {
            null
        },
    )
}

private fun LocalPrayerDay.toDisplayRows(
    resolution: PrayerTimeResolution.Available,
    strings: AppStrings,
): List<PrayerDisplayRow> = listOf(
    prayerRow("fajr", prayerLabel("fajr", strings), fajr, resolution),
    PrayerDisplayRow(
        "sunrise",
        prayerLabel("sunrise", strings),
        sunrise,
        iqamahPresentation = IqamahPresentation.NOT_APPLICABLE,
        isNextEvent = resolution.isCurrentDateNextPrayer("sunrise"),
    ),
    prayerRow("dhuhr", prayerLabel("dhuhr", strings), dhuhr, resolution),
    prayerRow("asr", prayerLabel("asr", strings), asr, resolution),
    prayerRow("maghrib", prayerLabel("maghrib", strings), maghrib, resolution),
    prayerRow("isha", prayerLabel("isha", strings), isha, resolution),
)

private fun prayerRow(
    id: String,
    label: String,
    adhan: String,
    resolution: PrayerTimeResolution.Available,
): PrayerDisplayRow = PrayerDisplayRow(
    id = id,
    label = label,
    adhan = adhan,
    iqamah = resolution.prayers[id]?.iqamah?.format(PRAYER_TIME_FORMAT),
    isNextEvent = resolution.isCurrentDateNextPrayer(id),
)

private fun PrayerTimeResolution.Available.isCurrentDateNextPrayer(prayer: String): Boolean =
    nextEvent?.prayer == prayer && nextEvent.localDate == localDate

private fun prayerLabel(id: String, strings: AppStrings): String {
    val resource = when (id) {
        "fajr" -> R.string.prayer_fajr
        "sunrise" -> R.string.prayer_sunrise
        "dhuhr" -> R.string.prayer_dhuhr
        "asr" -> R.string.prayer_asr
        "maghrib" -> R.string.prayer_maghrib
        "isha" -> R.string.prayer_isha
        "jumuah" -> R.string.prayer_jumuah
        else -> return id
    }
    return strings.get(resource)
}

private fun PrayerTimeResolution.Available.eventLabel(
    event: ru.namaztime.tv.domain.PrayerEvent,
    strings: AppStrings,
): String = when (event.kind) {
    PrayerEventKind.ADHAN, PrayerEventKind.IQAMAH -> prayerLabel(requireNotNull(event.prayer), strings)
    PrayerEventKind.JUMUAH -> strings.get(
        R.string.event_jumuah_label,
        jumuahSessions.firstOrNull { it.id == event.jumuahSessionId }?.label.orEmpty(),
    ).let { formatted ->
        val sessionLabel = jumuahSessions
            .firstOrNull { it.id == event.jumuahSessionId }
            ?.label
            .orEmpty()
        if (sessionLabel.lowercase(strings.locale).let { it.contains("джум") || it.contains("jumu") }) {
            sessionLabel
        } else {
            formatted
        }
    }
}

private fun formatCountdown(seconds: Long): String {
    val hours = seconds / 3_600
    val minutes = seconds % 3_600 / 60
    val remainingSeconds = seconds % 60
    return "%02d:%02d:%02d".format(Locale.ROOT, hours, minutes, remainingSeconds)
}

private val CLOCK_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val PRAYER_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

internal data class MainDisplayMetrics(
    val scale: Float,
    val sectionGap: Dp,
    val bodyTopGap: Dp,
    val stripGap: Dp,
    val inlineGap: Dp,
    val cardPadding: Dp,
    val gridHorizontalPadding: Dp,
    val rowHighlightHorizontalInset: Dp,
    val gridVerticalPadding: Dp,
    val cellPadding: Dp,
    val headerHeight: Dp,
    val settingsHeight: Dp,
    val settingsTopMargin: Dp,
    val settingsEndMargin: Dp,
    val settingsCornerRadius: Dp,
    val clockCardHeight: Dp,
    val iqamahStripHeight: Dp,
    val bottomBreathingRoom: Dp,
    val campaignPanelWidth: Dp,
    val qrSize: Dp,
    val stripOrnamentWidth: Dp,
    val gridHeaderHeight: Dp,
    val jumuahHeight: Dp,
    val cardRadius: Dp,
    val rowRadius: Dp,
    val mosqueNameSize: TextUnit,
    val iqamahSize: TextUnit,
    val prayerRowSize: TextUnit,
    val gridHeaderSize: TextUnit,
    val secondarySize: TextUnit,
    val captionSize: TextUnit,
    val sourceDescriptionSize: TextUnit,
    val brandIconSize: Dp,
    val prayerIconSize: Dp,
    val iqamahIconSize: Dp,
    val settingsIconSize: Dp,
    val brandSize: TextUnit,
) {
    companion object {
        fun forHeight(height: Dp): MainDisplayMetrics = if (height < 600.dp) {
            MainDisplayMetrics(
                scale = 1f,
                sectionGap = 7.dp,
                bodyTopGap = 6.dp,
                stripGap = 13.dp,
                inlineGap = 8.dp,
                cardPadding = 16.dp,
                gridHorizontalPadding = 17.dp,
                rowHighlightHorizontalInset = 4.dp,
                gridVerticalPadding = 9.dp,
                cellPadding = 3.dp,
                headerHeight = 86.dp,
                settingsHeight = 38.dp,
                settingsTopMargin = 23.dp,
                settingsEndMargin = 26.dp,
                settingsCornerRadius = 11.dp,
                clockCardHeight = 132.dp,
                iqamahStripHeight = 52.dp,
                bottomBreathingRoom = 29.dp,
                campaignPanelWidth = 215.dp,
                qrSize = 132.dp,
                stripOrnamentWidth = 132.dp,
                gridHeaderHeight = 16.dp,
                jumuahHeight = 24.dp,
                cardRadius = 19.dp,
                rowRadius = 11.dp,
                mosqueNameSize = 32.sp,
                iqamahSize = 21.sp,
                prayerRowSize = 17.sp,
                gridHeaderSize = 12.sp,
                secondarySize = 14.sp,
                captionSize = 13.sp,
                sourceDescriptionSize = 10.sp,
                brandIconSize = 18.dp,
                prayerIconSize = 25.dp,
                iqamahIconSize = 24.dp,
                settingsIconSize = 22.dp,
                brandSize = 15.sp,
            )
        } else {
            MainDisplayMetrics(
                scale = 4f / 3f,
                sectionGap = 10.dp,
                bodyTopGap = 10.dp,
                stripGap = 17.dp,
                inlineGap = 10.dp,
                cardPadding = 24.dp,
                gridHorizontalPadding = 23.dp,
                rowHighlightHorizontalInset = 5.dp,
                gridVerticalPadding = 12.dp,
                cellPadding = 5.dp,
                headerHeight = 114.dp,
                settingsHeight = 49.dp,
                settingsTopMargin = 28.dp,
                settingsEndMargin = 35.dp,
                settingsCornerRadius = 14.dp,
                clockCardHeight = 176.dp,
                iqamahStripHeight = 69.dp,
                bottomBreathingRoom = 39.dp,
                campaignPanelWidth = 287.dp,
                qrSize = 174.dp,
                stripOrnamentWidth = 176.dp,
                gridHeaderHeight = 22.dp,
                jumuahHeight = 30.dp,
                cardRadius = 24.dp,
                rowRadius = 15.dp,
                mosqueNameSize = 41.sp,
                iqamahSize = 28.sp,
                prayerRowSize = 23.sp,
                gridHeaderSize = 15.sp,
                secondarySize = 18.sp,
                captionSize = 16.sp,
                sourceDescriptionSize = 13.sp,
                brandIconSize = 24.dp,
                prayerIconSize = 34.dp,
                iqamahIconSize = 32.dp,
                settingsIconSize = 29.dp,
                brandSize = 18.sp,
            )
        }
    }
}

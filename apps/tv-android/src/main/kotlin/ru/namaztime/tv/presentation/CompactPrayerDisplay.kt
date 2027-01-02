package ru.namaztime.tv.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import ru.namaztime.tv.R
import androidx.compose.ui.unit.Dp

const val COMPACT_RIGHT_RAIL_TAG = "compact-right-rail"
internal const val COMPACT_HEADER_TAG = "compact-header"
internal const val COMPACT_SCHEDULE_HEADING_TAG = "compact-schedule-heading"
internal const val COMPACT_SOURCE_STATUS_TAG = "compact-source-status"

/** Compact-only rendering of the same immutable projection consumed by STANDARD. */
@Composable
internal fun CompactPrayerDisplay(
    state: PrayerDisplayUiState,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    retentionOffset: DpOffset = DpOffset.Zero,
    requestInitialFocus: Boolean = true,
) {
    val focusRequester = remember { FocusRequester() }
    BoxWithConstraints(modifier.fillMaxSize().testTag(MAIN_PRAYER_DISPLAY_TAG)) {
        val scale = maxHeight.value / 540f
        val safe = TvSafeFrameInsets.forSize(maxWidth, maxHeight)
        val left = maxWidth / 2 + SCREEN_RETENTION_SHIFT_BUDGET + 2.dp
        val top = safe.vertical + SCREEN_RETENTION_SHIFT_BUDGET - (3 * scale).dp
        val railWidth = maxWidth - left - safe.horizontal - SCREEN_RETENTION_SHIFT_BUDGET
        val railHeight = maxHeight - top - (37 * scale).dp
        val metrics = MainDisplayMetrics.forHeight(maxHeight)
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val campaignMetrics = state.campaign?.let { campaign ->
            val qrSize = maxOf((112 * scale).dp, with(density) { (campaign.qrCode.moduleCount * 2).toDp() })
            val textWidth = with(density) { (railWidth - qrSize - (52 * scale).dp).roundToPx() }
            val titleSize = (if (campaign.title.length > 55) 12 else 19) * scale
            val subtitleSize = when {
                campaign.subtitle.orEmpty().count { it == '\n' } >= 3 -> 12
                campaign.subtitle.orEmpty().length > 100 -> 13
                else -> 16
            } * scale
            fun height(text: String, fontSize: Float): Dp = with(density) {
                measurer.measure(text, TextStyle(fontSize = fontSize.sp, lineHeight = (fontSize * 1.05f).sp),
                    constraints = Constraints(maxWidth = textWidth)).size.height.toDp()
            }
            val titleHeight = maxOf((29 * scale).dp, height(campaign.title, titleSize))
            val subtitleHeight = campaign.subtitle?.let { height(it, subtitleSize) } ?: 0.dp
            CompactCampaignMetrics(qrSize, titleSize, titleHeight, subtitleSize,
                maxOf((138 * scale).dp, qrSize + (24 * scale).dp,
                    titleHeight + subtitleHeight + (54 * scale).dp))
        }
        Column(
            Modifier.offset(left + retentionOffset.x, top + retentionOffset.y)
                .width(railWidth).height(railHeight).testTag(COMPACT_RIGHT_RAIL_TAG),
            verticalArrangement = Arrangement.spacedBy((8 * scale).dp),
        ) {
            Box(Modifier.fillMaxWidth().height((116 * scale).dp - top - (8 * scale).dp)
                .testTag(COMPACT_HEADER_TAG)) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(
                        Modifier.testTag(BRAND_PILL_TEST_TAG)
                            .background(ScheduleVisualStyle.surfaceStrong.copy(alpha = .76f).scheduleBlockColor(), RoundedCornerShape(50))
                            .border(.5.dp, ScheduleVisualStyle.surfaceOutline, RoundedCornerShape(50))
                            .padding(horizontal = (12 * scale).dp, vertical = (2 * scale).dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy((5 * scale).dp),
                    ) {
                        BrandMark(Modifier.size((18 * scale).dp), tint = ScheduleVisualStyle.accent)
                        Text("NamazTime", color = ScheduleVisualStyle.textPrimary,
                            fontSize = (13 * scale).sp, lineHeight = (15 * scale).sp)
                    }
                    FittedDisplayText(compactMosqueIdentityPresentation(state.mosqueName), MOSQUE_NAME_TEST_TAG, 28 * scale,
                        Modifier.fillMaxWidth().weight(1f).padding(horizontal = (40 * scale).dp).semantics { heading() },
                        weight = FontWeight.SemiBold, maxLines = if (state.mosqueName.length > 32 || '\n' in state.mosqueName) 2 else 1,
                        minSize = 18 * scale,
                        accessibilityDescription = state.mosqueName, lineHeightMultiplier = 1.04f)
                    state.location?.let { ScheduleLocation(it, scale, compact = true) }
                }
                Box(Modifier.align(Alignment.TopEnd)) {
                    SettingsButton(metrics, focusRequester, requestInitialFocus, onOpenSettings)
                }
                if (state.sourceRequiresAttention || state.supportCode != null) {
                    CompactStatusChip(
                        label = state.supportCode?.let { appString(R.string.support_code, it) } ?: state.sourceLabel,
                        scale = scale,
                        modifier = Modifier.align(Alignment.TopStart),
                    )
                }
            }
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy((8 * scale).dp)) {
                CompactScheduleCard(state, scale, Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy((6 * scale).dp)) {
                    NextEventCard(state, scale, Modifier.fillMaxWidth().weight(1.3f), compact = true)
                    LocalClockCard(state, scale, Modifier.fillMaxWidth().weight(1f), compact = true)
                }
            }
            state.campaign?.let {
                CompactCampaignCard(it, scale, requireNotNull(campaignMetrics), Modifier.fillMaxWidth().height(campaignMetrics.height))
            }
        }
    }
}

@Composable
private fun CompactStatusChip(
    label: String,
    scale: Float,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape((8 * scale).dp)
    val warning = NamazTvTheme.colors.warning
    Row(
        modifier = modifier
            .widthIn(max = (128 * scale).dp)
            .height((22 * scale).dp)
            .background(ScheduleVisualStyle.warningSurface, shape)
            .border(.6.dp, ScheduleVisualStyle.warningOutline, shape)
            .padding(horizontal = (7 * scale).dp, vertical = (2 * scale).dp)
            .testTag(COMPACT_SOURCE_STATUS_TAG)
            .semantics(mergeDescendants = true) { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((5 * scale).dp),
    ) {
        Canvas(Modifier.size((7 * scale).dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension * .46f
            drawPath(
                Path().apply {
                    moveTo(center.x, center.y - radius)
                    lineTo(center.x + radius, center.y)
                    lineTo(center.x, center.y + radius)
                    lineTo(center.x - radius, center.y)
                    close()
                },
                warning,
            )
        }
        FittedDisplayText(
            value = label,
            tag = "compact-source-status-label",
            size = 10 * scale,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            color = warning,
            align = TextAlign.Start,
            minSize = 8 * scale,
        )
    }
}

@Composable
private fun CompactScheduleCard(state: PrayerDisplayUiState, scale: Float, modifier: Modifier) {
    val colors = ScheduleVisualStyle
    ScheduleGlassPanel(modifier.testTag(PRAYER_LIST_CARD_TAG), radius = (12 * scale).dp) {
        Column(Modifier.fillMaxSize().padding((6 * scale).dp).padding(bottom = (8 * scale).dp)) {
            FittedDisplayText(appString(R.string.compact_prayer_schedule), COMPACT_SCHEDULE_HEADING_TAG,
                18 * scale, Modifier.fillMaxWidth().height((28 * scale).dp).semantics { heading() }, color = colors.accent, weight = FontWeight.SemiBold)
            CompactDivider(Modifier.fillMaxWidth().height((8 * scale).dp))
            if (state.showIqamahOnSchedule) {
                Row(Modifier.fillMaxWidth().height((17 * scale).dp), horizontalArrangement = Arrangement.End) {
                    FittedDisplayText(appString(R.string.adhan_column), "compact-adhan-heading", 10 * scale, Modifier.width((43 * scale).dp))
                    FittedDisplayText(appString(R.string.iqamah_column), "compact-iqamah-heading", 10 * scale, Modifier.width((43 * scale).dp))
                }
            }
            state.rows.forEachIndexed { index, row ->
                val suffix = if (row.isNextEvent) appString(R.string.next_event_accessibility_suffix) else ""
                val spokenIqamah = row.iqamah ?: appString(if (row.iqamahPresentation == IqamahPresentation.NOT_APPLICABLE)
                    R.string.iqamah_not_applicable_spoken else R.string.iqamah_missing_spoken)
                val description = if (state.showIqamahOnSchedule) appString(R.string.prayer_row_accessibility,
                    row.label, row.adhan, spokenIqamah, suffix)
                else "${row.label}, ${appString(R.string.adhan_column)} ${row.adhan}$suffix"
                Box(Modifier.fillMaxWidth().weight(1f).testTag(PRAYER_ROW_TEST_TAG_PREFIX + row.id)
                    .highlightPrayer(row.isNextEvent, (7 * scale).dp)
                    .semantics(mergeDescendants = true) { contentDescription = description }) {
                    if (state.showIqamahOnSchedule) {
                        Row(Modifier.fillMaxSize().padding(horizontal = (7 * scale).dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((6 * scale).dp)) {
                            PrayerIcon(row.id, Modifier.size((21 * scale).dp), tint = colors.accent, strokeFraction = .05f)
                            val tint = if (row.isNextEvent) colors.accent else colors.textPrimary
                            FittedDisplayText(row.label, "compact-prayer-name-${row.id}", 14 * scale,
                                Modifier.weight(1f).fillMaxHeight(), align = TextAlign.Start, color = tint, minSize = 11 * scale)
                            FittedDisplayText(row.adhan, "compact-adhan-${row.id}", 18 * scale,
                                Modifier.width((43 * scale).dp).fillMaxHeight(), color = tint,
                                weight = FontWeight.SemiBold, align = TextAlign.End, minSize = 12 * scale)
                            FittedDisplayText(row.iqamah ?: "—", "compact-iqamah-${row.id}", 15 * scale,
                                Modifier.width((38 * scale).dp).fillMaxHeight(), color = colors.textSecondary, align = TextAlign.End)
                        }
                    } else SingleTimePrayerRow(row, scale, compact = true)
                }
                if (index < state.rows.lastIndex) TvFadingHairline(Modifier.fillMaxWidth().height(.5.dp), colors.separator)
            }
            state.jumuahSessions.forEach { session ->
                FittedDisplayText(session.text, JUMUAH_SESSION_TEST_TAG_PREFIX + session.id, 11 * scale,
                    Modifier.fillMaxWidth().height((17 * scale).dp), color = colors.accent)
            }
        }
    }
}

@Composable
internal fun SingleTimePrayerRow(row: PrayerDisplayRow, scale: Float, compact: Boolean) {
    val prefix = if (compact) "compact" else "standard"
    val colors = ScheduleVisualStyle
    val tint = if (row.isNextEvent) colors.accent else colors.textPrimary
    Row(Modifier.fillMaxSize().padding(horizontal = ((if (compact) 9 else 11) * scale).dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(((if (compact) 10 else 12) * scale).dp)) {
        PrayerIcon(row.id, Modifier.size(((if (compact) 26 else 31) * scale).dp),
            tint = colors.accent, strokeFraction = .05f)
        FittedDisplayText(row.label, "$prefix-prayer-name-${row.id}", (if (compact) 17.5f else 20f) * scale,
            Modifier.weight(1f).fillMaxHeight(), align = TextAlign.Start, minSize = 10 * scale,
            color = tint, weight = if (row.isNextEvent) FontWeight.SemiBold else FontWeight.Normal)
        FittedDisplayText(row.adhan, "$prefix-adhan-${row.id}", 23 * scale,
            Modifier.width(((if (compact) 62 else 66) * scale).dp).fillMaxHeight(),
            color = tint, weight = FontWeight.SemiBold, align = TextAlign.End,
            minSize = 12 * scale, lineHeightMultiplier = 1.05f, tracking = .28f * scale)
    }
}

@Composable
private fun CompactCampaignCard(state: QrCampaignUiState, scale: Float, metrics: CompactCampaignMetrics, modifier: Modifier) {
    ScheduleGlassPanel(
        modifier.testTag(QR_CAMPAIGN_PANEL_TAG),
        radius = (12 * scale).dp,
        role = ScheduleGlassRole.DEEP,
        accented = true,
    ) {
        Box(Modifier.fillMaxSize()) {
            CampaignRosette(Modifier.align(Alignment.TopEnd).offset(x = (14 * scale).dp)
                .size((106 * scale).dp).testTag(QR_BOTTOM_ORNAMENT_TAG))
            Row(Modifier.fillMaxSize().padding((8 * scale).dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((10 * scale).dp)) {
                ReferenceQrCode(state, metrics.qrSize, Modifier.testTag(QR_ELEGANT_FRAME_TAG), framePadding = (4 * scale).dp)
                CompactVerticalDivider(Modifier.width((8 * scale).dp).fillMaxHeight(.88f).testTag(QR_ORNAMENT_DIVIDER_TAG))
                Column(Modifier.weight(1f).fillMaxHeight().padding(bottom = if (state.subtitle == null) (35 * scale).dp else 0.dp),
                    verticalArrangement = Arrangement.Center) {
                    FittedDisplayText(appString(campaignKindResource(state.kind)), "compact-campaign-kind", 25 * scale,
                        Modifier.fillMaxWidth().height((29 * scale).dp), color = ScheduleVisualStyle.accent, weight = FontWeight.SemiBold, align = TextAlign.Start)
                    FittedDisplayText(state.title, QR_CAMPAIGN_TITLE_TAG, metrics.titleSize,
                        Modifier.fillMaxWidth().height(metrics.titleHeight), align = TextAlign.Start,
                        maxLines = Int.MAX_VALUE, minSize = metrics.titleSize, lineHeightMultiplier = 1.05f)
                    state.subtitle?.let {
                        FittedDisplayText(it, QR_CAMPAIGN_SUBTITLE_TAG, metrics.subtitleSize,
                            Modifier.fillMaxWidth().weight(1f), color = ScheduleVisualStyle.textSecondary,
                            align = TextAlign.Start, maxLines = Int.MAX_VALUE, minSize = metrics.subtitleSize,
                            lineHeightMultiplier = 1.05f)
                    }
                }
            }
        }
    }
}

private data class CompactCampaignMetrics(
    val qrSize: Dp, val titleSize: Float, val titleHeight: Dp, val subtitleSize: Float, val height: Dp,
)

/** Fit actual font metrics to the allocated box; never silently ellipsize allowed copy. */
@Composable
internal fun FittedDisplayText(
    value: String, tag: String, size: Float, modifier: Modifier = Modifier,
    color: Color = ScheduleVisualStyle.textPrimary, weight: FontWeight = FontWeight.Normal,
    align: TextAlign = TextAlign.Center, maxLines: Int = 1, minSize: Float = size * .7f,
    displayNumeral: Boolean = false, accessibilityDescription: String? = null,
    lineHeightMultiplier: Float = 1.15f, wrapWidth: Boolean = false,
    tracking: Float = 0f,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier, contentAlignment = when (align) {
        TextAlign.Start -> Alignment.CenterStart
        TextAlign.End -> Alignment.CenterEnd
        else -> Alignment.Center
    }) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        fun text(fontSize: Float): AnnotatedString = if (displayNumeral && value.count { it == ':' } == 2) {
            buildAnnotatedString {
                append(value.substringBeforeLast(':'))
                withStyle(SpanStyle(fontSize = (fontSize * .70f).sp)) { append(":" + value.substringAfterLast(':')) }
            }
        } else AnnotatedString(value)
        val style = remember(
            value,
            size,
            minSize,
            width,
            height,
            maxLines,
            weight,
            density,
            displayNumeral,
            lineHeightMultiplier,
            tracking,
        ) {
            val candidates = generateSequence(size) { (it - .5f).takeIf { next -> next >= minSize } }.toList() + minSize
            candidates.asSequence().map {
                TextStyle(
                    fontSize = it.sp,
                    lineHeight = (it * lineHeightMultiplier).sp,
                    fontWeight = weight,
                    fontFeatureSettings = "tnum",
                    letterSpacing = tracking.sp,
                )
            }
                .firstOrNull { candidate ->
                    val measured = measurer.measure(text(candidate.fontSize.value), candidate, maxLines = maxLines,
                        constraints = Constraints(maxWidth = width, maxHeight = height))
                    !measured.hasVisualOverflow
                } ?: TextStyle(
                    fontSize = minSize.sp,
                    lineHeight = (minSize * lineHeightMultiplier).sp,
                    fontWeight = weight,
                    fontFeatureSettings = "tnum",
                    letterSpacing = tracking.sp,
                )
        }
        Text(text(style.fontSize.value), (if (wrapWidth) Modifier else Modifier.fillMaxWidth()).testTag(tag).then(
            if (accessibilityDescription == null) Modifier else Modifier.semantics {
                contentDescription = accessibilityDescription
            },
        ), color = color, style = style,
            textAlign = align, maxLines = maxLines)
    }
}

@Composable
private fun CompactVerticalDivider(modifier: Modifier) {
    val tint = ScheduleVisualStyle.accentOutline
    Canvas(modifier) {
        val x = size.width / 2
        val y = size.height / 2
        val radius = size.width * .4f
        val brush = Brush.verticalGradient(listOf(Color.Transparent, tint, Color.Transparent))
        drawLine(brush, Offset(x, 0f), Offset(x, y - radius * 1.8f), .7.dp.toPx())
        drawLine(brush, Offset(x, y + radius * 1.8f), Offset(x, size.height), .8.dp.toPx())
        drawPath(Path().apply {
            moveTo(x, y - radius); lineTo(x + radius, y); lineTo(x, y + radius)
            lineTo(x - radius, y); close()
        }, tint)
    }
}

internal fun compactMosqueIdentityPresentation(name: String): String {
    if (name.length <= 32 || '\n' in name) return name
    val breakIndex = name.indices
        .filter { name[it].isWhitespace() }
        .minByOrNull { index -> kotlin.math.abs(index - (name.length - index - 1)) }
        ?: return name
    return name.substring(0, breakIndex).trimEnd() + "\n" + name.substring(breakIndex + 1).trimStart()
}

@Composable
private fun CompactDivider(
    modifier: Modifier,
    diamondPosition: OrnamentDiamondPosition = OrnamentDiamondPosition.CENTER,
) = TvFadingDiamondDivider(modifier, tint = ScheduleVisualStyle.accentOutline,
    diamondPosition = diamondPosition, filledDiamond = true)

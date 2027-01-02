package ru.namaztime.tv.presentation

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import ru.namaztime.tv.R
import ru.namaztime.tv.domain.QrCodeMatrix
import ru.namaztime.tv.domain.ResolvedCampaign
import ru.namaztime.tv.repository.OperatorQrTextFitPolicy

const val QR_CAMPAIGN_PANEL_TAG = "qr-campaign-panel"
const val QR_CAMPAIGN_PREVIEW_TAG = "qr-campaign-preview"
const val QR_CODE_IMAGE_TAG = "qr-code-image"
const val QR_CAMPAIGN_TITLE_TAG = "qr-campaign-title"
const val QR_CAMPAIGN_SUBTITLE_TAG = "qr-campaign-subtitle"
const val QR_ORNAMENT_DIVIDER_TAG = "qr-ornament-divider"
const val QR_ELEGANT_FRAME_TAG = "qr-elegant-frame"
const val QR_BOTTOM_ORNAMENT_TAG = "qr-bottom-ornament"
internal const val REFERENCE_QR_CORNER_ARM_FRACTION = 0.13f
val QrSubtitleFullyVisibleKey = SemanticsPropertyKey<Boolean>("QrSubtitleFullyVisible")
private var SemanticsPropertyReceiver.qrSubtitleFullyVisible by QrSubtitleFullyVisibleKey

internal data class ReferenceQrCorner(
    val horizontalDirection: Int,
    val verticalDirection: Int,
)

internal val REFERENCE_QR_CORNERS = listOf(
    ReferenceQrCorner(horizontalDirection = 1, verticalDirection = 1),
    ReferenceQrCorner(horizontalDirection = -1, verticalDirection = 1),
    ReferenceQrCorner(horizontalDirection = 1, verticalDirection = -1),
    ReferenceQrCorner(horizontalDirection = -1, verticalDirection = -1),
)

data class QrCampaignUiState(
    val id: String,
    val kind: String,
    val title: String,
    val subtitle: String?,
    val qrCode: QrCodeMatrix,
    val preview: Boolean,
)

@Composable
internal fun QrCampaignPanel(
    state: QrCampaignUiState,
    qrSize: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = ScheduleVisualStyle
    val scale = qrSize.value / 132f
    ScheduleGlassPanel(
        modifier.fillMaxHeight().testTag(if (state.preview) QR_CAMPAIGN_PREVIEW_TAG else QR_CAMPAIGN_PANEL_TAG),
        radius = (18 * scale).dp, role = ScheduleGlassRole.DEEP,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = (12 * scale).dp, vertical = (10 * scale).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FittedDisplayText(appString(campaignKindResource(state.kind)), "campaign-kind", 22 * scale,
                Modifier.fillMaxWidth().height((34 * scale).dp), color = colors.accent, weight = FontWeight.SemiBold)
            TvFadingDiamondDivider(Modifier.fillMaxWidth(.77f).height((10 * scale).dp).testTag(QR_ORNAMENT_DIVIDER_TAG),
                tint = colors.accent, filledDiamond = true)
            FittedDisplayText(state.title, QR_CAMPAIGN_TITLE_TAG, 17 * scale,
                Modifier.fillMaxWidth().height((35 * scale).dp).padding(bottom = (5 * scale).dp),
                maxLines = 2, minSize = 10 * scale, lineHeightMultiplier = 1.05f)
            ReferenceQrCode(state, qrSize, Modifier.testTag(QR_ELEGANT_FRAME_TAG), framePadding = (9 * scale).dp)
            val subtitle = state.subtitle
            if (subtitle.isNullOrBlank()) {
                Image(
                    painter = androidx.compose.ui.res.painterResource(R.drawable.schedule_mosque),
                    contentDescription = null,
                    modifier = Modifier.weight(1f).fillMaxWidth(.96f).padding(top = (7 * scale).dp)
                        .testTag(QR_BOTTOM_ORNAMENT_TAG),
                )
            } else {
                val fit = remember(subtitle) { OperatorQrTextFitPolicy.fit(subtitle) }
                var fullyVisible by remember(subtitle, fit) { mutableStateOf(fit != null) }
                if (fit != null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            text = subtitle,
                            modifier = Modifier.fillMaxWidth()
                                .semantics { qrSubtitleFullyVisible = fullyVisible }
                                .testTag(QR_CAMPAIGN_SUBTITLE_TAG),
                            color = colors.textPrimary,
                            fontSize = fit.fontSizeSp.sp,
                            lineHeight = fit.lineHeightSp.sp,
                            textAlign = TextAlign.Center,
                            onTextLayout = { result ->
                                fullyVisible = !result.hasVisualOverflow &&
                                    result.lineCount <= OperatorQrTextFitPolicy.MAX_LINES
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReferenceQrCode(
    state: QrCampaignUiState,
    qrSize: Dp,
    modifier: Modifier = Modifier,
    framePadding: Dp = 8.dp,
) {
    val frameSize = qrSize + framePadding * 2f
    val tint = ScheduleVisualStyle.accent
    Box(modifier = modifier.size(frameSize), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val inset = 1.dp.toPx()
            val arm = size.minDimension * REFERENCE_QR_CORNER_ARM_FRACTION
            val radius = size.minDimension * 0.06f
            val strokeWidth = (if (framePadding < 6.dp) 1.3.dp else 2.dp).toPx()
            val left = inset
            val top = inset
            val right = size.width - inset
            val bottom = size.height - inset
            val framePaths = REFERENCE_QR_CORNERS.map { corner ->
                val cornerX = if (corner.horizontalDirection > 0) left else right
                val cornerY = if (corner.verticalDirection > 0) top else bottom
                val horizontalEnd = cornerX + corner.horizontalDirection * arm
                val verticalEnd = cornerY + corner.verticalDirection * arm
                val horizontalTurn = cornerX + corner.horizontalDirection * radius
                val verticalTurn = cornerY + corner.verticalDirection * radius
                Path().apply {
                    moveTo(horizontalEnd, cornerY)
                    lineTo(horizontalTurn, cornerY)
                    quadraticTo(cornerX, cornerY, cornerX, verticalTurn)
                    lineTo(cornerX, verticalEnd)
                }
            }
            framePaths.forEach {
                drawPath(
                    it,
                    tint.copy(alpha = 0.20f),
                    style = Stroke(3.dp.toPx(), cap = StrokeCap.Round),
                )
                drawPath(it, tint, style = Stroke(strokeWidth, cap = StrokeCap.Round))
            }
        }
        BoxWithConstraints(
            modifier = Modifier
                .size(qrSize),
            contentAlignment = Alignment.Center,
        ) {
            val outputSize = with(LocalDensity.current) { minOf(maxWidth, maxHeight).roundToPx() }
            if (outputSize < state.qrCode.moduleCount) {
                Text(
                    appString(R.string.qr_insufficient_space),
                    color = Color(QR_DARK),
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("qr-insufficient-space"),
                )
                return@BoxWithConstraints
            }
            Image(
                bitmap = rememberQrBitmap(
                    matrix = state.qrCode,
                    outputSize = outputSize,
                ),
                contentDescription = appString(R.string.qr_content_description, state.title),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(QR_CODE_IMAGE_TAG)
                    .clip(RoundedCornerShape(with(LocalDensity.current) {
                        qrCornerRadiusPixels(state.qrCode, outputSize).toDp()
                    }))
                    .background(QR_LIGHT),
                filterQuality = FilterQuality.None,
                contentScale = ContentScale.None,
            )

        }
    }
}

@Composable
internal fun rememberQrBitmap(matrix: QrCodeMatrix, outputSize: Int) =
    remember(matrix, outputSize) {
        Bitmap.createBitmap(outputSize, outputSize, Bitmap.Config.ARGB_8888).apply {
            setPixels(
                qrArgbPixels(matrix, outputSize),
                0,
                outputSize,
                0,
                0,
                outputSize,
                outputSize,
            )
        }.asImageBitmap()
    }

internal fun qrArgbPixels(matrix: QrCodeMatrix, outputSize: Int): IntArray {
    require(outputSize > 0) { "QR raster size must be positive" }
    require(outputSize >= matrix.moduleCount) { "QR raster cannot fit its modules" }
    val pitch = outputSize / matrix.moduleCount
    // Below three pixels per module, fractional widths can break dense-code
    // decoding. At three pixels, use the whole square instead of adding a
    // second white border around the four-module quiet zone.
    if (pitch < 3) {
        val inset = (outputSize - matrix.moduleCount * pitch) / 2
        return IntArray(outputSize * outputSize) { index ->
            val x = index % outputSize - inset
            val y = index / outputSize - inset
            if (x >= 0 && y >= 0 && x < matrix.moduleCount * pitch &&
                y < matrix.moduleCount * pitch &&
                matrix.darkModules[(y / pitch) * matrix.moduleCount + x / pitch]
            ) QR_DARK else QR_LIGHT_ARGB
        }
    }
    return IntArray(outputSize * outputSize) { index ->
        // Spread fractional pitch across the symbol instead of turning the remainder
        // into extra white padding. Modules stay sharp, with widths differing by at most 1 px.
        val moduleX = (index % outputSize).toLong() * matrix.moduleCount / outputSize
        val moduleY = (index / outputSize).toLong() * matrix.moduleCount / outputSize
        if (matrix.darkModules[(moduleY * matrix.moduleCount + moduleX).toInt()])
            QR_DARK else QR_LIGHT_ARGB
    }
}

/** Round only the outer white corners; never enter the symbol or its side clearances. */
internal fun qrCornerRadiusPixels(matrix: QrCodeMatrix, outputSize: Int): Float =
    minOf(outputSize * 0.20f, (outputSize * 4f / matrix.moduleCount).toInt().toFloat())

internal fun ResolvedCampaign.toQrCampaignUiState(
    qrCode: QrCodeMatrix,
    preview: Boolean,
) = QrCampaignUiState(
    id = id,
    kind = kind,
    title = title,
    subtitle = subtitle,
    qrCode = qrCode,
    preview = preview,
)

internal fun campaignKindResource(kind: String): Int = when (kind) {
    "donation" -> R.string.campaign_kind_donation
    "telegram" -> R.string.campaign_kind_telegram
    "schedule" -> R.string.campaign_kind_schedule
    "contacts" -> R.string.campaign_kind_contacts
    "website" -> R.string.campaign_kind_website
    else -> R.string.campaign_kind_information
}

private val QR_LIGHT = Color(0xFFFFFDF8)
private const val QR_DARK: Int = 0xFF172331.toInt()
private const val QR_LIGHT_ARGB: Int = 0xFFFFFDF8.toInt()

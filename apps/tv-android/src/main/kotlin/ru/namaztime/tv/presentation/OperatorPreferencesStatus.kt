package ru.namaztime.tv.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import ru.namaztime.tv.R

const val OPERATOR_PREFERENCES_WARNING_TAG = "operator-preferences-warning"
const val OPERATOR_PREFERENCES_RECOVERY_TAG = "operator-preferences-recovery"
const val OPERATOR_PREFERENCES_RETRY_TAG = "operator-preferences-retry"
const val OPERATOR_PREFERENCES_BACK_TAG = "operator-preferences-back"
const val OPERATOR_PREFERENCES_SUPPORT_CODE_TAG = "operator-preferences-support-code"

@Composable
internal fun OperatorPreferencesWarning(
    usesLastKnownGood: Boolean,
    loading: Boolean,
    modifier: Modifier = Modifier,
) {
    TvGlassPanel(
        modifier = modifier
            .widthIn(max = 960.dp)
            .testTag(OPERATOR_PREFERENCES_WARNING_TAG)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        radius = 14.dp,
    ) {
        Text(
            text = operatorPreferencesStatusText(usesLastKnownGood, loading),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            color = if (loading) NamazTvTheme.colors.textSecondary else NamazTvTheme.colors.warning,
            fontSize = 16.sp,
        )
    }
}

@Composable
internal fun OperatorPreferencesRecoveryScreen(
    loading: Boolean,
    usesLastKnownGood: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val retryRequester = remember { FocusRequester() }
    val backRequester = remember { FocusRequester() }
    BackHandler(onBack = onBack)
    LaunchedEffect(loading) {
        withFrameNanos { }
        withFrameNanos { }
        if (loading) backRequester.requestFocus() else retryRequester.requestFocus()
    }

    TvSafeFrame(
        testTag = OPERATOR_PREFERENCES_RECOVERY_TAG,
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val compact = maxHeight < 600.dp
            TvGlassPanel(modifier = Modifier.widthIn(max = 760.dp), radius = 24.dp) {
                Column(
                    modifier = Modifier.padding(if (compact) 24.dp else 36.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 16.dp else 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = appString(
                            if (loading) R.string.operator_preferences_loading
                            else R.string.operator_preferences_unavailable,
                        ),
                        modifier = Modifier.semantics { heading() },
                        color = NamazTvTheme.colors.textPrimary,
                        fontSize = if (compact) 28.sp else 36.sp,
                        textAlign = TextAlign.Center,
                    )
                    if (!loading) {
                        Text(
                            text = operatorPreferencesStatusText(usesLastKnownGood, loading = false),
                            color = NamazTvTheme.colors.warning,
                            fontSize = if (compact) 19.sp else 23.sp,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = appString(R.string.support_code, "OPERATOR_PREFERENCES_READ_FAILED"),
                            modifier = Modifier.testTag(OPERATOR_PREFERENCES_SUPPORT_CODE_TAG),
                            color = NamazTvTheme.colors.textSecondary,
                            fontSize = if (compact) 16.sp else 18.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Button(
                            onClick = onRetry,
                            enabled = !loading,
                            modifier = Modifier
                                .testTag(OPERATOR_PREFERENCES_RETRY_TAG)
                                .focusRequester(retryRequester),
                            colors = ButtonDefaults.colors(
                                containerColor = NamazTvTheme.colors.accentSoft,
                                contentColor = NamazTvTheme.colors.accent,
                                focusedContainerColor = NamazTvTheme.colors.accent,
                                focusedContentColor = NamazTvTheme.colors.backgroundBottom,
                            ),
                        ) {
                            Text(appString(R.string.operator_preferences_retry))
                        }
                        Button(
                            onClick = onBack,
                            modifier = Modifier
                                .testTag(OPERATOR_PREFERENCES_BACK_TAG)
                                .focusRequester(backRequester),
                        ) {
                            Text(appString(R.string.operator_preferences_back))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun operatorPreferencesStatusText(usesLastKnownGood: Boolean, loading: Boolean): String =
    appString(
        when {
            loading -> R.string.operator_preferences_loading
            usesLastKnownGood -> R.string.operator_preferences_using_saved
            else -> R.string.operator_preferences_adhan_only
        },
    )

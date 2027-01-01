package ru.namaztime.tv.presentation

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
class OperatorPreferencesStatusUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun warningDistinguishesUnknownSavedAndLoadingSettingsWithoutTakingFocus() {
        val usesSaved = mutableStateOf(false)
        val loading = mutableStateOf(false)
        val language = mutableStateOf("ru")
        compose.setContent {
            AppLanguageProvider(language.value) {
                NamazTvTheme {
                    OperatorPreferencesWarning(usesSaved.value, loading.value)
                }
            }
        }

        compose.onNodeWithText("Не удалось прочитать настройки. Показано только время азана.")
            .assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_WARNING_TAG)
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
        compose.onNodeWithTag(OPERATOR_PREFERENCES_SUPPORT_CODE_TAG).assertDoesNotExist()

        compose.runOnIdle { usesSaved.value = true }
        compose.onNodeWithText("Не удалось прочитать настройки. Используются последние сохранённые значения.")
            .assertIsDisplayed()
        compose.runOnIdle { language.value = "en" }
        compose.onNodeWithText("Could not read settings. Using the last saved values.").assertIsDisplayed()
        compose.runOnIdle { loading.value = true }
        compose.onNodeWithText("Loading local settings…").assertIsDisplayed()
        compose.runOnIdle {
            usesSaved.value = false
            loading.value = false
        }
        compose.onNodeWithText("Could not read settings. Only adhan times are shown.").assertIsDisplayed()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun recoverySupportsRetryDirectionalNavigationAndSystemBack() {
        var retries = 0
        var backs = 0
        lateinit var backDispatcher: OnBackPressedDispatcher
        compose.setContent {
            backDispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            NamazTvTheme {
                OperatorPreferencesRecoveryScreen(
                    loading = false,
                    usesLastKnownGood = false,
                    onRetry = { retries++ },
                    onBack = { backs++ },
                )
            }
        }

        compose.onNodeWithText("Код поддержки: OPERATOR_PREFERENCES_READ_FAILED").assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RETRY_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, retries)
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RETRY_TAG)
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(OPERATOR_PREFERENCES_BACK_TAG)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, backs)
        compose.runOnIdle { backDispatcher.onBackPressed() }
        assertEquals(2, backs)
    }

    @Test
    fun loadingKeepsBackAvailableAndFocusesRetryAfterFailedRead() {
        val loading = mutableStateOf(true)
        compose.setContent {
            AppLanguageProvider("en") {
                NamazTvTheme {
                    OperatorPreferencesRecoveryScreen(
                        loading = loading.value,
                        usesLastKnownGood = true,
                        onRetry = {},
                        onBack = {},
                    )
                }
            }
        }

        compose.onNodeWithText("Loading local settings…").assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_SUPPORT_CODE_TAG).assertDoesNotExist()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RETRY_TAG).assertIsNotEnabled()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_BACK_TAG).assertIsFocused()
        compose.runOnIdle { loading.value = false }
        compose.onNodeWithText("Could not read settings. Using the last saved values.").assertIsDisplayed()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RETRY_TAG).assertIsFocused()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_SUPPORT_CODE_TAG).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun recoveryFits720pSafeFrame() = assertRecoveryFitsSafeFrame()

    @Test
    fun recoveryFits1080pDensitySafeFrame() = assertRecoveryFitsSafeFrame()

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-xxhdpi")
    fun recoveryFits4kDensitySafeFrame() = assertRecoveryFitsSafeFrame()

    private fun assertRecoveryFitsSafeFrame() {
        compose.setContent {
            NamazTvTheme {
                OperatorPreferencesRecoveryScreen(
                    loading = false,
                    usesLastKnownGood = true,
                    onRetry = {},
                    onBack = {},
                )
            }
        }
        val safeFrame = compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG)
            .getUnclippedBoundsInRoot()
        listOf(
            OPERATOR_PREFERENCES_SUPPORT_CODE_TAG,
            OPERATOR_PREFERENCES_RETRY_TAG,
            OPERATOR_PREFERENCES_BACK_TAG,
        ).forEach { tag ->
            val bounds = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$tag starts inside safe frame", bounds.left >= safeFrame.left && bounds.top >= safeFrame.top)
            assertTrue("$tag ends inside safe frame", bounds.right <= safeFrame.right && bounds.bottom <= safeFrame.bottom)
        }
    }
}

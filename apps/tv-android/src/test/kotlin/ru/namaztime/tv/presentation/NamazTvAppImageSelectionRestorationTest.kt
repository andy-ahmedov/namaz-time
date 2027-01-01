package ru.namaztime.tv.presentation

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.namaztime.tv.repository.CUSTOM_BACKGROUND_STYLE_ID
import ru.namaztime.tv.repository.CUSTOM_DONATION_IMAGE_STYLE_ID
import ru.namaztime.tv.repository.OperatorDisplayMode
import ru.namaztime.tv.repository.OperatorDonationConfiguration
import ru.namaztime.tv.repository.OperatorImageAssetImporter
import ru.namaztime.tv.repository.OperatorImageImportResult
import ru.namaztime.tv.repository.OperatorImageReadPermission
import ru.namaztime.tv.repository.OperatorImageSelectionCapabilities
import ru.namaztime.tv.repository.OperatorImageSelectionEnvironment
import ru.namaztime.tv.repository.OperatorImageSlot
import ru.namaztime.tv.repository.OperatorIqamahConfiguration
import ru.namaztime.tv.repository.OperatorMediaImage
import ru.namaztime.tv.repository.OperatorMediaImageCatalog
import ru.namaztime.tv.repository.OperatorMediaImagePage
import ru.namaztime.tv.repository.OperatorMosquePresentationIdentity
import ru.namaztime.tv.repository.OperatorPreferences
import ru.namaztime.tv.repository.OperatorPreferencesRepository
import ru.namaztime.tv.repository.OperatorQrConfiguration
import ru.namaztime.tv.repository.ScheduleLayoutMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
@OptIn(ExperimentalTestApi::class)
class NamazTvAppImageSelectionRestorationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun restoredDocumentResultImportsBackgroundExactlyOnce() =
        assertRestoredResult(OperatorImageSlot.BACKGROUND, SelectionRoute.DOCUMENT)

    @Test
    fun restoredDocumentResultImportsDonationExactlyOnce() =
        assertRestoredResult(OperatorImageSlot.DONATION, SelectionRoute.DOCUMENT)

    @Test
    fun restoredPhotoPickerResultImportsBackgroundExactlyOnce() =
        assertRestoredResult(OperatorImageSlot.BACKGROUND, SelectionRoute.PHOTO)

    @Test
    fun restoredPhotoPickerResultImportsDonationExactlyOnce() =
        assertRestoredResult(OperatorImageSlot.DONATION, SelectionRoute.PHOTO)

    @Test
    fun restoredPermissionGrantOpensBackgroundCatalogExactlyOnce() =
        assertRestoredResult(OperatorImageSlot.BACKGROUND, SelectionRoute.PERMISSION)

    @Test
    fun restoredPermissionGrantOpensDonationCatalogExactlyOnce() =
        assertRestoredResult(OperatorImageSlot.DONATION, SelectionRoute.PERMISSION)

    @Test
    fun restoredDocumentCancellationReturnsBackgroundFocus() =
        assertRestoredCancellation(OperatorImageSlot.BACKGROUND, SelectionRoute.DOCUMENT)

    @Test
    fun restoredPhotoPickerCancellationReturnsDonationFocus() =
        assertRestoredCancellation(OperatorImageSlot.DONATION, SelectionRoute.PHOTO)

    @Test
    fun restoredPermissionDenialReturnsBackgroundFocus() =
        assertRestoredCancellation(OperatorImageSlot.BACKGROUND, SelectionRoute.PERMISSION)

    @Test
    fun restoredPermissionDenialReturnsDonationFocus() =
        assertRestoredCancellation(OperatorImageSlot.DONATION, SelectionRoute.PERMISSION)

    @Test
    fun restoredDocumentResultWaitsForInitialPreferencesRead() =
        assertResultWaitsForReady(OperatorImageSlot.BACKGROUND, SelectionRoute.DOCUMENT)

    @Test
    fun restoredPhotoPickerResultWaitsForInitialPreferencesRead() =
        assertResultWaitsForReady(OperatorImageSlot.DONATION, SelectionRoute.PHOTO)

    @Test
    fun restoredPermissionGrantWaitsForInitialPreferencesRead() =
        assertResultWaitsForReady(OperatorImageSlot.BACKGROUND, SelectionRoute.PERMISSION)

    @Test
    fun restoredDocumentResultIsDiscardedWhenInitialPreferencesReadFails() =
        assertResultDiscardedOnReadError(OperatorImageSlot.DONATION, SelectionRoute.DOCUMENT)

    @Test
    fun restoredPhotoPickerResultIsDiscardedWhenInitialPreferencesReadFails() =
        assertResultDiscardedOnReadError(OperatorImageSlot.BACKGROUND, SelectionRoute.PHOTO)

    @Test
    fun restoredPermissionGrantIsDiscardedWhenInitialPreferencesReadFails() =
        assertResultDiscardedOnReadError(OperatorImageSlot.DONATION, SelectionRoute.PERMISSION)

    @Test
    fun oldDocumentResultCannotCompleteNewDonationRequest() =
        assertOldResultCannotCompleteNewRequest(SelectionRoute.DOCUMENT)

    @Test
    fun oldPhotoPickerResultCannotCompleteNewDonationRequest() =
        assertOldResultCannotCompleteNewRequest(SelectionRoute.PHOTO)

    @Test
    fun oldPermissionResultCannotCompleteNewDonationRequest() =
        assertOldResultCannotCompleteNewRequest(SelectionRoute.PERMISSION)

    @Test
    fun failedExternalLaunchClearsPendingRequestAndAllowsRetry() {
        val harness = Harness(OperatorImageSlot.BACKGROUND, SelectionRoute.DOCUMENT)
        harness.registry.nextLaunchFailure = SecurityException("Synthetic picker launch failure")
        harness.showAndLaunch()
        harness.assertNoImageWork()
        compose.onNodeWithTag(OPERATOR_IMAGE_FEEDBACK_TAG).assertIsDisplayed()
        compose.onNodeWithTag(OperatorImageSlot.BACKGROUND.pickerTag).assertIsFocused()
        assertEquals(1, harness.launches.size)

        harness.launch(OperatorImageSlot.BACKGROUND)
        assertEquals(2, harness.launches.size)
        compose.runOnIdle { harness.registry.deliver(harness.launches.last(), granted = true) }
        harness.finishSuccessfulResult(OperatorImageSlot.BACKGROUND)
        harness.assertImportedOnce(OperatorImageSlot.BACKGROUND)
    }

    @Test
    fun repeatedBeginBeforeRecompositionLaunchesOnlyOneExternalActivity() {
        val harness = Harness(OperatorImageSlot.DONATION, SelectionRoute.PHOTO)
        harness.showAndLaunch(launchSelection = false)
        var begin: (() -> Boolean)? = null
        compose.onNodeWithTag(OperatorImageSlot.DONATION.pickerTag)
            .performSemanticsAction(SemanticsActions.OnClick) { begin = it }
        compose.runOnIdle {
            requireNotNull(begin).invoke()
            requireNotNull(begin).invoke()
        }
        compose.waitForIdle()
        assertEquals(1, harness.launches.size)
        harness.assertNoImageWork()

        compose.runOnIdle { harness.registry.deliver(harness.launches.single(), granted = true) }
        harness.finishSuccessfulResult(OperatorImageSlot.DONATION)
        harness.assertImportedOnce(OperatorImageSlot.DONATION)
    }

    @Test
    fun readFailureDrainsLateResultWithoutSavingItsUriAndAllowsFreshSelection() {
        val harness = Harness(OperatorImageSlot.BACKGROUND, SelectionRoute.DOCUMENT)
        harness.showAndLaunch()
        val old = harness.launches.single()
        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.ReadError(harness.initial) }
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
        harness.restoreWithoutResult()
        harness.assertNoImageWork()

        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.Ready(harness.initial) }
        // Keep the cancelled external request registered until its response arrives.
        // A second click must not create another activity while that result is due.
        harness.launch(OperatorImageSlot.BACKGROUND)
        assertEquals(1, harness.launches.size)
        compose.runOnIdle { assertTrue(harness.registry.deliver(old, granted = true)) }
        compose.waitForIdle()
        harness.assertNoImageWork()
        compose.runOnIdle {
            val saved = Bundle()
            harness.registry.onSaveInstanceState(saved)
            assertFalse("Cancelled picker URI must not remain in the saved registry", saved.containsSelectedUri())
        }

        harness.launch(OperatorImageSlot.BACKGROUND)
        assertEquals(2, harness.launches.size)
        compose.runOnIdle { harness.registry.deliver(harness.launches.last(), granted = true) }
        harness.finishSuccessfulResult(OperatorImageSlot.BACKGROUND)
        harness.assertImportedOnce(OperatorImageSlot.BACKGROUND)
    }

    @Test
    fun readFailureWhileExternalPickerStopsDisplayCannotBeHiddenByBackgroundRecovery() {
        lateinit var lifecycleOwner: SelectionLifecycleOwner
        compose.runOnIdle {
            lifecycleOwner = SelectionLifecycleOwner().apply {
                registry.currentState = Lifecycle.State.STARTED
            }
        }
        val harness = Harness(OperatorImageSlot.DONATION, SelectionRoute.DOCUMENT, lifecycleOwner)
        harness.showAndLaunch()
        val old = harness.launches.single()

        // Opening an external picker can stop the TV Activity. Its UI collection
        // then pauses, while the preference controller can still fail and recover.
        compose.runOnIdle { lifecycleOwner.registry.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.ReadError(harness.initial) }
        compose.waitForIdle()
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertDoesNotExist()
        harness.assertNoImageWork()
        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.Ready(harness.initial) }
        compose.waitForIdle()
        compose.runOnIdle { lifecycleOwner.registry.currentState = Lifecycle.State.STARTED }
        compose.waitForIdle()

        // The current snapshot is Ready again, but this interaction was invalidated.
        compose.runOnIdle { assertTrue(harness.registry.deliver(old, granted = true)) }
        compose.waitForIdle()
        harness.assertNoImageWork()
        assertEquals(1, harness.launches.size)

        harness.launch(OperatorImageSlot.DONATION)
        assertEquals(2, harness.launches.size)
        compose.runOnIdle { harness.registry.deliver(harness.launches.last(), granted = true) }
        harness.finishSuccessfulResult(OperatorImageSlot.DONATION)
        harness.assertImportedOnce(OperatorImageSlot.DONATION)
    }

    @Test
    fun deliveredUriIsNotSavedAcrossSecondRecreationWhilePreferencesLoad() {
        val harness = Harness(OperatorImageSlot.BACKGROUND, SelectionRoute.DOCUMENT)
        harness.showAndLaunch()
        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.Loading }
        harness.restoreWithQueuedResult(harness.launches.single(), granted = true)
        harness.assertNoImageWork()

        // A delivered URI is only held in memory while the initial read is pending.
        // Recreating again must not persist/replay that capability or relaunch a picker.
        harness.restoreWithoutResult()
        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.Ready(harness.initial) }
        compose.waitForIdle()
        harness.assertNoImageWork()
        assertEquals(1, harness.launches.size)

        harness.launch(OperatorImageSlot.BACKGROUND)
        assertEquals(2, harness.launches.size)
        compose.runOnIdle { harness.registry.deliver(harness.launches.last(), granted = true) }
        harness.finishSuccessfulResult(OperatorImageSlot.BACKGROUND)
        harness.assertImportedOnce(OperatorImageSlot.BACKGROUND)
    }

    private fun assertRestoredCancellation(slot: OperatorImageSlot, route: SelectionRoute) {
        val harness = Harness(slot, route)
        harness.showAndLaunch()
        harness.restoreWithQueuedResult(harness.launches.single(), granted = false)
        compose.onNodeWithTag(slot.pickerTag).assertIsDisplayed().assertIsFocused()
        compose.onNodeWithTag(MEDIA_IMAGE_PICKER_TAG).assertDoesNotExist()
        harness.assertNoImageWork()
        assertEquals(1, harness.launches.size)
        if (route == SelectionRoute.PERMISSION) {
            compose.onNodeWithTag(OPERATOR_IMAGE_FEEDBACK_TAG).assertIsDisplayed()
        } else {
            compose.onNodeWithTag(OPERATOR_IMAGE_FEEDBACK_TAG).assertDoesNotExist()
        }
    }

    private fun assertResultWaitsForReady(slot: OperatorImageSlot, route: SelectionRoute) {
        val harness = Harness(slot, route)
        harness.showAndLaunch()
        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.Loading }
        harness.restoreWithQueuedResult(harness.launches.single(), granted = true)
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
        harness.assertNoImageWork()
        assertEquals(1, harness.launches.size)

        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.Ready(harness.initial) }
        harness.finishSuccessfulResult(slot)
        harness.assertImportedOnce(slot)
        assertEquals(1, harness.launches.size)
    }

    private fun assertResultDiscardedOnReadError(slot: OperatorImageSlot, route: SelectionRoute) {
        val harness = Harness(slot, route)
        harness.showAndLaunch()
        val request = harness.launches.single()
        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.Loading }
        harness.restoreWithQueuedResult(request, granted = true)
        harness.assertNoImageWork()
        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.ReadError(null) }
        compose.onNodeWithTag(OPERATOR_PREFERENCES_RECOVERY_TAG).assertIsDisplayed()
        harness.assertNoImageWork()

        compose.runOnIdle { harness.controller.state.value = OperatorPreferencesReadState.Ready(harness.initial) }
        compose.onNodeWithTag(slot.pickerTag).assertIsDisplayed()
        compose.onNodeWithTag(MEDIA_IMAGE_PICKER_TAG).assertDoesNotExist()
        compose.runOnIdle { harness.registry.deliver(request, granted = true) }
        compose.waitForIdle()
        harness.assertNoImageWork()
        assertEquals(1, harness.launches.size)
    }

    private fun assertOldResultCannotCompleteNewRequest(route: SelectionRoute) {
        val harness = Harness(OperatorImageSlot.BACKGROUND, route)
        harness.showAndLaunch()
        val old = harness.launches.single()
        harness.restoreWithQueuedResult(old, granted = false)
        activate(SettingsDestination.DONATION.navigationTestTag)
        harness.launch(OperatorImageSlot.DONATION)
        val current = harness.launches.last()
        assertEquals(2, harness.launches.size)

        compose.runOnIdle { harness.registry.deliver(old, granted = true) }
        compose.waitForIdle()
        harness.assertNoImageWork()
        compose.onNodeWithTag(MEDIA_IMAGE_PICKER_TAG).assertDoesNotExist()

        compose.runOnIdle { assertTrue(harness.registry.deliver(current, granted = true)) }
        harness.finishSuccessfulResult(OperatorImageSlot.DONATION)
        harness.assertImportedOnce(OperatorImageSlot.DONATION)
        assertEquals(2, harness.launches.size)
    }

    private fun assertRestoredResult(slot: OperatorImageSlot, route: SelectionRoute) {
        val harness = Harness(slot, route)
        harness.showAndLaunch()
        val request = harness.launches.single()
        harness.restoreWithQueuedResult(request, granted = true)
        harness.finishSuccessfulResult(slot)
        harness.assertImportedOnce(slot)
        assertEquals("Recreation must not launch another external activity", 1, harness.launches.size)

        compose.runOnIdle { harness.registry.deliver(request, granted = true) }
        compose.waitForIdle()
        harness.assertImportedOnce(slot)
        assertEquals(if (route == SelectionRoute.PERMISSION) 1 else 0, harness.catalogQueries)
    }

    private fun activate(tag: String) {
        compose.onNodeWithTag(tag)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.Enter) }
    }

    private inner class Harness(
        val slot: OperatorImageSlot,
        val route: SelectionRoute,
        val lifecycleOwner: LifecycleOwner? = null,
    ) {
        val initial = OperatorPreferences(lastSettingsDestination = slot.destination.route)
        val preferences = SelectionPreferences(initial)
        val controller = SelectionPreferencesController(OperatorPreferencesReadState.Ready(initial))
        val launches = mutableListOf<SelectionLaunch>()
        var registry = SelectionResultRegistry(launches)
        val imports = mutableListOf<Pair<OperatorImageSlot, Uri>>()
        var catalogQueries = 0
        val restoration = StateRestorationTester(compose)

        fun showAndLaunch(launchSelection: Boolean = true) {
            restoration.setContent {
                // Read the current owner again when StateRestorationTester recreates
                // composition, just as a new Activity supplies its restored registry.
                val owner = object : ActivityResultRegistryOwner {
                    override val activityResultRegistry = registry
                }
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides owner,
                    LocalLifecycleOwner provides (lifecycleOwner ?: LocalLifecycleOwner.current),
                ) {
                    NamazTvApp(
                        operatorPreferencesRepository = preferences,
                        operatorPreferencesController = controller,
                        clock = Clock.fixed(Instant.parse("2026-09-21T08:00:00Z"), ZoneOffset.UTC),
                        tickIntervalMillis = null,
                        imageSelectionEnvironment = SelectionEnvironment(route),
                        imageAssetImporter = object : OperatorImageAssetImporter {
                            override suspend fun import(slot: OperatorImageSlot, uri: Uri): OperatorImageImportResult {
                                imports += slot to uri
                                return OperatorImageImportResult.Imported
                            }
                        },
                        mediaImageCatalog = object : OperatorMediaImageCatalog {
                            override suspend fun loadPage(offset: Int, limit: Int): OperatorMediaImagePage {
                                catalogQueries++
                                return OperatorMediaImagePage(
                                    listOf(OperatorMediaImage("synthetic", SELECTED_URI.toString(), "Synthetic", "test", "Test")),
                                    nextOffset = null,
                                )
                            }
                        },
                    )
                }
            }
            activate(MAIN_DISPLAY_SETTINGS_TAG)
            compose.onNodeWithTag(slot.destination.navigationTestTag).assertIsFocused()
            if (launchSelection) launch(slot)
        }

        fun launch(target: OperatorImageSlot) {
            activate(target.pickerTag)
            compose.waitForIdle()
            assertEquals(route, launches.last().route)
        }

        fun restoreWithQueuedResult(request: SelectionLaunch, granted: Boolean) {
            compose.runOnIdle {
                val saved = Bundle()
                registry.onSaveInstanceState(saved)
                registry = SelectionResultRegistry(launches).also {
                    it.onRestoreInstanceState(saved)
                    assertTrue(it.deliver(request, granted))
                }
                // Round-trip the pending raw result as well as the launched keys;
                // no test-held callback is used to deliver into the restored app.
                val pending = Bundle()
                registry.onSaveInstanceState(pending)
                registry = SelectionResultRegistry(launches).also { it.onRestoreInstanceState(pending) }
            }
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
        }

        fun restoreWithoutResult() {
            compose.runOnIdle {
                val saved = Bundle()
                registry.onSaveInstanceState(saved)
                registry = SelectionResultRegistry(launches).also { it.onRestoreInstanceState(saved) }
            }
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
        }

        fun assertNoImageWork() {
            assertTrue(imports.isEmpty())
            assertTrue(preferences.imageWrites.isEmpty())
            assertEquals(0, catalogQueries)
        }

        fun finishSuccessfulResult(target: OperatorImageSlot) {
            if (route == SelectionRoute.PERMISSION) {
                compose.onNodeWithTag(MEDIA_IMAGE_PICKER_TAG).assertIsDisplayed()
                activate("${MEDIA_IMAGE_PICKER_ITEM_TAG_PREFIX}synthetic")
            }
            compose.onNodeWithTag(target.pickerTag).assertIsDisplayed().assertIsFocused()
            compose.waitForIdle()
        }

        fun assertImportedOnce(target: OperatorImageSlot) {
            assertEquals(listOf(target to SELECTED_URI), imports)
            assertEquals(listOf(target), preferences.imageWrites)
            assertEquals(
                if (target == OperatorImageSlot.BACKGROUND) CUSTOM_BACKGROUND_STYLE_ID else initial.backgroundStyleId,
                preferences.preferences.value.backgroundStyleId,
            )
            assertEquals(
                if (target == OperatorImageSlot.DONATION) CUSTOM_DONATION_IMAGE_STYLE_ID else initial.donationConfiguration.imageStyleId,
                preferences.preferences.value.donationConfiguration.imageStyleId,
            )
        }
    }
}

private val SELECTED_URI = Uri.parse("content://synthetic.images/selected")

@Suppress("DEPRECATION")
private fun Bundle.containsSelectedUri(): Boolean = keySet().any { key ->
    when (val value = get(key)) {
        is Bundle -> value.containsSelectedUri()
        is ActivityResult -> value.data?.data == SELECTED_URI
        is Intent -> value.data == SELECTED_URI
        is Uri -> value == SELECTED_URI
        else -> false
    }
}

private val OperatorImageSlot.destination: SettingsDestination
    get() = if (this == OperatorImageSlot.BACKGROUND) SettingsDestination.APPEARANCE else SettingsDestination.DONATION

private val OperatorImageSlot.pickerTag: String
    get() = if (this == OperatorImageSlot.BACKGROUND) SETTINGS_CUSTOM_BACKGROUND_PICKER_TAG else SETTINGS_DONATION_PICKER_TAG

private enum class SelectionRoute { DOCUMENT, PHOTO, PERMISSION }

private data class SelectionLaunch(val requestCode: Int, val route: SelectionRoute)

private class SelectionResultRegistry(private val launches: MutableList<SelectionLaunch>) : ActivityResultRegistry() {
    var nextLaunchFailure: RuntimeException? = null

    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        val route = when (contract) {
            is ActivityResultContracts.OpenDocument -> SelectionRoute.DOCUMENT
            is ActivityResultContracts.PickVisualMedia -> SelectionRoute.PHOTO
            is ActivityResultContracts.RequestPermission -> SelectionRoute.PERMISSION
            else -> error("Unexpected result contract: $contract")
        }
        launches += SelectionLaunch(requestCode, route)
        nextLaunchFailure?.let {
            nextLaunchFailure = null
            throw it
        }
    }

    fun deliver(request: SelectionLaunch, granted: Boolean): Boolean = dispatchResult(
        request.requestCode,
        if (granted) Activity.RESULT_OK else Activity.RESULT_CANCELED,
        if (request.route == SelectionRoute.PERMISSION) {
            Intent()
                .putExtra(ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS, arrayOf("android.permission.READ_MEDIA_IMAGES"))
                .putExtra(
                    ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS,
                    intArrayOf(if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED),
                )
        } else {
            Intent().apply { if (granted) data = SELECTED_URI }
        },
    )
}

private class SelectionEnvironment(private val route: SelectionRoute) : OperatorImageSelectionEnvironment {
    override fun capabilities() = OperatorImageSelectionCapabilities(
        sdkInt = 35,
        openDocumentResolvable = route == SelectionRoute.DOCUMENT,
        photoPickerAvailable = route == SelectionRoute.PHOTO,
        mediaReadPermissionGranted = false,
    )

    override fun permissionName(permission: OperatorImageReadPermission) = "android.permission.READ_MEDIA_IMAGES"
}

private class SelectionPreferencesController(initial: OperatorPreferencesReadState) : OperatorPreferencesReadController {
    override val state = MutableStateFlow(initial)
    override fun retryRead() = Unit
}

private class SelectionLifecycleOwner : LifecycleOwner {
    val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
}

private class SelectionPreferences(initial: OperatorPreferences) : OperatorPreferencesRepository {
    override val preferences = MutableStateFlow(initial)
    val imageWrites = mutableListOf<OperatorImageSlot>()

    override suspend fun setLastSettingsDestination(route: String) {
        preferences.value = preferences.value.copy(lastSettingsDestination = route)
    }

    override suspend fun setBackgroundStyleId(styleId: String) {
        imageWrites += OperatorImageSlot.BACKGROUND
        preferences.value = preferences.value.copy(backgroundStyleId = styleId)
    }

    override suspend fun setDonationImageStyleId(styleId: String) {
        imageWrites += OperatorImageSlot.DONATION
        preferences.value = preferences.value.copy(donationConfiguration = preferences.value.donationConfiguration.copy(imageStyleId = styleId))
    }

    private fun unexpectedWrite(): Nothing = error("Image selection must not change unrelated preferences")
    override suspend fun setShowIqamahOnSchedule(enabled: Boolean) = unexpectedWrite()
    override suspend fun setScheduleBlockTransparency(percent: Int) = unexpectedWrite()
    override suspend fun setScheduleLayoutMode(mode: ScheduleLayoutMode) = unexpectedWrite()
    override suspend fun setReducedMotion(enabled: Boolean) = unexpectedWrite()
    override suspend fun setLanguageTag(languageTag: String) = unexpectedWrite()
    override suspend fun setScreenRetentionShiftEnabled(enabled: Boolean) = unexpectedWrite()
    override suspend fun setMosquePresentationIdentity(identity: OperatorMosquePresentationIdentity) = unexpectedWrite()
    override suspend fun setQrConfiguration(configuration: OperatorQrConfiguration) = unexpectedWrite()
    override suspend fun setIqamahOffset(prayerId: String, offsetMinutes: Int?) = unexpectedWrite()
    override suspend fun setIqamahConfiguration(configuration: OperatorIqamahConfiguration) = unexpectedWrite()
    override suspend fun setDonationConfiguration(configuration: OperatorDonationConfiguration) = unexpectedWrite()
    override suspend fun setDisplayMode(mode: OperatorDisplayMode) = unexpectedWrite()
}

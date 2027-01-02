package ru.namaztime.tv.presentation

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import ru.namaztime.tv.BuildConfig
import ru.namaztime.tv.currentAppBuildIdentity
import ru.namaztime.tv.R
import ru.namaztime.tv.data.snapshot.SnapshotBootstrapState
import ru.namaztime.tv.domain.CampaignEngine
import ru.namaztime.tv.domain.CampaignPreview
import ru.namaztime.tv.domain.CampaignResolution
import ru.namaztime.tv.repository.ScheduleLayoutMode
import ru.namaztime.tv.domain.CountdownPolicy
import ru.namaztime.tv.domain.PrayerTimeEngine
import ru.namaztime.tv.domain.PrayerSchedulePreparation
import ru.namaztime.tv.domain.PrayerTimeResolution
import ru.namaztime.tv.domain.QrCodeGenerator
import ru.namaztime.tv.repository.CorruptLocalSnapshotException
import ru.namaztime.tv.repository.EmptyPrayerScheduleRepository
import ru.namaztime.tv.repository.LocalPrayerSchedule
import ru.namaztime.tv.repository.OperatorPreferences
import ru.namaztime.tv.repository.OperatorPreferencesRepository
import ru.namaztime.tv.repository.OperatorMosquePresentationIdentity
import ru.namaztime.tv.repository.AndroidOperatorImageAssetImporter
import ru.namaztime.tv.repository.AndroidOperatorImageSelectionEnvironment
import ru.namaztime.tv.repository.AndroidOperatorMediaImageCatalog
import ru.namaztime.tv.repository.CUSTOM_BACKGROUND_STYLE_ID
import ru.namaztime.tv.repository.CUSTOM_DONATION_IMAGE_STYLE_ID
import ru.namaztime.tv.repository.OperatorDisplayMode
import ru.namaztime.tv.repository.OperatorImageImportResult
import ru.namaztime.tv.repository.OperatorImageAssetImporter
import ru.namaztime.tv.repository.OperatorImageSelectionCoordinator
import ru.namaztime.tv.repository.OperatorImageSelectionDecision
import ru.namaztime.tv.repository.OperatorImageSelectionEnvironment
import ru.namaztime.tv.repository.OperatorImageSelectionFeedback
import ru.namaztime.tv.repository.OperatorImageSlot
import ru.namaztime.tv.repository.OperatorImageReadPermission
import ru.namaztime.tv.repository.OperatorMediaImage
import ru.namaztime.tv.repository.OperatorMediaImageCatalog
import ru.namaztime.tv.repository.OperatorMediaImagePager
import ru.namaztime.tv.repository.OperatorMediaImagePickerContent
import ru.namaztime.tv.repository.PrayerScheduleRepository
import ru.namaztime.tv.repository.toCampaignInputs
import ru.namaztime.tv.repository.toCampaignInput
import ru.namaztime.tv.repository.toDonationCampaignInput
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

private const val DISPLAY_ROUTE = "display"
private const val SETTINGS_ROUTE = "settings"
@Serializable
internal data object DeviceSetupRoute
const val DISPLAY_UNAVAILABLE_TAG = "display-unavailable"
const val UNAVAILABLE_PANEL_TAG = "unavailable-panel"

private data class MediaImagePickerSession(
    val slot: OperatorImageSlot,
    val content: OperatorMediaImagePickerContent = OperatorMediaImagePickerContent(),
    val loading: Boolean = true,
)

@Composable
fun NamazTvApp(
    operatorPreferencesRepository: OperatorPreferencesRepository,
    prayerScheduleRepository: PrayerScheduleRepository = EmptyPrayerScheduleRepository,
    bootstrapState: Flow<SnapshotBootstrapState> = flowOf(
        SnapshotBootstrapState.Diagnostic("NO_LOCAL_SNAPSHOT"),
    ),
    deviceSetupController: DeviceSetupController? = null,
    clock: Clock = Clock.systemUTC(),
    tickIntervalMillis: Long? = 1_000L,
    imageSelectionEnvironment: OperatorImageSelectionEnvironment? = null,
    imageAssetImporter: OperatorImageAssetImporter? = null,
    mediaImageCatalog: OperatorMediaImageCatalog? = null,
    operatorPreferencesController: OperatorPreferencesReadController? = null,
) {
    val preferencesController = operatorPreferencesController ?: viewModel<OperatorPreferencesViewModel>(
        factory = remember(operatorPreferencesRepository) {
            viewModelFactory { initializer { OperatorPreferencesViewModel(operatorPreferencesRepository) } }
        },
    )
    val preferencesReadState by preferencesController.state.collectAsStateWithLifecycle()
    val knownPreferences = when (val state = preferencesReadState) {
        OperatorPreferencesReadState.Loading -> null
        is OperatorPreferencesReadState.Ready -> state.value
        is OperatorPreferencesReadState.ReadError -> state.lastKnownGood
    }
    val preferences = knownPreferences ?: OperatorPreferences(showIqamahOnSchedule = false)
    val preferencesReady = preferencesReadState is OperatorPreferencesReadState.Ready
    val navController = rememberNavController()
    val currentEntry by navController.currentBackStackEntryAsState()
    val coroutineScope = rememberCoroutineScope()
    fun canEditPreferences(): Boolean = preferencesController.state.value is OperatorPreferencesReadState.Ready
    fun editPreferences(block: suspend () -> Unit) {
        coroutineScope.launch {
            if (canEditPreferences()) block()
        }
    }
    val context = LocalContext.current
    val imageEnvironment = remember(context, imageSelectionEnvironment) {
        imageSelectionEnvironment ?: AndroidOperatorImageSelectionEnvironment(context)
    }
    val imageImporter = remember(context, imageAssetImporter) {
        imageAssetImporter ?: AndroidOperatorImageAssetImporter(context)
    }
    val mediaCatalog = remember(context, mediaImageCatalog) {
        mediaImageCatalog ?: AndroidOperatorMediaImageCatalog(context)
    }
    val mediaPager = remember(mediaCatalog) { OperatorMediaImagePager(mediaCatalog) }
    val imageSelectionCoordinator = remember { OperatorImageSelectionCoordinator() }
    var customAssetVersion by remember { mutableLongStateOf(0L) }
    var donationAssetVersion by remember { mutableLongStateOf(0L) }
    var pendingImageSelection by rememberSaveable(stateSaver = PendingExternalImageSelection.Saver) {
        mutableStateOf<PendingExternalImageSelection?>(null)
    }
    var mediaPickerSession by remember { mutableStateOf<MediaImagePickerSession?>(null) }
    var imageSelectionFeedback by remember {
        mutableStateOf<OperatorImageSelectionFeedback?>(null)
    }
    var imageFocusToken by remember { mutableLongStateOf(0L) }
    var imagePickerFocusRequest by remember {
        mutableStateOf<OperatorImagePickerFocusRequest?>(null)
    }

    fun finishImageSelection(
        slot: OperatorImageSlot,
        feedback: OperatorImageSelectionFeedback?,
    ) {
        imageSelectionFeedback = feedback
        imageFocusToken += 1L
        imagePickerFocusRequest = OperatorImagePickerFocusRequest(slot, imageFocusToken)
    }

    fun importSelectedImage(slot: OperatorImageSlot, uri: Uri) {
        if (!canEditPreferences()) return
        coroutineScope.launch {
            if (!canEditPreferences()) return@launch
            val importResult = try {
                imageImporter.import(slot, uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                OperatorImageImportResult.Inaccessible
            }
            // The private file has already changed even if the preference write
            // is later rejected or fails. Invalidate every consumer of this slot.
            if (importResult == OperatorImageImportResult.Imported) {
                when (slot) {
                    OperatorImageSlot.BACKGROUND -> customAssetVersion += 1L
                    OperatorImageSlot.DONATION -> donationAssetVersion += 1L
                }
            }
            if (!canEditPreferences()) return@launch
            val finalResult = if (importResult == OperatorImageImportResult.Imported) {
                try {
                    when (slot) {
                        OperatorImageSlot.BACKGROUND -> {
                            operatorPreferencesRepository.setBackgroundStyleId(
                                CUSTOM_BACKGROUND_STYLE_ID,
                            )
                        }
                        OperatorImageSlot.DONATION -> {
                            operatorPreferencesRepository.setDonationImageStyleId(
                                CUSTOM_DONATION_IMAGE_STYLE_ID,
                            )
                        }
                    }
                    importResult
                } catch (_: IOException) {
                    OperatorImageImportResult.StorageFailed
                }
            } else {
                importResult
            }
            finishImageSelection(
                slot,
                imageSelectionCoordinator.importResultFeedback(finalResult),
            )
        }
    }

    fun openMediaStore(slot: OperatorImageSlot) {
        if (!canEditPreferences()) return
        mediaPickerSession = MediaImagePickerSession(slot = slot)
        coroutineScope.launch {
            try {
                val content = mediaPager.loadNext()
                if (mediaPickerSession?.slot == slot) {
                    mediaPickerSession = MediaImagePickerSession(
                        slot = slot,
                        content = content,
                        loading = false,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                mediaPickerSession = null
                finishImageSelection(slot, OperatorImageSelectionFeedback.PERMISSION_DENIED)
            } catch (_: Exception) {
                mediaPickerSession = null
                finishImageSelection(slot, OperatorImageSelectionFeedback.INACCESSIBLE)
            }
        }
    }

    pendingImageSelection?.let { request ->
        key(request.id) {
            ExternalImageSelection(
                request = request,
                preferencesController = preferencesController,
                environment = imageEnvironment,
                onReceived = {
                    if (pendingImageSelection?.id == request.id) {
                        pendingImageSelection = pendingImageSelection?.copy(resultReceived = true)
                    }
                },
                onInvalidated = {
                    if (pendingImageSelection?.id == request.id) {
                        pendingImageSelection = pendingImageSelection?.copy(cancelled = true)
                    }
                },
                onComplete = complete@{ result ->
                    if (pendingImageSelection?.id != request.id) return@complete
                    val cancelled = pendingImageSelection?.cancelled == true
                    pendingImageSelection = null
                    if (cancelled || !canEditPreferences()) return@complete
                    when (result) {
                        is ExternalImageSelectionResult.Image -> {
                            if (request.route != ExternalImageSelectionRoute.DOCUMENT &&
                                request.route != ExternalImageSelectionRoute.PHOTO
                            ) return@complete
                            if (result.uri == null) finishImageSelection(request.slot, null)
                            else importSelectedImage(request.slot, result.uri)
                        }
                        is ExternalImageSelectionResult.Permission -> {
                            if (request.route != ExternalImageSelectionRoute.LEGACY_MEDIA_PERMISSION &&
                                request.route != ExternalImageSelectionRoute.MEDIA_PERMISSION
                            ) return@complete
                            if (result.granted) openMediaStore(request.slot)
                            else finishImageSelection(request.slot, OperatorImageSelectionFeedback.PERMISSION_DENIED)
                        }
                        ExternalImageSelectionResult.LaunchFailed -> {
                            finishImageSelection(request.slot, OperatorImageSelectionFeedback.INACCESSIBLE)
                        }
                        ExternalImageSelectionResult.ReadFailed -> Unit
                    }
                },
            )
        }
    }
    val beginImageSelection: (OperatorImageSlot) -> Unit = begin@{ slot ->
        if (!canEditPreferences() || pendingImageSelection != null) return@begin
        imageSelectionFeedback = null
        val decision = try {
            imageSelectionCoordinator.decide(imageEnvironment.capabilities())
        } catch (_: Exception) {
            finishImageSelection(slot, OperatorImageSelectionFeedback.INACCESSIBLE)
            return@begin
        }
        when (decision) {
            OperatorImageSelectionDecision.OpenDocument -> {
                pendingImageSelection = PendingExternalImageSelection(slot, ExternalImageSelectionRoute.DOCUMENT)
            }
            OperatorImageSelectionDecision.PhotoPicker -> {
                pendingImageSelection = PendingExternalImageSelection(slot, ExternalImageSelectionRoute.PHOTO)
            }
            OperatorImageSelectionDecision.MediaStore -> openMediaStore(slot)
            is OperatorImageSelectionDecision.RequestPermission -> {
                val route = when (decision.permission) {
                    OperatorImageReadPermission.LEGACY_MEDIA_IMAGES -> ExternalImageSelectionRoute.LEGACY_MEDIA_PERMISSION
                    OperatorImageReadPermission.MEDIA_IMAGES -> ExternalImageSelectionRoute.MEDIA_PERMISSION
                }
                pendingImageSelection = PendingExternalImageSelection(slot, route)
            }
        }
    }
    LaunchedEffect(preferencesReadState) {
        if (preferencesReadState is OperatorPreferencesReadState.ReadError) {
            // Keep a cancelled launch registered until its result is drained;
            // unregistering early would leave its URI queued in AndroidX.
            pendingImageSelection = pendingImageSelection?.copy(cancelled = true)
        }
        if (!preferencesReady) {
            mediaPickerSession = null
            imageSelectionFeedback = null
        }
    }
    LaunchedEffect(imageSelectionFeedback) {
        val shown = imageSelectionFeedback ?: return@LaunchedEffect
        delay(5_000L)
        if (imageSelectionFeedback == shown) imageSelectionFeedback = null
    }
    val campaignEngine = remember { CampaignEngine() }
    val qrCodeGenerator = remember { QrCodeGenerator() }
    val bootstrap by bootstrapState.collectAsStateWithLifecycle(
        initialValue = SnapshotBootstrapState.Pending,
    )
    // Authentication runs once per subscription/Room invalidation. A completed
    // bootstrap explicitly retries a collector that saw pre-recovery corruption.
    var readAttempt by remember { mutableLongStateOf(0L) }
    val displayScheduleFlow = remember(prayerScheduleRepository, bootstrap, readAttempt) {
        prayerScheduleRepository.observeForDisplay(retryTransient = bootstrap is SnapshotBootstrapState.Ready)
    }
    val observedSchedule by displayScheduleFlow
        .collectAsStateWithLifecycle(initialValue = DisplayScheduleState.Unavailable)
    val availableSchedule = (observedSchedule as? DisplayScheduleState.Available)?.schedule
    val campaignPreview = remember(
        knownPreferences != null,
        availableSchedule,
        preferences.qrConfiguration,
        campaignEngine,
        qrCodeGenerator,
    ) {
        if (knownPreferences == null) return@remember null
        val operatorCampaign = preferences.qrConfiguration
            .takeUnless { it.isEmpty }
            ?.toCampaignInput()
            ?.let(campaignEngine::preview)
            ?.let { it as? CampaignPreview.Valid }
            ?.campaign
        val snapshotCampaign = if (preferences.qrConfiguration.isEmpty) {
            availableSchedule?.let { schedule ->
                val validPreviews = schedule.toCampaignInputs().mapNotNull { campaign ->
                    (campaignEngine.preview(campaign) as? CampaignPreview.Valid)?.campaign
                }
                validPreviews.singleOrNull()
            }
        } else {
            null
        }
        (operatorCampaign ?: snapshotCampaign)?.let { campaign ->
            runCatching {
                campaign.toQrCampaignUiState(
                    qrCode = qrCodeGenerator.generate(campaign.httpsUrl),
                    preview = true,
                )
            }.getOrNull()
        }
    }
    val donationQrState = remember(preferences.donationConfiguration, qrCodeGenerator) {
        preferences.donationConfiguration
            .takeUnless { it.isEmpty }
            ?.toDonationCampaignInput()
            ?.let(campaignEngine::preview)
            ?.let { it as? CampaignPreview.Valid }
            ?.campaign
            ?.let { campaign ->
                runCatching {
                    campaign.toQrCampaignUiState(
                        qrCode = qrCodeGenerator.generate(campaign.httpsUrl),
                        preview = false,
                    )
                }.getOrNull()
            }
    }

    AppLanguageProvider(preferences.languageTag) {
        NamazTvTheme {
            Box(Modifier.fillMaxSize().background(NamazTvTheme.colors.backgroundBottom)) {
                Column(Modifier.fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = DISPLAY_ROUTE,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    ) {
                        composable(DISPLAY_ROUTE) {
                            DisplayRoute(
                                schedule =
                                    (observedSchedule as? DisplayScheduleState.Available)?.schedule,
                                localDiagnostic =
                                    (observedSchedule as? DisplayScheduleState.Diagnostic)?.supportCode,
                                bootstrapState = bootstrap,
                                clock = clock,
                                tickIntervalMillis = tickIntervalMillis,
                                campaignEngine = campaignEngine,
                                qrCodeGenerator = qrCodeGenerator,
                                operatorPreferences = preferences,
                                operatorPreferencesKnown = knownPreferences != null,
                                donationQrState = donationQrState,
                                donationAssetVersion = donationAssetVersion,
                                screenRetentionShiftEnabled =
                                    preferences.screenRetentionShiftEnabled,
                                onRetryRead = { readAttempt++ },
                                onOpenSettings = { navController.navigate(SETTINGS_ROUTE) { launchSingleTop = true } },
                                background = {
                                    TvAtmosphericBackground(
                                        styleId = preferences.backgroundStyleId,
                                        customAssetVersion = customAssetVersion,
                                        compact = preferences.scheduleLayoutMode == ScheduleLayoutMode.RIGHT_SIDE_COMPACT &&
                                            !(preferences.displayMode == OperatorDisplayMode.DONATION && donationQrState != null),
                                    )
                                },
                            )
                        }
                        composable(SETTINGS_ROUTE) {
                            TvAtmosphericBackground(preferences.backgroundStyleId, customAssetVersion = customAssetVersion)
                            if (!preferencesReady) {
                                OperatorPreferencesRecoveryScreen(
                                    loading = preferencesReadState is OperatorPreferencesReadState.Loading,
                                    usesLastKnownGood = knownPreferences != null,
                                    onRetry = preferencesController::retryRead,
                                    onBack = { navController.popBackStack() },
                                )
                                return@composable
                            }
                            SettingsShell(
                                initialDestination = SettingsDestination.fromRoute(
                                    preferences.lastSettingsDestination,
                                ),
                                onDestinationChanged = { destination ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository.setLastSettingsDestination(
                                                destination.route,
                                            )
                                        } catch (_: IOException) {
                                            // Focus remains usable if non-critical persistence fails.
                                        }
                                    }
                                },
                                onExit = { navController.popBackStack() },
                                onOpenDeviceSetup = deviceSetupController?.let {
                                    openSetup@{
                                        if (!canEditPreferences()) return@openSetup
                                        navController.navigate(DeviceSetupRoute) {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                campaignPreview = campaignPreview,
                                schedule = availableSchedule,
                                clock = clock,
                                preferences = preferences,
                                buildIdentity = currentAppBuildIdentity(),
                                pilotLocalRuntime = BuildConfig.PILOT_LOCAL_RUNTIME,
                                onShowIqamahOnScheduleChanged = { enabled ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository.setShowIqamahOnSchedule(enabled)
                                        } catch (_: IOException) {
                                            // Retain the persisted presentation.
                                        }
                                    }
                                },
                                onScheduleBlockTransparencyChanged = { percent ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository.setScheduleBlockTransparency(percent)
                                        } catch (_: IOException) {
                                            // Keep the last persisted value when storage is unavailable.
                                        }
                                    }
                                },
                                onScheduleLayoutModeChanged = { mode ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository.setScheduleLayoutMode(mode)
                                        } catch (_: IOException) {
                                            // Retain the persisted presentation.
                                        }
                                    }
                                },
                                onScreenRetentionShiftChanged = { enabled ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository
                                                .setScreenRetentionShiftEnabled(enabled)
                                        } catch (_: IOException) {
                                            // The display remains usable if a preference write fails.
                                        }
                                    }
                                },
                                onMosquePresentationIdentityChanged = { identity ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository
                                                .setMosquePresentationIdentity(identity)
                                        } catch (_: IOException) {
                                            // The last valid local display identity remains active.
                                        } catch (_: IllegalArgumentException) {
                                            // Invalid local labels never replace canonical fallbacks.
                                        }
                                    }
                                },
                                onBackgroundStyleChanged = { styleId ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository.setBackgroundStyleId(styleId)
                                        } catch (_: IOException) {
                                            // The current background remains if persistence fails.
                                        }
                                    }
                                },
                                onLanguageChanged = { languageTag ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository.setLanguageTag(languageTag)
                                        } catch (_: IOException) {
                                            // The current language remains if persistence fails.
                                        }
                                    }
                                },
                                onQrConfigurationChanged = { configuration ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository.setQrConfiguration(configuration)
                                        } catch (_: IOException) {
                                            // The last valid local QR remains active if persistence fails.
                                        } catch (_: IllegalArgumentException) {
                                            // Invalid operator input is rejected without changing the display.
                                        }
                                    }
                                },
                                onIqamahConfigurationChanged = { configuration ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository
                                                .setIqamahConfiguration(configuration)
                                        } catch (_: IOException) {
                                            // The last valid local iqamah settings remain active.
                                        } catch (_: IllegalArgumentException) {
                                            // Invalid operator input is rejected without changing the display.
                                        }
                                    }
                                },
                                onDonationConfigurationChanged = { configuration ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository
                                                .setDonationConfiguration(configuration)
                                        } catch (_: IOException) {
                                            // The last valid donation screen remains active.
                                        } catch (_: IllegalArgumentException) {
                                            // Invalid operator input is rejected without state change.
                                        }
                                    }
                                },
                                onDonationDisplayModeChanged = { configuration, mode ->
                                    editPreferences {
                                        try {
                                            operatorPreferencesRepository
                                                .setDonationConfiguration(configuration)
                                            if (canEditPreferences()) operatorPreferencesRepository.setDisplayMode(mode)
                                        } catch (_: IOException) {
                                            // A partial write cannot enable an invalid donation screen.
                                        } catch (_: IllegalArgumentException) {
                                            // Invalid content cannot replace the prayer schedule.
                                        }
                                    }
                                },
                                onPickCustomBackground = {
                                    beginImageSelection(OperatorImageSlot.BACKGROUND)
                                },
                                onPickCustomDonationImage = {
                                    beginImageSelection(OperatorImageSlot.DONATION)
                                },
                                customAssetVersion = customAssetVersion,
                                donationAssetVersion = donationAssetVersion,
                                imagePickerFocusRequest = imagePickerFocusRequest,
                                onOpenSystemSettings = {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${context.packageName}"),
                                        ),
                                    )
                                },
                            )
                        }
                        if (deviceSetupController != null) {
                            composable<DeviceSetupRoute> {
                                TvAtmosphericBackground(preferences.backgroundStyleId, customAssetVersion = customAssetVersion)
                                if (!preferencesReady) {
                                    OperatorPreferencesRecoveryScreen(
                                        loading = preferencesReadState is OperatorPreferencesReadState.Loading,
                                        usesLastKnownGood = knownPreferences != null,
                                        onRetry = preferencesController::retryRead,
                                        onBack = { navController.popBackStack() },
                                    )
                                    return@composable
                                }
                                val setupState by deviceSetupController.state.collectAsStateWithLifecycle()
                                LaunchedEffect(setupState.activation) {
                                    if (setupState.activation is ScheduleActivationUiState.Activated && canEditPreferences()) {
                                        try {
                                            operatorPreferencesRepository.setMosquePresentationIdentity(
                                                OperatorMosquePresentationIdentity(),
                                            )
                                        } catch (_: IOException) {
                                            // The newly selected schedule remains active and explicit.
                                        }
                                        deviceSetupController.resetAfterExit()
                                        navController.popBackStack(DISPLAY_ROUTE, inclusive = false)
                                    }
                                }
                                val backOrExit = {
                                    if (setupState.step == DeviceSetupStep.SEARCH) {
                                        deviceSetupController.resetAfterExit()
                                        navController.popBackStack()
                                    } else {
                                        deviceSetupController.backToSearch()
                                    }
                                    Unit
                                }
                                DeviceScheduleSetupScreen(
                                    state = setupState,
                                    activeSchedule = availableSchedule?.toActiveScheduleSummaryUi(),
                                    onQueryChanged = { if (canEditPreferences()) deviceSetupController.onQueryChanged(it) },
                                    onRetrySearch = { if (canEditPreferences()) deviceSetupController.retrySearch() },
                                    onCitySelected = { if (canEditPreferences()) deviceSetupController.selectCity(it) },
                                    onBack = backOrExit,
                                    onRetryScheduleChoices = { if (canEditPreferences()) deviceSetupController.retryScheduleChoices() },
                                    onScheduleChoiceSelected = { if (canEditPreferences()) deviceSetupController.selectScheduleChoice(it) },
                                    onRetryScheduleChoiceRequest = { if (canEditPreferences()) deviceSetupController.retryScheduleChoiceRequest() },
                                    onActivatePreview = { if (canEditPreferences()) deviceSetupController.activatePreview() },
                                )
                            }
                        }
                    }
                    if (!preferencesReady && (currentEntry?.destination?.route ?: DISPLAY_ROUTE) == DISPLAY_ROUTE) {
                        OperatorPreferencesWarning(
                            usesLastKnownGood = knownPreferences != null,
                            loading = preferencesReadState is OperatorPreferencesReadState.Loading,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp).padding(bottom = 24.dp),
                        )
                    }
                }
                mediaPickerSession?.takeIf { preferencesReady }?.let { session ->
                    MediaStoreImagePickerScreen(
                        content = session.content,
                        loading = session.loading,
                        onSelect = { image: OperatorMediaImage ->
                            mediaPickerSession = null
                            importSelectedImage(session.slot, Uri.parse(image.contentUri))
                        },
                        onLoadMore = {
                            if (canEditPreferences() && !session.loading && session.content.nextOffset != null) {
                                mediaPickerSession = session.copy(loading = true)
                                coroutineScope.launch {
                                    try {
                                        val content = mediaPager.loadNext(session.content)
                                        if (mediaPickerSession?.slot == session.slot) {
                                            mediaPickerSession = session.copy(
                                                content = content,
                                                loading = false,
                                            )
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: SecurityException) {
                                        mediaPickerSession = null
                                        finishImageSelection(
                                            session.slot,
                                            OperatorImageSelectionFeedback.PERMISSION_DENIED,
                                        )
                                    } catch (_: Exception) {
                                        mediaPickerSession = null
                                        finishImageSelection(
                                            session.slot,
                                            OperatorImageSelectionFeedback.INACCESSIBLE,
                                        )
                                    }
                                }
                            }
                        },
                        onCancel = {
                            mediaPickerSession = null
                            finishImageSelection(session.slot, null)
                        },
                    )
                }
                imageSelectionFeedback?.let { feedback ->
                    Box(
                        modifier = Modifier.fillMaxSize().padding(bottom = 30.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        OperatorImageFeedbackBanner(feedback)
                    }
                }
            }
        }
    }
}

private fun LocalPrayerSchedule.toActiveScheduleSummaryUi(): ActiveScheduleSummaryUi {
    val identity = toMosqueDisplayIdentity()
    return ActiveScheduleSummaryUi(
        cityName = identity.locality ?: locality ?: mosqueName,
        authorityName = attribution ?: authorityName,
        sourceName = sourceId,
        timezone = timezoneId,
    )
}

// A delayed frame must not push every subsequent tick later in the second.
internal fun millisToNextDisplayTick(now: Instant, intervalMillis: Long): Long {
    require(intervalMillis > 0)
    return intervalMillis - Math.floorMod(now.toEpochMilli(), intervalMillis)
}

@Composable
private fun DisplayRoute(
    schedule: LocalPrayerSchedule?,
    localDiagnostic: String?,
    bootstrapState: SnapshotBootstrapState,
    clock: Clock,
    tickIntervalMillis: Long?,
    campaignEngine: CampaignEngine,
    qrCodeGenerator: QrCodeGenerator,
    operatorPreferences: OperatorPreferences,
    operatorPreferencesKnown: Boolean,
    donationQrState: QrCampaignUiState?,
    donationAssetVersion: Long,
    screenRetentionShiftEnabled: Boolean,
    onRetryRead: () -> Unit,
    onOpenSettings: () -> Unit,
    background: @Composable () -> Unit,
) {
    DisplayKeepAwakeEffect()
    var currentInstant by remember(clock) {
        mutableStateOf(clock.instant())
    }
    LaunchedEffect(clock, tickIntervalMillis) {
        if (tickIntervalMillis != null) {
            while (true) {
                val now = clock.instant()
                currentInstant = now
                delay(millisToNextDisplayTick(now, tickIntervalMillis))
            }
        }
    }
    if (schedule != null) {
        ConnectedDisplayContent(
            schedule = schedule,
            currentInstant = currentInstant,
            bootstrapState = bootstrapState,
            campaignEngine = campaignEngine,
            qrCodeGenerator = qrCodeGenerator,
            operatorPreferences = operatorPreferences,
            operatorPreferencesKnown = operatorPreferencesKnown,
            donationQrState = donationQrState,
            donationAssetVersion = donationAssetVersion,
            screenRetentionShiftEnabled = screenRetentionShiftEnabled,
            onOpenSettings = onOpenSettings,
            background = background,
        )
        return
    }
    background()
    DisplayUnavailableScreen(
        localDiagnostic = localDiagnostic,
        onRetryRead = onRetryRead.takeIf { localDiagnostic != null },
        bootstrapState = bootstrapState,
        retentionOffset = if (screenRetentionShiftEnabled) {
            screenRetentionOffsetAt(currentInstant)
        } else {
            DpOffset.Zero
        },
        onOpenSettings = onOpenSettings,
    )
}

@Composable
internal fun ConnectedDisplayContent(
    schedule: LocalPrayerSchedule,
    currentInstant: Instant,
    bootstrapState: SnapshotBootstrapState,
    campaignEngine: CampaignEngine,
    qrCodeGenerator: QrCodeGenerator,
    operatorPreferences: OperatorPreferences = OperatorPreferences(),
    operatorPreferencesKnown: Boolean = true,
    donationQrState: QrCampaignUiState? = null,
    donationAssetVersion: Long = 0L,
    screenRetentionShiftEnabled: Boolean = true,
    onOpenSettings: () -> Unit,
    background: @Composable () -> Unit = {},
) {
    val strings = appStrings()
    val retentionOffset = if (screenRetentionShiftEnabled) {
        screenRetentionOffsetAt(currentInstant)
    } else {
        DpOffset.Zero
    }
    val countdownPolicy = remember(operatorPreferences.showIqamahOnSchedule, operatorPreferencesKnown) {
        CountdownPolicy(
            includeIqamah = operatorPreferencesKnown && operatorPreferences.showIqamahOnSchedule,
            includeJumuah = operatorPreferencesKnown,
        )
    }
    val engine = remember(countdownPolicy) { PrayerTimeEngine(countdownPolicy) }
    val mosqueZone = remember(schedule.timezoneId) {
        try { ZoneId.of(schedule.timezoneId) } catch (_: DateTimeException) { null }
    }
    val mosqueLocalDate = remember(currentInstant, mosqueZone) {
        mosqueZone?.let { currentInstant.atZone(it).toLocalDate() }
    }
    val preparation = rememberDisplaySchedulePreparation(
        DisplaySchedulePreparationRequest(
            schedule = schedule,
            iqamahConfiguration = operatorPreferences.iqamahConfiguration,
            localDate = mosqueLocalDate,
            preferencesKnown = operatorPreferencesKnown,
            countdownPolicy = countdownPolicy,
        ),
    )
    if (preparation !is PrayerSchedulePreparation.Ready) {
        background()
        DisplayUnavailableScreen(
            localDiagnostic = (preparation as? PrayerSchedulePreparation.Invalid)?.supportCode,
            schedule = schedule,
            mosqueDate = mosqueLocalDate,
            bootstrapState = bootstrapState,
            preparing = preparation == null,
            retentionOffset = retentionOffset,
            onOpenSettings = onOpenSettings,
        )
        return
    }
    val resolution = remember(preparation, currentInstant, engine) {
        engine.resolve(preparation.schedule, currentInstant)
    }
    if (resolution is PrayerTimeResolution.Unavailable) {
        background()
        DisplayUnavailableScreen(
            localDiagnostic = resolution.supportCode,
            schedule = schedule,
            mosqueDate = mosqueLocalDate,
            bootstrapState = bootstrapState,
            retentionOffset = retentionOffset,
            onOpenSettings = onOpenSettings,
        )
        return
    }
    val resolvedCampaign = remember(
        operatorPreferencesKnown,
        schedule.campaigns,
        operatorPreferences.qrConfiguration,
        currentInstant,
        campaignEngine,
    ) {
        if (!operatorPreferencesKnown) return@remember null
        val operatorCampaign = operatorPreferences.qrConfiguration
            .takeUnless { it.isEmpty }
            ?.toCampaignInput()
            ?.let(campaignEngine::preview)
            ?.let { it as? CampaignPreview.Valid }
            ?.campaign
        if (operatorPreferences.qrConfiguration.isEmpty) {
            operatorCampaign ?: (campaignEngine.resolve(schedule.toCampaignInputs(), currentInstant)
                as? CampaignResolution.Active)?.campaign
        } else {
            operatorCampaign
        }
    }
    val campaign = remember(resolvedCampaign, qrCodeGenerator) {
        resolvedCampaign?.let { resolved ->
            runCatching {
                resolved.toQrCampaignUiState(
                    qrCode = qrCodeGenerator.generate(resolved.httpsUrl),
                    preview = false,
                )
            }.getOrNull()
        }
    }
    val recoveryCode = (bootstrapState as? SnapshotBootstrapState.Ready)?.recoveryCode
    val displayState = schedule.toPrayerDisplayUiState(
        resolution = resolution as PrayerTimeResolution.Available,
        strings = strings,
        showIqamahOnSchedule = operatorPreferencesKnown && operatorPreferences.showIqamahOnSchedule,
        displayIdentity = schedule.toMosqueDisplayIdentity(
            operatorPreferences.mosquePresentationIdentity,
        ),
    ).copy(supportCode = recoveryCode, campaign = campaign)
    if (operatorPreferences.displayMode == OperatorDisplayMode.DONATION && donationQrState != null) {
        DonationDisplayScreen(
            configuration = operatorPreferences.donationConfiguration,
            qrState = donationQrState,
            status = DonationStatusUiState(
                dateLabel = displayState.dateLabel,
                weekdayLabel = displayState.weekdayLabel,
                mosqueLocalTime = displayState.mosqueLocalTime.take(5),
                currentPrayerLabel = displayState.currentPrayerLabel,
            ),
            customAssetVersion = donationAssetVersion,
            retentionOffset = retentionOffset,
            onOpenSettings = onOpenSettings,
        )
    } else {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalScheduleFrost provides remember { ScheduleFrost() },
            LocalScheduleBlockTransparency provides operatorPreferences.scheduleBlockTransparency,
        ) {
            background()
            if (operatorPreferences.scheduleLayoutMode == ScheduleLayoutMode.RIGHT_SIDE_COMPACT) {
                CompactPrayerDisplay(
                    state = displayState,
                    retentionOffset = retentionOffset,
                    onOpenSettings = onOpenSettings,
                )
            } else {
                MainPrayerDisplay(
                    state = displayState,
                    retentionOffset = retentionOffset,
                    onOpenSettings = onOpenSettings,
                )
            }
        }
    }
}

@Composable
private fun DisplayUnavailableScreen(
    localDiagnostic: String?,
    bootstrapState: SnapshotBootstrapState,
    preparing: Boolean = false,
    schedule: LocalPrayerSchedule? = null,
    mosqueDate: LocalDate? = null,
    onRetryRead: (() -> Unit)? = null,
    retentionOffset: DpOffset = DpOffset.Zero,
    onOpenSettings: () -> Unit,
) {
    val code = localDiagnostic ?: (bootstrapState as? SnapshotBootstrapState.Diagnostic)?.supportCode
    val loading = preparing || (code == null && bootstrapState == SnapshotBootstrapState.Pending)
    val reason = when {
        loading -> appString(R.string.validating_local_snapshot)
        code == "SCHEDULE_DATE_OUTSIDE_COVERAGE" && schedule != null && mosqueDate != null -> {
            val today = mosqueDate.toString()
            val message = when {
                today < schedule.coverageFrom -> R.string.schedule_not_started
                today > schedule.coverageTo -> R.string.schedule_ended
                else -> R.string.schedule_missing_day
            }
            appString(message, today, schedule.coverageFrom, schedule.coverageTo)
        }
        code == "SNAPSHOT_DATABASE_READ_FAILED" -> appString(R.string.schedule_read_failed)
        code == null || code == "NO_LOCAL_SNAPSHOT" -> appString(R.string.no_current_local_schedule)
        else -> appString(R.string.schedule_verification_failed)
    }
    val settingsFocusRequester = remember { FocusRequester() }
    LaunchedEffect(settingsFocusRequester) {
        withFrameNanos { }
        withFrameNanos { }
        runCatching { settingsFocusRequester.requestFocus() }
    }

    TvSafeFrame(
        testTag = DISPLAY_UNAVAILABLE_TAG,
        contentAlignment = Alignment.Center,
        contentOffset = retentionOffset,
        contentShiftBudget = SCREEN_RETENTION_SHIFT_BUDGET,
    ) {
        TvGlassPanel(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .testTag(UNAVAILABLE_PANEL_TAG),
            radius = 28.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 42.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = appString(if (loading) R.string.schedule_loading else R.string.schedule_unavailable),
                    modifier = Modifier.semantics { heading() },
                    fontSize = 34.sp,
                    color = NamazTvTheme.colors.textPrimary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Text(
                    text = reason,
                    modifier = Modifier.padding(vertical = 14.dp),
                    fontSize = 21.sp,
                    color = NamazTvTheme.colors.textPrimary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                if (!loading && code != null) {
                    Text(
                        text = appString(R.string.support_code, code),
                        modifier = Modifier.padding(bottom = 16.dp),
                        fontSize = 16.sp,
                        color = NamazTvTheme.colors.textSecondary,
                    )
                }
                if (
                    bootstrapState is SnapshotBootstrapState.Ready &&
                    bootstrapState.recoveryCode != null
                ) {
                    Text(
                        text = appString(R.string.support_code, bootstrapState.recoveryCode),
                        modifier = Modifier.padding(bottom = 24.dp),
                        fontSize = 20.sp,
                        color = NamazTvTheme.colors.warning,
                    )
                }
                val buttonColors = ButtonDefaults.colors(
                    containerColor = NamazTvTheme.colors.accentSoft,
                    contentColor = NamazTvTheme.colors.accent,
                    focusedContainerColor = NamazTvTheme.colors.accent,
                    focusedContentColor = NamazTvTheme.colors.backgroundBottom,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Button(
                        onClick = onOpenSettings,
                        colors = buttonColors,
                        modifier = Modifier.testTag(MAIN_DISPLAY_SETTINGS_TAG).focusRequester(settingsFocusRequester),
                    ) {
                        Text(appString(R.string.open_settings))
                    }
                    if (onRetryRead != null) {
                        Button(onClick = onRetryRead, colors = buttonColors, modifier = Modifier.testTag("schedule-retry")) {
                            Text(appString(R.string.device_setup_retry))
                        }
                    }
                }
            }
        }
    }
}

internal sealed interface DisplayScheduleState {
    data object Unavailable : DisplayScheduleState
    data class Available(val schedule: LocalPrayerSchedule) : DisplayScheduleState
    data class Diagnostic(val supportCode: String) : DisplayScheduleState
}

internal fun PrayerScheduleRepository.observeForDisplay(retryTransient: Boolean): Flow<DisplayScheduleState> =
    observeActiveSchedule()
        .map { schedule ->
            schedule?.let(DisplayScheduleState::Available) ?: DisplayScheduleState.Unavailable
        }
        .retryWhen { error, attempt ->
            val transient = error is IOException || error is SQLiteDatabaseLockedException || error is SQLiteDiskIOException
            if (!retryTransient || !transient || attempt >= 2) return@retryWhen false
            // Clear a previously displayed day before waiting for a fresh authenticated read.
            emit(DisplayScheduleState.Diagnostic("SNAPSHOT_DATABASE_READ_FAILED"))
            delay(if (attempt == 0L) 1_000L else 3_000L)
            true
        }
        .catch { error ->
            if (error is CancellationException) throw error
            val supportCode = if (error is CorruptLocalSnapshotException) {
                "SNAPSHOT_LOCAL_${error.code.uppercase()}"
            } else {
                "SNAPSHOT_DATABASE_READ_FAILED"
            }
            emit(DisplayScheduleState.Diagnostic(supportCode))
        }

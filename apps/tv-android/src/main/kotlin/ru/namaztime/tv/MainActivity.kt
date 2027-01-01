package ru.namaztime.tv

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ru.namaztime.tv.data.local.NamazDatabase
import ru.namaztime.tv.data.local.SnapshotImporter
import ru.namaztime.tv.data.local.SnapshotSelectionGuard
import ru.namaztime.tv.data.snapshot.BundledSnapshotBootstrapper
import ru.namaztime.tv.data.snapshot.PilotLocalSnapshotTrust
import ru.namaztime.tv.presentation.NamazTvApp
import ru.namaztime.tv.presentation.DeviceSetupViewModel
import ru.namaztime.tv.presentation.OperatorPreferencesViewModel
import ru.namaztime.tv.repository.DataStoreOperatorPreferencesRepository
import ru.namaztime.tv.repository.RoomPrayerScheduleRepository
import ru.namaztime.tv.sync.EncryptedDeviceProvisioningStore
import ru.namaztime.tv.sync.HttpUrlConnectionDeviceSyncTransport
import ru.namaztime.tv.sync.createRuntimeDeviceSetup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val Context.operatorPreferencesDataStore by preferencesDataStore(
    name = "operator_preferences",
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferencesDataStore = applicationContext.operatorPreferencesDataStore
        val preferencesViewModel = ViewModelProvider(
            this,
            viewModelFactory {
                initializer {
                    OperatorPreferencesViewModel(
                        DataStoreOperatorPreferencesRepository(preferencesDataStore),
                    )
                }
            },
        )[OperatorPreferencesViewModel::class.java]
        val database = NamazDatabase.open(applicationContext)
        val pilotLocalVerifier = if (BuildConfig.PILOT_LOCAL_RUNTIME) {
            PilotLocalSnapshotTrust.verifier(applicationContext)
        } else {
            null
        }
        val baseScheduleRepository = RoomPrayerScheduleRepository(
            database.snapshotDao(), pilotLocalVerifier?.selectionTrust(),
        )
        val setupRuntime = createRuntimeDeviceSetup(
            context = applicationContext,
            transport = HttpUrlConnectionDeviceSyncTransport(),
            provisioningStore = EncryptedDeviceProvisioningStore(applicationContext),
            baseScheduleRepository = baseScheduleRepository,
        )
        val setupViewModel = ViewModelProvider(
            this,
            viewModelFactory {
                initializer {
                    DeviceSetupViewModel(
                        setupGateway = setupRuntime.gateway,
                        savedStateHandle = createSavedStateHandle(),
                    )
                }
            },
        )[DeviceSetupViewModel::class.java]
        val bootstrapper = if (pilotLocalVerifier != null) {
            PilotLocalSnapshotTrust.bootstrapper(applicationContext, database, pilotLocalVerifier)
        } else {
            BundledSnapshotBootstrapper(
                selectionGuard = SnapshotSelectionGuard(database),
                importer = SnapshotImporter(database),
                assetSource = null,
            )
        }
        setContent {
            NamazTvApp(
                operatorPreferencesRepository = preferencesViewModel.repository,
                operatorPreferencesController = preferencesViewModel,
                prayerScheduleRepository = setupRuntime.scheduleRepository,
                bootstrapState = bootstrapper.state,
                deviceSetupController = setupViewModel,
            )
        }
        lifecycleScope.launch(Dispatchers.IO) {
            bootstrapper.bootstrapIfNeeded()
        }
    }
}

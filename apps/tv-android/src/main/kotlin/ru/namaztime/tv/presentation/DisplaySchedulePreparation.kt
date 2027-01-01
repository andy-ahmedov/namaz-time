package ru.namaztime.tv.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.namaztime.tv.domain.CountdownPolicy
import ru.namaztime.tv.domain.PrayerSchedulePreparation
import ru.namaztime.tv.domain.PrayerTimeEngine
import ru.namaztime.tv.repository.LocalPrayerSchedule
import ru.namaztime.tv.repository.OperatorIqamahConfiguration
import ru.namaztime.tv.repository.toTimeEngineInput

internal data class DisplaySchedulePreparationRequest(
    val schedule: LocalPrayerSchedule,
    val iqamahConfiguration: OperatorIqamahConfiguration,
    val localDate: LocalDate?,
    val preferencesKnown: Boolean,
    val countdownPolicy: CountdownPolicy,
)

internal interface DisplaySchedulePreparer {
    suspend fun prepare(request: DisplaySchedulePreparationRequest): PrayerSchedulePreparation
}

internal class DefaultDisplaySchedulePreparer(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : DisplaySchedulePreparer {
    override suspend fun prepare(request: DisplaySchedulePreparationRequest): PrayerSchedulePreparation =
        withContext(dispatcher) {
            try {
                val projectionInstant = request.localDate
                    ?.atStartOfDay(ZoneId.of(request.schedule.timezoneId))?.toInstant()
                val input = request.schedule.toTimeEngineInput(request.iqamahConfiguration, projectionInstant)
                val knownInput = if (request.preferencesKnown) input else input.copy(
                    iqamahRules = emptyList(),
                    iqamahDateOverrides = emptyList(),
                    jumuahSessions = emptyList(),
                )
                currentCoroutineContext().ensureActive()
                PrayerTimeEngine(request.countdownPolicy).prepare(knownInput)
            } catch (_: DateTimeException) {
                PrayerSchedulePreparation.Invalid("SCHEDULE_INVALID_LOCAL_VALUE")
            } catch (_: IllegalArgumentException) {
                PrayerSchedulePreparation.Invalid("SCHEDULE_INVALID_LOCAL_VALUE")
            }
        }
}

internal val LocalDisplaySchedulePreparer = staticCompositionLocalOf<DisplaySchedulePreparer> {
    DefaultDisplaySchedulePreparer()
}

@Composable
internal fun rememberDisplaySchedulePreparation(
    request: DisplaySchedulePreparationRequest,
): PrayerSchedulePreparation? {
    val preparer = LocalDisplaySchedulePreparer.current
    // Reset during composition: a previous policy/snapshot must never render while
    // its replacement is pending. Each cancelled effect owns its old state cell.
    var preparation by remember(preparer, request) { mutableStateOf<PrayerSchedulePreparation?>(null) }
    LaunchedEffect(preparer, request) {
        val result = preparer.prepare(request)
        currentCoroutineContext().ensureActive()
        preparation = result
    }
    return preparation
}

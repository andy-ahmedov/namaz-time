package ru.namaztime.tv.presentation

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import ru.namaztime.tv.repository.OperatorPreferences
import ru.namaztime.tv.repository.OperatorPreferencesRepository

sealed interface OperatorPreferencesReadState {
    data object Loading : OperatorPreferencesReadState
    data class Ready(val value: OperatorPreferences) : OperatorPreferencesReadState
    data class ReadError(val lastKnownGood: OperatorPreferences?) : OperatorPreferencesReadState
}

interface OperatorPreferencesReadController {
    val state: StateFlow<OperatorPreferencesReadState>

    @MainThread
    fun retryRead()
}

class OperatorPreferencesViewModel(
    val repository: OperatorPreferencesRepository,
) : ViewModel(), OperatorPreferencesReadController {
    private val mutableState = MutableStateFlow<OperatorPreferencesReadState>(
        OperatorPreferencesReadState.Loading,
    )
    override val state: StateFlow<OperatorPreferencesReadState> = mutableState.asStateFlow()

    // This is deliberately process-local: an unread store cannot be replaced by
    // saved UI state after process death. The retained ViewModel handles recreation.
    private var lastKnownGood: OperatorPreferences? = null
    private var readJob: Job? = null

    init {
        startRead()
    }

    @MainThread
    override fun retryRead() {
        if (mutableState.value is OperatorPreferencesReadState.ReadError) startRead()
    }

    private fun startRead() {
        if (readJob?.isActive == true) return
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var retries = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                try {
                    repository.preferences.collect { preferences ->
                        currentCoroutineContext().ensureActive()
                        lastKnownGood = preferences
                        retries = 0
                        mutableState.value = OperatorPreferencesReadState.Ready(preferences)
                    }
                    return@launch
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                    mutableState.value = OperatorPreferencesReadState.ReadError(lastKnownGood)
                    val retryDelay = RETRY_DELAYS_MILLIS.getOrNull(retries++) ?: return@launch
                    delay(retryDelay)
                }
            }
        }
        // Publish the job before starting it, including synchronous Main.immediate
        // emissions, so retries never create a second reader.
        readJob = job
        job.start()
    }

    private companion object {
        val RETRY_DELAYS_MILLIS = listOf(1_000L, 2_000L, 4_000L)
    }
}

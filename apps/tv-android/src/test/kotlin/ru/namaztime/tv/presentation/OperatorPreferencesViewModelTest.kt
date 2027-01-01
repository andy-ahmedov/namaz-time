package ru.namaztime.tv.presentation

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import ru.namaztime.tv.repository.DataStoreOperatorPreferencesRepository
import ru.namaztime.tv.repository.OperatorIqamahConfiguration
import ru.namaztime.tv.repository.OperatorPreferences

@OptIn(ExperimentalCoroutinesApi::class)
class OperatorPreferencesViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<OperatorPreferencesViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        dispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
    }

    @Test
    fun coldReadFailureNeverPublishesDefaultsAndRecoversOnRetry() = runModelTest {
        val store = ScriptedPreferencesStore()
        store.read = {
            if (store.subscriptions == 1) throw IOException("synthetic read failure")
            emit(customStoredPreferences())
            awaitCancellation()
        }
        val model = model(store)
        val states = mutableListOf<OperatorPreferencesReadState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            model.state.collect { states += it }
        }
        assertEquals(OperatorPreferencesReadState.Loading, model.state.value)

        runCurrent()

        assertEquals(OperatorPreferencesReadState.ReadError(null), model.state.value)
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(OperatorPreferencesReadState.Ready(customPreferences()), model.state.value)
        assertFalse(states.contains(OperatorPreferencesReadState.Ready(OperatorPreferences())))
        assertEquals(2, store.subscriptions)
        assertEquals(0, store.writes)
    }

    @Test
    fun successfulEmptyStoreIsReadyWithDefaults() = runModelTest {
        val store = ScriptedPreferencesStore {
            emit(emptyPreferences())
            awaitCancellation()
        }
        val model = model(store)

        runCurrent()

        assertEquals(OperatorPreferencesReadState.Ready(OperatorPreferences()), model.state.value)
        model.retryRead()
        runCurrent()
        assertEquals(1, store.subscriptions)
    }

    @Test
    fun failedReadRetainsTheLastSuccessfullyReadPreferences() = runModelTest {
        val fail = CompletableDeferred<Unit>()
        val store = ScriptedPreferencesStore()
        store.read = {
            if (store.subscriptions == 1) {
                emit(customStoredPreferences())
                fail.await()
            }
            throw IOException("synthetic read failure")
        }
        val model = model(store)
        runCurrent()
        assertEquals(OperatorPreferencesReadState.Ready(customPreferences()), model.state.value)

        fail.complete(Unit)
        runCurrent()

        assertEquals(OperatorPreferencesReadState.ReadError(customPreferences()), model.state.value)
        assertEquals(0, store.writes)
    }

    @Test
    fun retriesAreBoundedCoalescedAndManualRetryKeepsTheErrorUntilSuccess() = runModelTest {
        val starts = mutableListOf<Long>()
        val store = ScriptedPreferencesStore {
            starts += testScheduler.currentTime
            throw IOException("synthetic read failure")
        }
        val model = model(store)
        runCurrent()
        repeat(3) { model.retryRead() }
        runCurrent()
        assertEquals(listOf(0L), starts)

        advanceTimeBy(999)
        runCurrent()
        assertEquals(listOf(0L), starts)
        advanceTimeBy(1)
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        advanceTimeBy(4_000)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf(0L, 1_000L, 3_000L, 7_000L), starts)

        val ready = CompletableDeferred<Unit>()
        store.read = {
            starts += testScheduler.currentTime
            ready.await()
            emit(customStoredPreferences())
            awaitCancellation()
        }
        repeat(3) { model.retryRead() }
        runCurrent()
        assertEquals(5, starts.size)
        assertEquals(OperatorPreferencesReadState.ReadError(null), model.state.value)
        repeat(3) { model.retryRead() }
        runCurrent()
        assertEquals(5, starts.size)
        ready.complete(Unit)
        runCurrent()

        assertEquals(OperatorPreferencesReadState.Ready(customPreferences()), model.state.value)
        assertEquals(1, store.maximumActiveSubscriptions)
        assertEquals(0, store.writes)
    }

    @Test
    fun successfulReadResetsTheConsecutiveFailureRetryBudget() = runModelTest {
        val failAfterSuccess = CompletableDeferred<Unit>()
        val starts = mutableListOf<Long>()
        val store = ScriptedPreferencesStore()
        store.read = {
            starts += testScheduler.currentTime
            if (store.subscriptions == 3) {
                emit(customStoredPreferences())
                failAfterSuccess.await()
            }
            throw IOException("synthetic read failure")
        }
        val model = model(store)
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(OperatorPreferencesReadState.Ready(customPreferences()), model.state.value)

        failAfterSuccess.complete(Unit)
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        advanceTimeBy(4_000)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(listOf(0L, 1_000L, 3_000L, 4_000L, 6_000L, 10_000L), starts)
        assertEquals(OperatorPreferencesReadState.ReadError(customPreferences()), model.state.value)
    }

    @Test
    fun clearingViewModelCancelsPendingRetryAndNoNewReadStarts() = runModelTest {
        val store = ScriptedPreferencesStore { throw IOException("synthetic read failure") }
        val viewModelStore = ViewModelStore()
        val model = ViewModelProvider(viewModelStore, factory(store))[OperatorPreferencesViewModel::class.java]
        models += model
        runCurrent()
        assertEquals(1, store.subscriptions)

        viewModelStore.clear()
        advanceTimeBy(60_000)
        runCurrent()
        model.retryRead()
        runCurrent()

        assertEquals(1, store.subscriptions)
        assertEquals(OperatorPreferencesReadState.ReadError(null), model.state.value)
    }

    @Test
    fun cancellationDoesNotBecomeAReadFailureOrTriggerRetries() = runModelTest {
        val store = ScriptedPreferencesStore { throw CancellationException("synthetic cancellation") }
        val model = model(store)

        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(OperatorPreferencesReadState.Loading, model.state.value)
        assertEquals(1, store.subscriptions)
    }

    @Test
    fun retainedViewModelKeepsKnownPreferencesButANewViewModelStartsUnknown() = runModelTest {
        val fail = CompletableDeferred<Unit>()
        val store = ScriptedPreferencesStore()
        store.read = {
            if (store.subscriptions == 1) {
                emit(customStoredPreferences())
                fail.await()
            }
            throw IOException("synthetic read failure")
        }
        val retainedStore = ViewModelStore()
        val factory = factory(store)
        val original = ViewModelProvider(retainedStore, factory)[OperatorPreferencesViewModel::class.java]
        models += original
        runCurrent()
        fail.complete(Unit)
        runCurrent()

        val retained = ViewModelProvider(retainedStore, factory)[OperatorPreferencesViewModel::class.java]

        assertSame(original, retained)
        assertSame(original.repository, retained.repository)
        assertEquals(OperatorPreferencesReadState.ReadError(customPreferences()), retained.state.value)
        assertEquals(1, store.subscriptions)
        retainedStore.clear()

        val reopened = model(ScriptedPreferencesStore { throw IOException("synthetic read failure") })
        assertEquals(OperatorPreferencesReadState.Loading, reopened.state.value)
        runCurrent()
        assertEquals(OperatorPreferencesReadState.ReadError(null), reopened.state.value)
    }

    private fun runModelTest(testBody: suspend TestScope.() -> Unit) = runTest(dispatcher) {
        try {
            testBody()
        } finally {
            // These scopes belong to ViewModel, not runTest. Cancel them before
            // runTest drains virtual time; JUnit @After is too late for retries.
            models.forEach { it.viewModelScope.cancel() }
            runCurrent()
        }
    }

    private fun model(store: DataStore<Preferences>): OperatorPreferencesViewModel =
        OperatorPreferencesViewModel(DataStoreOperatorPreferencesRepository(store)).also(models::add)

    private fun factory(store: DataStore<Preferences>) = viewModelFactory {
        initializer { OperatorPreferencesViewModel(DataStoreOperatorPreferencesRepository(store)) }
    }

    private fun customStoredPreferences(): Preferences = preferencesOf(
        intPreferencesKey("operator_iqamah_offset_fajr") to 17,
        intPreferencesKey("operator_dhuhr_fixed_time_minutes") to 795,
    )

    private fun customPreferences(): OperatorPreferences = OperatorPreferences(
        iqamahConfiguration = OperatorIqamahConfiguration(
            fajrOffsetMinutes = 17,
            dhuhrFixedTimeMinutes = 795,
        ),
    )
}

private class ScriptedPreferencesStore(
    var read: suspend FlowCollector<Preferences>.() -> Unit = { awaitCancellation() },
) : DataStore<Preferences> {
    var subscriptions = 0
        private set
    private var activeSubscriptions = 0
    var maximumActiveSubscriptions = 0
        private set
    var writes = 0
        private set

    override val data: Flow<Preferences> = flow {
        subscriptions += 1
        activeSubscriptions += 1
        maximumActiveSubscriptions = maxOf(maximumActiveSubscriptions, activeSubscriptions)
        try {
            read()
        } finally {
            activeSubscriptions -= 1
        }
    }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        writes += 1
        error("read recovery must not write preferences")
    }
}

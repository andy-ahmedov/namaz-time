package ru.namaztime.tv.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import kotlinx.coroutines.Dispatchers

/** Existing UI assertions use deterministic preparation; dedicated A04 tests exercise real dispatch/races. */
internal fun ComposeContentTestRule.setContentWithImmediateSchedulePreparation(content: @Composable () -> Unit) {
    val preparer = DefaultDisplaySchedulePreparer(Dispatchers.Unconfined)
    setContent {
        CompositionLocalProvider(LocalDisplaySchedulePreparer provides preparer, content = content)
    }
}

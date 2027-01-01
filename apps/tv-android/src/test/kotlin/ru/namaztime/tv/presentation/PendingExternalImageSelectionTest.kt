package ru.namaztime.tv.presentation

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import ru.namaztime.tv.repository.OperatorImageSlot

class PendingExternalImageSelectionTest {
    private val id = "123e4567-e89b-12d3-a456-426614174000"
    private val stringsOnly = object : SaverScope {
        override fun canBeSaved(value: Any) = value is String
    }

    @Test
    fun awaitingRequestsRestoreEverySupportedDestinationAndRoute() {
        for (slot in OperatorImageSlot.entries) {
            for (route in ExternalImageSelectionRoute.entries) {
                for (cancelled in listOf(false, true)) {
                    val request = PendingExternalImageSelection(slot, route, id, cancelled = cancelled)

                    val saved = with(PendingExternalImageSelection.Saver) {
                        stringsOnly.save(request)
                    }

                    assertEquals(listOf(id, slot.name, route.name, if (cancelled) "cancelled" else "pending"), saved)
                    val restored = PendingExternalImageSelection.Saver.restore(requireNotNull(saved))
                    assertEquals(request, restored)
                    assertFalse(requireNotNull(restored).resultReceived)
                }
            }
        }
    }

    @Test
    fun alreadyDeliveredResultsAreExcludedFromSavedState() {
        for (slot in OperatorImageSlot.entries) {
            for (route in ExternalImageSelectionRoute.entries) {
                for (cancelled in listOf(false, true)) {
                    val request = PendingExternalImageSelection(slot, route, id, resultReceived = true, cancelled = cancelled)

                    val saved = with(PendingExternalImageSelection.Saver) {
                        stringsOnly.save(request)
                    }

                    assertNull("Delivered $slot/$route must not survive without its in-memory result", saved)
                }
            }
        }
    }

    @Test
    fun incompleteOrExtendedSavedRecordsAreRejected() {
        val records = listOf(
            emptyList(),
            listOf(id),
            listOf(id, "BACKGROUND"),
            listOf(id, "BACKGROUND", "DOCUMENT"),
            listOf(id, "BACKGROUND", "DOCUMENT", "pending", "unexpected"),
        )

        records.forEach { assertNull(PendingExternalImageSelection.Saver.restore(it)) }
    }

    @Test
    fun unknownDestinationOrRouteDoesNotBecomeAnImageRequest() {
        val records = listOf(
            listOf(id, "", "DOCUMENT", "pending"),
            listOf(id, "background", "DOCUMENT", "pending"),
            listOf(id, "UNKNOWN_SLOT", "DOCUMENT", "pending"),
            listOf(id, "BACKGROUND", "", "pending"),
            listOf(id, "BACKGROUND", "document", "pending"),
            listOf(id, "BACKGROUND", "UNKNOWN_ROUTE", "pending"),
        )

        records.forEach { assertNull(PendingExternalImageSelection.Saver.restore(it)) }
    }

    @Test
    fun malformedOrNonCanonicalInteractionIdentityIsRejected() {
        val identities = listOf(
            "",
            "not-a-uuid",
            "1-1-1-1-1",
            id.uppercase(),
            "$id-extra",
            "z".repeat(36),
            "a".repeat(4_096),
        )

        identities.forEach { identity ->
            assertNull(
                PendingExternalImageSelection.Saver.restore(listOf(identity, "BACKGROUND", "DOCUMENT", "pending")),
            )
        }
    }

    @Test
    fun unknownCancellationStateIsRejected() {
        listOf("", "true", "false", "PENDING", "CANCELLED", "unknown").forEach { state ->
            assertNull(PendingExternalImageSelection.Saver.restore(listOf(id, "BACKGROUND", "DOCUMENT", state)))
        }
    }
}

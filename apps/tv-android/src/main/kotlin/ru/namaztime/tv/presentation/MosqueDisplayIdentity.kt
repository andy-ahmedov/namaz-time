package ru.namaztime.tv.presentation

import ru.namaztime.tv.data.snapshot.PilotLocalSnapshotTrust
import ru.namaztime.tv.repository.LocalPrayerSchedule
import ru.namaztime.tv.repository.OperatorMosquePresentationIdentity

internal data class MosqueDisplayIdentity(
    val name: String,
    val locality: String?,
)

internal fun LocalPrayerSchedule.toMosqueDisplayIdentity(
    localIdentity: OperatorMosquePresentationIdentity = OperatorMosquePresentationIdentity(),
): MosqueDisplayIdentity {
    // The pilot venue stays the same when the signed source is a city table.
    // Other Ulyanovsk selections must keep their own presentation identity.
    val fallback = if (mosqueId == SECOND_CATHEDRAL_MOSQUE_ULYANOVSK_ID ||
        snapshotId == PilotLocalSnapshotTrust.CURRENT_ID
    ) {
        MosqueDisplayIdentity(
            name = "Вторая Соборная Мечеть",
            locality = "Ульяновск",
        )
    } else {
        MosqueDisplayIdentity(
            name = mosqueName,
            locality = locality,
        )
    }
    return MosqueDisplayIdentity(
        name = localIdentity.displayName.trim().ifEmpty { fallback.name },
        locality = localIdentity.displayAddress.trim().takeIf(String::isNotEmpty)
            ?: fallback.locality,
    )
}

private const val SECOND_CATHEDRAL_MOSQUE_ULYANOVSK_ID =
    "second-cathedral-mosque-ulyanovsk"

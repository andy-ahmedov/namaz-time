package ru.namaztime.tv.data.local

import androidx.room.withTransaction
import ru.namaztime.tv.data.snapshot.ActivatableSnapshot
import ru.namaztime.tv.data.snapshot.SnapshotActivationGate
import ru.namaztime.tv.data.snapshot.SnapshotAuthenticity
import ru.namaztime.tv.data.snapshot.SnapshotDecoder
import ru.namaztime.tv.data.snapshot.SnapshotPayload
import ru.namaztime.tv.data.snapshot.SourceQualificationValidation
import ru.namaztime.tv.domain.IqamahDateOverrideInput
import ru.namaztime.tv.domain.IqamahRuleInput
import ru.namaztime.tv.domain.JumuahSessionInput
import ru.namaztime.tv.domain.PrayerDayInput
import ru.namaztime.tv.domain.PrayerScheduleInput
import ru.namaztime.tv.domain.PrayerTimeEngine
import java.time.Instant
import java.util.Locale

fun interface BeforeSnapshotActivation {
    suspend fun run(snapshotId: String)
}

sealed interface SnapshotImportResult {
    data class Activated(
        val snapshotId: String,
        val previousSnapshotId: String?,
    ) : SnapshotImportResult

    data class AlreadyActive(val snapshotId: String) : SnapshotImportResult

    data class SelectionChanged(val activeSnapshotId: String?) : SnapshotImportResult
}

class SnapshotImportException(val code: String) : IllegalStateException(code)

class SnapshotReplacementPolicy private constructor(
    private val currentSnapshotId: String,
    private val predecessorSnapshotIds: Set<String>,
    private val snapshotIdPrefix: String,
) {
    fun shouldReadBundledAsset(activeSnapshotId: String): Boolean =
        activeSnapshotId != currentSnapshotId &&
            (activeSnapshotId in predecessorSnapshotIds || activeSnapshotId.startsWith(snapshotIdPrefix))

    internal fun allows(active: SnapshotEntity, incoming: SnapshotPayload): Boolean {
        val activeIsKnownPredecessor = active.snapshotId in predecessorSnapshotIds
        val activeIsSameFamily = active.snapshotId.startsWith(snapshotIdPrefix)
        val incomingGeneratedAt = runCatching { Instant.parse(incoming.generatedAt) }.getOrNull()
            ?: return false
        val activeGeneratedAt = runCatching { Instant.parse(active.generatedAt) }.getOrNull()
            ?: return false
        return incoming.snapshotId == currentSnapshotId &&
            (activeIsKnownPredecessor || activeIsSameFamily) &&
            active.timezoneId == incoming.mosque.timezone &&
            (activeIsKnownPredecessor || active.mosqueId == incoming.mosque.id) &&
            incomingGeneratedAt.isAfter(activeGeneratedAt)
    }

    companion object {
        fun pilotLocal(
            currentSnapshotId: String,
            predecessorSnapshotIds: Set<String>,
            snapshotIdPrefix: String,
        ): SnapshotReplacementPolicy {
            require(currentSnapshotId.isNotBlank()) { "current snapshot ID must not be blank" }
            require(snapshotIdPrefix.isNotBlank()) { "snapshot ID prefix must not be blank" }
            require(predecessorSnapshotIds.none(String::isBlank)) {
                "predecessor snapshot IDs must not be blank"
            }
            return SnapshotReplacementPolicy(
                currentSnapshotId = currentSnapshotId,
                predecessorSnapshotIds = predecessorSnapshotIds.toSet(),
                snapshotIdPrefix = snapshotIdPrefix,
            )
        }
    }
}

class SnapshotImporter(
    private val database: NamazDatabase,
    private val beforeActivation: BeforeSnapshotActivation = BeforeSnapshotActivation {},
    private val timeEngine: PrayerTimeEngine = PrayerTimeEngine(),
) {
    internal suspend fun importAndActivate(snapshot: SnapshotPayload): SnapshotImportResult =
        importAndActivate(SnapshotActivationGate.bundledSynthetic(snapshot))

    suspend fun importAndActivate(input: ActivatableSnapshot): SnapshotImportResult =
        importAndActivate(input, replaceableActiveSnapshotIds = null)

    /** Explicit local selection, bound to the active snapshot observed for the preview. */
    suspend fun activateSelected(
        input: ActivatableSnapshot,
        expectedActiveSnapshotId: String?,
    ): SnapshotImportResult {
        if (input.authenticity != SnapshotAuthenticity.AUTHENTICATED ||
            SnapshotDecoder.decode(input.retainedPayloadJson.encodeToByteArray()).dataClassification != "production"
        ) {
            throw SnapshotImportException("selection_requires_authenticated_production")
        }
        return importAndActivate(
            input,
            replaceableActiveSnapshotIds = null,
            expectedSelection = ExpectedSelection(expectedActiveSnapshotId),
        )
    }

    // A wrapper distinguishes “expect no active snapshot” from an unconditional sync import.
    private data class ExpectedSelection(val activeSnapshotId: String?)

    suspend fun replaceAndActivate(
        input: ActivatableSnapshot,
        replaceableActiveSnapshotIds: Set<String>,
    ): SnapshotImportResult {
        require(replaceableActiveSnapshotIds.isNotEmpty()) {
            "replaceable active snapshot IDs must not be empty"
        }
        return importAndActivate(input, replaceableActiveSnapshotIds, replacementPolicy = null)
    }

    suspend fun replaceAndActivate(
        input: ActivatableSnapshot,
        replacementPolicy: SnapshotReplacementPolicy,
    ): SnapshotImportResult {
        return importAndActivate(input, replaceableActiveSnapshotIds = null, replacementPolicy)
    }

    private suspend fun importAndActivate(
        input: ActivatableSnapshot,
        replaceableActiveSnapshotIds: Set<String>?,
        replacementPolicy: SnapshotReplacementPolicy? = null,
        expectedSelection: ExpectedSelection? = null,
    ): SnapshotImportResult {
        // Materialize the immutable bytes admitted by the activation gate. The
        // public payload may contain caller-mutable lists after authentication.
        val snapshot = SnapshotDecoder.decode(input.retainedPayloadJson.encodeToByteArray())
        val materialization = snapshot.toMaterialization()
        if (snapshot.schemaVersion == "2.0" || snapshot.source.qualification != null) {
            SourceQualificationValidation.validate(snapshot)
        }
        timeEngine.validate(snapshot.toTimeEngineInput())?.let { code ->
            throw SnapshotImportException("time_engine_${code.lowercase(Locale.ROOT)}")
        }
        return database.withTransaction {
            val dao = database.snapshotDao()
            val selection = dao.getSelection()
            val stalePreviousSnapshotId = selection?.previousSnapshotId
                ?.takeIf { it != snapshot.snapshotId }
            val activeSnapshotId = selection?.activeSnapshotId
            if (expectedSelection != null && activeSnapshotId != expectedSelection.activeSnapshotId) {
                return@withTransaction SnapshotImportResult.SelectionChanged(activeSnapshotId)
            }
            if (activeSnapshotId == snapshot.snapshotId && dao.snapshotExists(snapshot.snapshotId)) {
                if (dao.getSnapshot(snapshot.snapshotId)?.canonicalSha256 != snapshot.integrity.canonicalSha256) {
                    throw SnapshotImportException("snapshot_id_conflict")
                }
                val existing = dao.getMaterialization(snapshot.snapshotId)
                if (existing == null || !existing.matchesPayload(snapshot)) {
                    throw SnapshotImportException("snapshot_content_conflict")
                }
                if (existing.isLegacyWithoutDocument()) {
                    dao.retainPayload(snapshot.snapshotId, input.retainedPayloadJson)
                } else {
                    try {
                        existing.checkedRetainedPayload()
                    } catch (_: IllegalArgumentException) {
                        throw SnapshotImportException("snapshot_content_conflict")
                    }
                }
                return@withTransaction SnapshotImportResult.AlreadyActive(snapshot.snapshotId)
            }
            val replacedSnapshotId = when {
                replacementPolicy != null -> {
                    val active = activeSnapshotId?.let { dao.getSnapshot(it) }
                    if (active == null || !replacementPolicy.allows(active, snapshot)) {
                        throw SnapshotImportException("replacement_not_allowed")
                    }
                    activeSnapshotId
                }
                replaceableActiveSnapshotIds != null -> {
                    val replaceableIds = replaceableActiveSnapshotIds
                if (activeSnapshotId !in replaceableIds) {
                    return@withTransaction SnapshotImportResult.SelectionChanged(activeSnapshotId)
                }
                activeSnapshotId
                }
                else -> null
            }
            if (dao.snapshotExists(snapshot.snapshotId)) {
                val isRollback = selection?.previousSnapshotId == snapshot.snapshotId &&
                    selection.activeSnapshotId != null
                val isAuthenticatedOrphan = input.authenticity == SnapshotAuthenticity.AUTHENTICATED &&
                    selection?.activeSnapshotId != snapshot.snapshotId &&
                    selection?.previousSnapshotId != snapshot.snapshotId &&
                    dao.getSnapshot(snapshot.snapshotId)?.canonicalSha256 == snapshot.integrity.canonicalSha256
                if (!isRollback && !isAuthenticatedOrphan) {
                    throw SnapshotImportException("snapshot_id_conflict")
                }
                // Re-import admitted bytes rather than trusting an old local copy.
                // A guard-rejected, unselected row can be recovered only from
                // authenticated bytes bearing its original ID and canonical hash.
                // The temporary pointer change and cascade delete are invisible until commit;
                // interruption rolls the whole operation back to the current active snapshot.
                if (isRollback) {
                    dao.setSelection(
                        SnapshotSelectionEntity(
                            activeSnapshotId = selection?.activeSnapshotId,
                            previousSnapshotId = null,
                        ),
                    )
                }
                dao.deleteSnapshot(snapshot.snapshotId)
            }

            dao.insertSnapshot(materialization.snapshot)
            dao.insertPrayerDays(materialization.prayerDays)
            if (materialization.iqamahRules.isNotEmpty()) dao.insertIqamahRules(materialization.iqamahRules)
            if (materialization.iqamahOverrides.isNotEmpty()) dao.insertIqamahOverrides(materialization.iqamahOverrides)
            if (materialization.jumuahSessions.isNotEmpty()) dao.insertJumuahSessions(materialization.jumuahSessions)
            if (materialization.campaigns.isNotEmpty()) dao.insertCampaigns(materialization.campaigns)
            materialization.themes.singleOrNull()?.let { dao.insertTheme(it) }
            dao.retainPayload(snapshot.snapshotId, input.retainedPayloadJson)

            beforeActivation.run(snapshot.snapshotId)
            val previous = if (replaceableActiveSnapshotIds == null && replacementPolicy == null) {
                selection?.activeSnapshotId
            } else {
                null
            }
            dao.setSelection(
                SnapshotSelectionEntity(
                    activeSnapshotId = snapshot.snapshotId,
                    previousSnapshotId = previous,
                ),
            )
            replacedSnapshotId?.let { dao.deleteSnapshot(it) }
            stalePreviousSnapshotId?.let { dao.deleteSnapshot(it) }
            SnapshotImportResult.Activated(snapshot.snapshotId, previous)
        }
    }
}

internal fun SnapshotPayload.toTimeEngineInput() = PrayerScheduleInput(
    timezoneId = mosque.timezone,
    days = prayerDays.map { day ->
        PrayerDayInput(
            localDate = day.date,
            fajr = day.fajr,
            sunrise = day.sunrise,
            dhuhr = day.dhuhr,
            asr = day.asr,
            maghrib = day.maghrib,
            isha = day.isha,
        )
    },
    iqamahRules = iqamahRules.map { rule ->
        IqamahRuleInput(
            id = rule.id,
            prayer = rule.prayer,
            validFrom = rule.validFrom,
            validTo = rule.validTo,
            weekdaysMask = rule.weekdays.fold(0) { mask, day -> mask or (1 shl (day - 1)) },
            priority = rule.priority,
            mode = rule.value.mode,
            fixedTime = rule.value.fixedTime,
            offsetMinutes = rule.value.offsetMinutes,
        )
    },
    iqamahDateOverrides = iqamahDateOverrides.map { override ->
        IqamahDateOverrideInput(
            localDate = override.date,
            prayer = override.prayer,
            mode = override.value.mode,
            fixedTime = override.value.fixedTime,
            offsetMinutes = override.value.offsetMinutes,
        )
    },
    jumuahSessions = jumuahSessions.map { session ->
        JumuahSessionInput(
            id = session.id,
            label = session.label,
            khutbahTime = session.khutbahTime,
            salahTime = session.salahTime,
            validFrom = session.validFrom,
            validTo = session.validTo,
        )
    },
)

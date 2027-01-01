package ru.namaztime.tv.data.local

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.namaztime.tv.data.snapshot.ActivatableSnapshot
import ru.namaztime.tv.data.snapshot.MAX_SNAPSHOT_BYTES
import ru.namaztime.tv.data.snapshot.PILOT_LOCAL_SNAPSHOT_ASSET
import ru.namaztime.tv.data.snapshot.PilotLocalSnapshotTrust
import ru.namaztime.tv.data.snapshot.QualifiedSnapshotSigner
import ru.namaztime.tv.data.snapshot.SnapshotActivationGate
import ru.namaztime.tv.data.snapshot.SnapshotAuthenticityException
import ru.namaztime.tv.data.snapshot.SnapshotPrayerDay
import ru.namaztime.tv.data.snapshot.changeDay
import ru.namaztime.tv.data.snapshot.fixtureCanonical
import ru.namaztime.tv.data.snapshot.fixtureHash
import ru.namaztime.tv.data.snapshot.mutateObject
import ru.namaztime.tv.data.snapshot.syntheticSnapshotBytes
import ru.namaztime.tv.repository.CorruptLocalSnapshotException
import ru.namaztime.tv.repository.RoomPrayerScheduleRepository

/** Independently signed, entirely synthetic mutations exercise the persisted trust boundary. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class PersistedSnapshotIntegrityTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseNames = mutableListOf<String>()
    private val databases = mutableListOf<NamazDatabase>()

    @After
    fun closeDatabases() {
        databases.forEach { it.close() }
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun actualSignedPilotSurvivesDiskReopenWithOriginalDocumentBytesAndBoundedChunks() = runTest {
        val original = context.assets.open(PILOT_LOCAL_SNAPSHOT_ASSET).use { it.readBytes() }
        val verifier = PilotLocalSnapshotTrust.verifier(context)
        val input = SnapshotActivationGate.authenticated(original, verifier)
        val name = "persisted-pilot-${UUID.randomUUID()}.db".also(databaseNames::add)
        val first = open(name)
        SnapshotImporter(first).importAndActivate(input)
        val metadata = first.snapshotDao().getSnapshot(input.payload.snapshotId)
        val days = first.snapshotDao().getPrayerDays(input.payload.snapshotId)
        assertArrayEquals(original, retainedBytes(first, input.payload.snapshotId))
        val chunks = chunks(first, input.payload.snapshotId)
        assertTrue("the real annual pilot spans multiple bounded cursor rows", chunks.size > 1)
        assertEquals(chunks.indices.toList(), chunks.map { it.first })
        assertTrue(chunks.all { it.second.length in 1..32_768 })
        first.close()

        val reopened = open(name)
        assertEquals(
            SnapshotSelectionResolution.Active(input.payload.snapshotId),
            SnapshotSelectionGuard(reopened, verifier.selectionTrust()).resolve(),
        )
        assertEquals(metadata, reopened.snapshotDao().getSnapshot(input.payload.snapshotId))
        assertEquals(days, reopened.snapshotDao().getPrayerDays(input.payload.snapshotId))
        assertArrayEquals(original, retainedBytes(reopened, input.payload.snapshotId))
        val schedule = RoomPrayerScheduleRepository(reopened.snapshotDao(), verifier.selectionTrust())
            .observeActiveSchedule().first()
        assertEquals(input.payload.snapshotId, schedule?.snapshotId)
        assertEquals(input.payload.prayerDays.map { it.fajr }, schedule?.days?.map { it.fajr })
    }

    @Test
    fun maximumFiveMiBAuthenticatedDocumentSurvivesSqliteReopenWithoutCursorWindowOverflow() = runTest {
        val pilot = context.assets.open(PILOT_LOCAL_SNAPSHOT_ASSET).use { it.readBytes() }
        val verifier = PilotLocalSnapshotTrust.verifier(context)
        // JSON whitespace changes the transport size without changing the signed
        // canonical payload; this remains the authentic, unchanged pilot schedule.
        val original = ByteArray(MAX_SNAPSHOT_BYTES) { ' '.code.toByte() }
        pilot.copyInto(original)
        val input = SnapshotActivationGate.authenticated(original, verifier)
        val name = "persisted-maximum-${UUID.randomUUID()}.db".also(databaseNames::add)
        val first = open(name)
        SnapshotImporter(first).importAndActivate(input)
        first.close()

        val reopened = open(name)
        assertEquals(SnapshotSelectionResolution.Active(input.payload.snapshotId), SnapshotSelectionGuard(reopened, verifier.selectionTrust()).resolve())
        assertArrayEquals(original, retainedBytes(reopened, input.payload.snapshotId))
        val retained = chunks(reopened, input.payload.snapshotId)
        assertTrue("the fixture must exceed a single ordinary cursor window", retained.size > 64)
        assertEquals(retained.indices.toList(), retained.map { it.first })
        assertTrue(retained.all { it.second.length in 1..32_768 })
        val schedule = RoomPrayerScheduleRepository(reopened.snapshotDao(), verifier.selectionTrust()).observeActiveSchedule().first()
        assertEquals(input.payload.snapshotId, schedule?.snapshotId)

        val tooLarge = original.copyOf(MAX_SNAPSHOT_BYTES + 1).also { it[it.lastIndex] = ' '.code.toByte() }
        val rejected = runCatching { SnapshotActivationGate.authenticated(tooLarge, verifier) }.exceptionOrNull()
        assertEquals("snapshot_too_large", (rejected as? SnapshotAuthenticityException)?.code)
        assertEquals(input.payload.snapshotId, reopened.snapshotDao().getSelection()?.activeSnapshotId)
        assertArrayEquals(original, retainedBytes(reopened, input.payload.snapshotId))
    }

    @Test
    fun signedNegativeZeroOpacityRemainsUsableAfterSqliteNormalizesItsNumericValue() = runTest {
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val bytes = signer.sign(legacyDocument().mutateObject("theme") {
            put("overlay_opacity", JsonPrimitive(-0.0))
        })
        assertTrue(bytes.decodeToString().contains("\"overlay_opacity\":-0.0"))
        val input = SnapshotActivationGate.authenticated(bytes, verifier)
        val name = "persisted-negative-zero-${UUID.randomUUID()}.db".also(databaseNames::add)
        val first = open(name)
        SnapshotImporter(first).importAndActivate(input)
        first.close()

        val reopened = open(name)
        assertEquals(0.0, requireNotNull(reopened.snapshotDao().getTheme(input.payload.snapshotId)).overlayOpacity, 0.0)
        assertEquals(SnapshotSelectionResolution.Active(input.payload.snapshotId), SnapshotSelectionGuard(reopened, verifier.selectionTrust()).resolve())
        assertArrayEquals(bytes, retainedBytes(reopened, input.payload.snapshotId))
        assertEquals(input.payload, verifier.verifyAndDecode(retainedBytes(reopened, input.payload.snapshotId)).payload)
        val schedule = RoomPrayerScheduleRepository(reopened.snapshotDao(), verifier.selectionTrust()).observeActiveSchedule().first()
        assertEquals(input.payload.snapshotId, schedule?.snapshotId)
    }

    @Test
    fun everyMaterializedTableRejectsValidlyShapedChangesDespiteUnchangedIntegrityMetadata() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val input = authenticated(signer)
        val id = input.payload.snapshotId
        SnapshotImporter(db).importAndActivate(input)
        val originalHash = db.snapshotDao().getSnapshot(id)?.canonicalSha256
        assertEquals(SnapshotSelectionResolution.Active(id), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())

        materializedMutations().forEach { mutation ->
            val original = readCell(db, id, mutation)
            assertNotEquals("mutation must change ${mutation.table}.${mutation.column}", original.value, mutation.value)
            updateCell(db, mutation, original.rowId, mutation.value)
            try {
                assertEquals(
                    "must reject ${mutation.table}.${mutation.column}",
                    SnapshotSelectionResolution.Corrupt,
                    SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve(),
                )
                assertEquals(null, db.snapshotDao().getSelection()?.activeSnapshotId)
                if (mutation.column != "canonicalSha256") {
                    assertEquals(originalHash, db.snapshotDao().getSnapshot(id)?.canonicalSha256)
                }
            } finally {
                updateCell(db, mutation, original.rowId, original.value)
                db.snapshotDao().setSelection(SnapshotSelectionEntity(activeSnapshotId = id, previousSnapshotId = null))
            }
        }
        assertEquals(SnapshotSelectionResolution.Active(id), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
    }

    @Test
    fun validMinuteCorruptionRecoversOnlyTheVerifiedPreviousSnapshot() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val previous = authenticated(signer, "synthetic-integrity-previous")
        val active = authenticated(signer, "synthetic-integrity-current")
        val importer = SnapshotImporter(db)
        importer.importAndActivate(previous)
        importer.importAndActivate(active)
        val previousBytes = retainedBytes(db, previous.payload.snapshotId)
        val previousRows = db.snapshotDao().getPrayerDays(previous.payload.snapshotId)
        changeFajr(db, active.payload.snapshotId)

        assertEquals(
            SnapshotSelectionResolution.Recovered(previous.payload.snapshotId),
            SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve(),
        )
        assertEquals(previousRows, db.snapshotDao().getPrayerDays(previous.payload.snapshotId))
        assertArrayEquals(previousBytes, retainedBytes(db, previous.payload.snapshotId))
        assertEquals(null, db.snapshotDao().getSelection()?.previousSnapshotId)
        changeFajr(db, previous.payload.snapshotId)
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
    }

    @Test
    fun retainedDocumentTamperingMissingReorderedAndTruncatedChunksCannotUseLegacyRecovery() = runTest {
        val db = memory()
        val bytes = context.assets.open(PILOT_LOCAL_SNAPSHOT_ASSET).use { it.readBytes() }
        val verifier = PilotLocalSnapshotTrust.verifier(context)
        val input = SnapshotActivationGate.authenticated(bytes, verifier)
        val id = input.payload.snapshotId
        SnapshotImporter(db).importAndActivate(input)
        val original = chunks(db, id)
        assertTrue(original.size > 1)
        val variants = linkedMapOf(
            "missing first" to original.drop(1),
            "missing last" to original.dropLast(1),
            "all missing" to emptyList(),
            "reordered content" to original.mapIndexed { index, pair ->
                pair.first to original[original.lastIndex - index].second
            },
            "truncated last" to original.mapIndexed { index, pair ->
                pair.first to if (index == original.lastIndex) pair.second.trimEnd().dropLast(1) else pair.second
            },
            "noncontiguous index" to original.map { (index, text) -> index + 1 to text },
            "invalid document" to original.mapIndexed { index, pair ->
                pair.first to if (index == 0) "!" + pair.second.drop(1) else pair.second
            },
        )
        variants.forEach { (description, replacement) ->
            replaceChunks(db, id, replacement)
            assertEquals(description, SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
            replaceChunks(db, id, original)
            db.snapshotDao().setSelection(SnapshotSelectionEntity(activeSnapshotId = id, previousSnapshotId = null))
        }
        assertEquals(SnapshotSelectionResolution.Active(id), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
        assertArrayEquals(bytes, retainedBytes(db, id))
    }

    @Test
    fun matchingChangedRowsDocumentAndHashStillFailTheOriginalSignature() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val signedBytes = signer.sign(legacyDocument())
        val input = SnapshotActivationGate.authenticated(signedBytes, verifier)
        val id = input.payload.snapshotId
        SnapshotImporter(db).importAndActivate(input)
        val changedDocument = Json.parseToJsonElement(signedBytes.decodeToString()).jsonObject
            .changeDay(0) { put("fajr", JsonPrimitive("03:13")) }
        val changedHash = fixtureHash(fixtureCanonical(JsonObject(changedDocument - "integrity")))
        val unchangedSignature = changedDocument.mutateObject("integrity") {
            put("canonical_sha256", JsonPrimitive(changedHash))
        }.toString()
        replaceChunks(db, id, unchangedSignature.chunked(32_768).mapIndexed { index, text -> index to text })
        db.openHelper.writableDatabase.execSQL("UPDATE snapshots SET canonicalSha256=? WHERE snapshotId=?", arrayOf(changedHash, id))
        changeFajr(db, id)

        val projectionFailure = runCatching {
            RoomPrayerScheduleRepository(db.snapshotDao(), verifier.selectionTrust()).observeActiveSchedule().first()
        }.exceptionOrNull()
        assertTrue(projectionFailure.toString(), projectionFailure is CorruptLocalSnapshotException)
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
    }

    @Test
    fun alreadyActiveImportCannotBlessOrIgnoreChangedMaterializedRows() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val input = authenticated(signer)
        val importer = SnapshotImporter(db)
        importer.importAndActivate(input)
        val original = retainedBytes(db, input.payload.snapshotId)
        changeFajr(db, input.payload.snapshotId)

        val failure = runCatching { importer.importAndActivate(input) }.exceptionOrNull()
        assertTrue("idempotency must check materialized rows", failure is SnapshotImportException)
        assertEquals("03:13", db.snapshotDao().getPrayerDays(input.payload.snapshotId).first().fajr)
        assertArrayEquals(original, retainedBytes(db, input.payload.snapshotId))
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
    }

    @Test
    fun rollbackOfFailedImportRemovesDocumentManifestAndChunksAlongWithRows() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val previous = authenticated(signer, "synthetic-integrity-preserved")
        SnapshotImporter(db).importAndActivate(previous)
        val previousBytes = retainedBytes(db, previous.payload.snapshotId)
        val incoming = authenticated(signer, "synthetic-integrity-interrupted")
        val failure = runCatching {
            SnapshotImporter(db, beforeActivation = BeforeSnapshotActivation {
                assertTrue(chunks(db, incoming.payload.snapshotId).isNotEmpty())
                error("controlled activation interruption")
            }).importAndActivate(incoming)
        }.exceptionOrNull()

        assertEquals("controlled activation interruption", failure?.message)
        assertFalse(db.snapshotDao().snapshotExists(incoming.payload.snapshotId))
        assertTrue(chunks(db, incoming.payload.snapshotId).isEmpty())
        assertEquals(0, count(db, "snapshot_document_manifests", incoming.payload.snapshotId))
        assertArrayEquals(previousBytes, retainedBytes(db, previous.payload.snapshotId))
        assertEquals(previous.payload.snapshotId, db.snapshotDao().getSelection()?.activeSnapshotId)
    }

    @Test
    fun runningRepositoryRejectsLiveChildTamperBeforeEmittingChangedPrayerTimes() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val input = authenticated(signer)
        SnapshotImporter(db).importAndActivate(input)
        val firstEmission = CompletableDeferred<Unit>()
        val emittedFajr = mutableListOf<String>()
        val observation = async(Dispatchers.IO) {
            runCatching {
                RoomPrayerScheduleRepository(db.snapshotDao(), verifier.selectionTrust())
                    .observeActiveSchedule().collect { schedule ->
                        requireNotNull(schedule)
                        emittedFajr += schedule.days.first().fajr
                        firstEmission.complete(Unit)
                    }
            }.exceptionOrNull()
        }
        withContext(Dispatchers.IO) {
            withTimeout(10_000) { firstEmission.await() }
            changeFajr(db, input.payload.snapshotId)
            db.invalidationTracker.refreshVersionsAsync()
            assertTrue(withTimeout(10_000) { observation.await() } is CorruptLocalSnapshotException)
        }
        assertEquals(listOf("03:12"), emittedFajr)
    }

    @Test
    fun productionSelectionWithoutTrustedKeyMaterialAndRevokedKeysFailClosed() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val input = authenticated(signer)
        val id = input.payload.snapshotId
        SnapshotImporter(db).importAndActivate(input)
        val missingTrustError = runCatching {
            RoomPrayerScheduleRepository(db.snapshotDao()).observeActiveSchedule().first()
        }.exceptionOrNull()
        assertEquals("invalid_snapshot_content", (missingTrustError as? CorruptLocalSnapshotException)?.code)
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db).resolve())
        db.snapshotDao().setSelection(SnapshotSelectionEntity(activeSnapshotId = id, previousSnapshotId = null))
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, signer.verifier("revoked").selectionTrust()).resolve())
    }

    @Test
    fun collectionOnMainThreadAuthenticatesAndMapsAllPersistedRowsOnWorkerThread() {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val input = authenticated(signer)
        val materialization = runBlocking {
            SnapshotImporter(db).importAndActivate(input)
            requireNotNull(db.snapshotDao().getMaterialization(input.payload.snapshotId))
        }
        val readThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val observedDays = object : AbstractList<PrayerDayEntity>() {
            override val size: Int get() = materialization.prayerDays.size
            override fun get(index: Int): PrayerDayEntity {
                readThreads += Thread.currentThread()
                return materialization.prayerDays[index]
            }
        }
        val tracedDao = object : SnapshotDao by db.snapshotDao() {
            override fun observeActiveMaterialization() = flowOf(materialization.copy(prayerDays = observedDays))
        }
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        val mainThread = Thread.currentThread()

        val schedule = runBlocking {
            RoomPrayerScheduleRepository(tracedDao, verifier.selectionTrust()).observeActiveSchedule().first()
        }

        assertEquals(input.payload.snapshotId, schedule?.snapshotId)
        assertTrue("validation and mapping must actually visit the local rows", readThreads.isNotEmpty())
        assertTrue("local row reads must execute off the UI thread", readThreads.all { it !== mainThread })
    }

    @Test
    fun explicitLegacyPilotCanRecoverOnlyByRevalidatingItsOriginalSignature() = runTest {
        val db = memory()
        val original = context.assets.open(PILOT_LOCAL_SNAPSHOT_ASSET).use { it.readBytes() }
        val verifier = PilotLocalSnapshotTrust.verifier(context)
        val input = SnapshotActivationGate.authenticated(original, verifier)
        val id = input.payload.snapshotId
        SnapshotImporter(db).importAndActivate(input)
        val metadata = db.snapshotDao().getSnapshot(id)
        val days = db.snapshotDao().getPrayerDays(id)
        markLegacy(db, id)

        assertEquals(SnapshotSelectionResolution.Active(id), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
        assertTrue(chunks(db, id).isNotEmpty())
        assertEquals(metadata, db.snapshotDao().getSnapshot(id))
        assertEquals(days, db.snapshotDao().getPrayerDays(id))
        assertEquals(input.payload, verifier.verifyAndDecode(retainedBytes(db, id)).payload)

        markLegacy(db, id)
        db.openHelper.writableDatabase.execSQL(
            "UPDATE prayer_days SET fajr=CASE WHEN fajr='03:13' THEN '03:14' ELSE '03:13' END WHERE snapshotId=? AND localDate=?",
            arrayOf(id, days.first().localDate),
        )
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
        assertTrue("legacy mutation must not be turned into trusted retained bytes", chunks(db, id).isEmpty())
    }

    @Test
    fun legacySyntheticRowsCannotCreateTheirOwnIntegrityBaseline() = runTest {
        val db = memory()
        val input = SnapshotActivationGate.bundledSynthetic(syntheticSnapshotBytes())
        SnapshotImporter(db).importAndActivate(input)
        markLegacy(db, input.payload.snapshotId)
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db).resolve())
        assertTrue(chunks(db, input.payload.snapshotId).isEmpty())
    }

    @Test
    fun syntheticRetainedRowsRemainConsistentWithoutClaimingCryptographicAuthenticity() = runTest {
        val db = memory()
        val input = SnapshotActivationGate.bundledSynthetic(syntheticSnapshotBytes())
        SnapshotImporter(db).importAndActivate(input)
        assertEquals(SnapshotSelectionResolution.Active(input.payload.snapshotId), SnapshotSelectionGuard(db).resolve())
        changeFajr(db, input.payload.snapshotId)
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db).resolve())
    }

    @Test
    fun authenticatedGateOwnsRetainedBytesEvenWhenCallerMutatesItsInputBuffer() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val source = signer.sign(legacyDocument())
        val original = source.copyOf()
        val input = SnapshotActivationGate.authenticated(source, verifier)
        source.fill(0)
        SnapshotImporter(db).importAndActivate(input)
        assertArrayEquals(original, retainedBytes(db, input.payload.snapshotId))
        assertEquals(SnapshotSelectionResolution.Active(input.payload.snapshotId), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
    }

    @Test
    fun importerUsesAuthenticatedBytesWhenCallerMutatesDecodedPayloadCollections() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val original = signer.sign(legacyDocument())
        val input = SnapshotActivationGate.authenticated(original, verifier)
        val exposedDays = input.payload.prayerDays as MutableList<SnapshotPrayerDay>
        exposedDays[0] = exposedDays[0].copy(fajr = "03:13")
        assertEquals("03:13", input.payload.prayerDays.first().fajr)

        SnapshotImporter(db).importAndActivate(input)

        assertEquals("03:12", db.snapshotDao().getPrayerDays(input.payload.snapshotId).first().fajr)
        assertArrayEquals(original, retainedBytes(db, input.payload.snapshotId))
        assertEquals(SnapshotSelectionResolution.Active(input.payload.snapshotId), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
    }

    @Test
    fun supplementaryUnicodeAtChunkBoundaryRoundTripsThroughSqliteWithoutByteChanges() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val document = legacyDocument().mutateObject("mosque") {
            put("name", JsonPrimitive("Synthetic \uD83D\uDD4C fixture"))
        }
        val signed = signer.sign(document).decodeToString()
        val emojiStart = signed.indexOf("\uD83D\uDD4C")
        assertTrue(emojiStart in 0 until 32_767)
        val original = (" ".repeat(32_767 - emojiStart) + signed).encodeToByteArray()
        val input = SnapshotActivationGate.authenticated(original, verifier)
        SnapshotImporter(db).importAndActivate(input)

        val stored = chunks(db, input.payload.snapshotId)
        assertEquals(32_767, stored.first().second.length)
        assertTrue(stored.none { it.second.last().isHighSurrogate() || it.second.first().isLowSurrogate() })
        assertArrayEquals(original, retainedBytes(db, input.payload.snapshotId))
        assertEquals(SnapshotSelectionResolution.Active(input.payload.snapshotId), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
    }

    @Test
    fun missingOrInvalidDocumentManifestCannotPretendToBeALegacySnapshot() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val input = authenticated(signer)
        val id = input.payload.snapshotId
        SnapshotImporter(db).importAndActivate(input)
        val originalChunks = chunks(db, id)
        listOf(-1, 0, originalChunks.size + 1, 1_000_000).forEach { count ->
            db.openHelper.writableDatabase.execSQL(
                "UPDATE snapshot_document_manifests SET chunkCount=? WHERE snapshotId=?", arrayOf<Any>(count, id),
            )
            assertEquals("invalid manifest count $count", SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
            db.snapshotDao().setSelection(SnapshotSelectionEntity(activeSnapshotId = id, previousSnapshotId = null))
        }
        db.openHelper.writableDatabase.execSQL("DELETE FROM snapshot_document_manifests WHERE snapshotId=?", arrayOf(id))
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
        replaceChunks(db, id, emptyList())
        db.snapshotDao().setSelection(SnapshotSelectionEntity(activeSnapshotId = id, previousSnapshotId = null))
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
        assertTrue(chunks(db, id).isEmpty())
    }

    @Test
    fun unsupportedLegacyEncodingRequiresOriginalAuthenticatedBytesAndCannotBlessChangedHash() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val originalDocument = legacyDocument()
        val document = JsonObject(originalDocument + ("iqamah_rules" to JsonArray(
            originalDocument.getValue("iqamah_rules").jsonArray.reversed(),
        )))
        // Signed array order is lost by the old materialization, so its original
        // signature cannot validate the single conventional reconstruction candidate.
        val input = SnapshotActivationGate.authenticated(signer.sign(document), verifier)
        val id = input.payload.snapshotId
        SnapshotImporter(db).importAndActivate(input)
        markLegacy(db, id)
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
        assertTrue(db.snapshotDao().snapshotExists(id))
        assertEquals(null, db.snapshotDao().getSelection()?.activeSnapshotId)
        val changed = SnapshotActivationGate.authenticated(
            signer.sign(document.changeDay(0) { put("fajr", JsonPrimitive("03:13")) }), verifier,
        )
        val conflict = runCatching { SnapshotImporter(db).importAndActivate(changed) }.exceptionOrNull()
        assertEquals("snapshot_id_conflict", (conflict as? SnapshotImportException)?.code)
        assertTrue(chunks(db, id).isEmpty())

        assertEquals(SnapshotImportResult.Activated(id, null), SnapshotImporter(db).importAndActivate(input))
        assertEquals(SnapshotSelectionResolution.Active(id), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
        assertArrayEquals(input.retainedPayloadJson.encodeToByteArray(), retainedBytes(db, id))
    }

    @Test
    fun orphanRepairTransactionFailurePreservesOriginalRowsAndUnselectedState() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val input = authenticated(signer)
        val id = input.payload.snapshotId
        SnapshotImporter(db).importAndActivate(input)
        changeFajr(db, id)
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
        val originalRows = db.snapshotDao().getPrayerDays(id)
        val originalBytes = retainedBytes(db, id)

        val error = runCatching {
            SnapshotImporter(db, beforeActivation = BeforeSnapshotActivation { error("controlled repair interruption") })
                .importAndActivate(input)
        }.exceptionOrNull()
        assertEquals("controlled repair interruption", error?.message)
        assertEquals(originalRows, db.snapshotDao().getPrayerDays(id))
        assertArrayEquals(originalBytes, retainedBytes(db, id))
        assertEquals(null, db.snapshotDao().getSelection()?.activeSnapshotId)
        assertEquals(SnapshotImportResult.Activated(id, null), SnapshotImporter(db).importAndActivate(input))
        assertEquals("03:12", db.snapshotDao().getPrayerDays(id).first().fajr)
    }

    @Test
    fun collectorBeforeLegacyGuardWaitsForVerifiedBackfillWithoutTerminating() = runTest {
        val db = memory()
        val verifier = PilotLocalSnapshotTrust.verifier(context)
        val input = SnapshotActivationGate.authenticated(
            context.assets.open(PILOT_LOCAL_SNAPSHOT_ASSET).use { it.readBytes() }, verifier,
        )
        SnapshotImporter(db).importAndActivate(input)
        markLegacy(db, input.payload.snapshotId)
        val emissions = Channel<Result<String?>>(Channel.UNLIMITED)
        val observation = async(Dispatchers.IO) {
            runCatching {
                RoomPrayerScheduleRepository(db.snapshotDao(), verifier.selectionTrust()).observeActiveSchedule().collect {
                    emissions.send(Result.success(it?.snapshotId))
                }
            }.onFailure { emissions.send(Result.failure(it)) }
        }
        try {
            withContext(Dispatchers.IO) {
                assertEquals(null, withTimeout(10_000) { emissions.receive() }.getOrThrow())
                assertEquals(SnapshotSelectionResolution.Active(input.payload.snapshotId), SnapshotSelectionGuard(db, verifier.selectionTrust()).resolve())
                val id = withTimeout(10_000) {
                    var value: String? = null
                    while (value == null) value = emissions.receive().getOrThrow()
                    value
                }
                assertEquals(input.payload.snapshotId, id)
            }
        } finally {
            observation.cancel()
            observation.join()
            emissions.close()
        }
    }

    @Test
    fun atomicMultiTableUpdateEmitsOnlyCompleteAuthenticatedMaterializations() = runTest {
        val db = memory()
        val signer = QualifiedSnapshotSigner()
        val verifier = signer.verifier()
        val document = legacyDocument()
        val input = SnapshotActivationGate.authenticated(signer.sign(document), verifier)
        SnapshotImporter(db).importAndActivate(input)
        val changedDocument = document.changeDay(0) { put("fajr", JsonPrimitive("03:13")) }
            .mutateObject("theme") { put("overlay_opacity", JsonPrimitive(0.59)) }
        val rules = changedDocument.getValue("iqamah_rules").jsonArray.toMutableList()
        rules[0] = rules[0].jsonObject.mutateObject("value") { put("offset_minutes", JsonPrimitive(26)) }
        val sessions = changedDocument.getValue("jumuah_sessions").jsonArray.toMutableList()
        sessions[0] = JsonObject(sessions[0].jsonObject + ("label" to JsonPrimitive("Changed session")))
        val campaigns = changedDocument.getValue("campaigns").jsonArray.toMutableList()
        campaigns[0] = JsonObject(campaigns[0].jsonObject + ("title" to JsonPrimitive("Changed campaign")))
        val changedBytes = signer.sign(JsonObject(changedDocument + mapOf(
            "iqamah_rules" to JsonArray(rules), "jumuah_sessions" to JsonArray(sessions), "campaigns" to JsonArray(campaigns),
        )))
        val changed = SnapshotActivationGate.authenticated(changedBytes, verifier)
        val emissions = Channel<Result<List<String>>>(Channel.UNLIMITED)
        val observation = async(Dispatchers.IO) {
            runCatching {
                RoomPrayerScheduleRepository(db.snapshotDao(), verifier.selectionTrust()).observeActiveSchedule().collect {
                    val schedule = requireNotNull(it)
                    emissions.send(Result.success(listOf(
                        schedule.days.first().fajr,
                        schedule.iqamahRules.first { rule -> rule.prayer == "fajr" }.offsetMinutes.toString(),
                        schedule.jumuahSessions.single().label,
                        schedule.campaigns.single().title,
                    )))
                }
            }.onFailure { emissions.send(Result.failure(it)) }
        }
        try {
            withContext(Dispatchers.IO) {
                val first = withTimeout(10_000) { emissions.receive() }.getOrThrow()
                assertEquals(listOf("03:12", "25", "Джума 1", "Синтетическая QR-кампания"), first)
                db.withTransaction {
                    val id = input.payload.snapshotId
                    changeFajr(db, id)
                    db.openHelper.writableDatabase.execSQL("UPDATE iqamah_rules SET offsetMinutes=26 WHERE snapshotId=? AND prayer='fajr'", arrayOf(id))
                    db.openHelper.writableDatabase.execSQL("UPDATE jumuah_sessions SET label='Changed session' WHERE snapshotId=?", arrayOf(id))
                    db.openHelper.writableDatabase.execSQL("UPDATE campaigns SET title='Changed campaign' WHERE snapshotId=?", arrayOf(id))
                    db.openHelper.writableDatabase.execSQL("UPDATE themes SET overlayOpacity=0.59 WHERE snapshotId=?", arrayOf(id))
                    db.openHelper.writableDatabase.execSQL(
                        "UPDATE snapshots SET canonicalSha256=?, signatureEd25519Base64=? WHERE snapshotId=?",
                        arrayOf(changed.payload.integrity.canonicalSha256, changed.payload.integrity.signatureEd25519Base64, id),
                    )
                    replaceChunks(db, id, changedBytes.decodeToString().chunked(32_768).mapIndexed { index, text -> index to text })
                }
                val second = withTimeout(10_000) {
                    var value = emissions.receive().getOrThrow()
                    while (value == first) value = emissions.receive().getOrThrow()
                    value
                }
                assertEquals(listOf("03:13", "26", "Changed session", "Changed campaign"), second)
            }
        } finally {
            observation.cancel()
            observation.join()
            emissions.close()
        }
    }

    private fun authenticated(signer: QualifiedSnapshotSigner, id: String = "synthetic-integrity-all-fields"): ActivatableSnapshot =
        SnapshotActivationGate.authenticated(signer.sign(legacyDocument(id)), signer.verifier())

    private fun legacyDocument(id: String = "synthetic-integrity-all-fields"): JsonObject {
        val original = Json.parseToJsonElement(syntheticSnapshotBytes().decodeToString()).jsonObject
            .changeDay(0) {
                put("duha", JsonPrimitive("07:00"))
                put("middle_of_night", JsonPrimitive("00:10"))
                put("last_third_of_night", JsonPrimitive("01:10"))
            }
        val asset = buildJsonObject {
            put("asset_id", "synthetic-integrity-asset")
            put("sha256", "a".repeat(64))
            put("media_type", "image/jpeg")
            put("byte_length", 1024)
            put("width", 1920)
            put("height", 1080)
        }
        return JsonObject(original + mapOf(
            "snapshot_id" to JsonPrimitive(id),
            "iqamah_date_overrides" to JsonArray(listOf(buildJsonObject {
                put("date", "2026-08-20")
                put("prayer", "fajr")
                put("value", buildJsonObject {
                    put("mode", "fixed_time")
                    put("fixed_time", "04:00")
                })
                put("reason", "Synthetic integrity fixture")
            })),
            "theme" to buildJsonObject {
                put("theme_id", "builtin-default")
                put("overlay_opacity", 0.58)
                put("landscape_asset", asset)
                put("portrait_asset", asset)
            },
        ))
    }

    private data class Mutation(val table: String, val column: String, val value: String?)

    private fun materializedMutations(): List<Mutation> = buildList {
        fun fields(table: String, vararg changes: Pair<String, String?>) {
            changes.forEach { (column, value) -> add(Mutation(table, column, value)) }
        }
        fields("snapshots",
            "schemaVersion" to "2.0", "dataClassification" to "synthetic", "generatedAt" to "2026-08-19T10:01:00Z",
            "mosqueId" to "mosque-other-synthetic", "mosqueName" to "Changed synthetic mosque", "countryCode" to "TR",
            "region" to "Changed region", "locality" to "Changed locality", "timezoneId" to "Europe/Moscow",
            "sourceId" to "changed-source", "sourceKind" to "official_file", "authorityName" to "Changed authority",
            "authorityBranch" to "Changed branch", "geographicScope" to "Changed scope", "canonicalUrl" to "https://example.invalid/changed",
            "retrievedAt" to "2026-08-19T09:56:00Z", "sourceEffectiveFrom" to "2026-08-18", "sourceEffectiveTo" to "2026-08-22",
            "rawSha256" to "2".repeat(64), "parserVersion" to "changed/2", "calculationProfile" to "changed-profile",
            "licenseReference" to "Changed license", "attribution" to "Changed attribution", "approvalId" to "approval-other-synthetic",
            "approvalStatus" to "changed", "approvedBy" to "changed-test-approver", "approvedAt" to "2026-08-19T09:58:00Z",
            "approvalScope" to "Changed approval scope", "approvalNote" to "Changed note", "qualificationId" to "qualification-fabricated",
            "qualificationSha256" to "3".repeat(64), "qualificationJson" to "{}", "coverageFrom" to "2026-08-20",
            "coverageTo" to "2026-08-20", "canonicalSha256" to "4".repeat(64), "signingKeyId" to "changed-signing-key",
            "signatureEd25519Base64" to java.util.Base64.getEncoder().encodeToString(ByteArray(64) { 1 }),
        )
        fields("prayer_days",
            "localDate" to "2026-08-18", "fajr" to "03:13", "sunrise" to "05:22", "dhuhr" to "12:09",
            "asr" to "16:48", "maghrib" to "18:54", "isha" to "21:02", "duha" to "07:01",
            "middleOfNight" to "00:11", "lastThirdOfNight" to "01:11", "flagsJson" to "[\"changed\"]",
        )
        fields("iqamah_rules",
            "ruleId" to "changed-rule", "prayer" to "isha", "validFrom" to "2026-08-20", "validTo" to "2026-08-20",
            "weekdaysMask" to "126", "priority" to "101", "mode" to "disabled", "fixedTime" to "04:00",
            "offsetMinutes" to "26", "reason" to "Changed rule reason",
        )
        fields("iqamah_date_overrides",
            "localDate" to "2026-08-19", "prayer" to "isha", "mode" to "disabled", "fixedTime" to "04:01",
            "offsetMinutes" to "26", "reason" to "Changed override reason",
        )
        fields("jumuah_sessions",
            "sessionId" to "changed-session", "label" to "Changed session", "khutbahTime" to "12:46",
            "salahTime" to "13:01", "validFrom" to "2026-08-20", "validTo" to "2026-08-20",
        )
        fields("campaigns",
            "campaignId" to "changed-campaign", "kind" to "donation", "httpsUrl" to "https://example.invalid/changed",
            "title" to "Changed title", "subtitle" to "Changed subtitle", "startsAt" to "2026-08-19T01:00:00Z",
            "endsAt" to "2026-08-21T00:00:00Z", "placement" to "fullscreen",
        )
        fields("themes",
            "themeId" to "changed-theme", "overlayOpacity" to "0.59", "landscapeAssetJson" to null, "portraitAssetJson" to null,
        )
    }

    private data class Cell(val rowId: Long, val value: String?)

    private fun readCell(db: NamazDatabase, id: String, mutation: Mutation): Cell =
        db.openHelper.readableDatabase.query(
            "SELECT rowid, ${mutation.column} FROM ${mutation.table} WHERE snapshotId=? ORDER BY rowid LIMIT 1", arrayOf(id),
        ).use { cursor ->
            check(cursor.moveToFirst())
            Cell(cursor.getLong(0), if (cursor.isNull(1)) null else cursor.getString(1))
        }

    private fun updateCell(db: NamazDatabase, mutation: Mutation, rowId: Long, value: String?) {
        db.openHelper.writableDatabase.execSQL(
            "UPDATE ${mutation.table} SET ${mutation.column}=? WHERE rowid=?", arrayOf<Any?>(value, rowId),
        )
    }

    private fun changeFajr(db: NamazDatabase, id: String) {
        db.openHelper.writableDatabase.execSQL(
            "UPDATE prayer_days SET fajr='03:13' WHERE snapshotId=? AND localDate='2026-08-19'", arrayOf(id),
        )
    }

    private fun markLegacy(db: NamazDatabase, id: String) {
        replaceChunks(db, id, emptyList())
        db.openHelper.writableDatabase.execSQL(
            "UPDATE snapshot_document_manifests SET chunkCount=0 WHERE snapshotId=?", arrayOf(id),
        )
    }

    private fun chunks(db: NamazDatabase, id: String): List<Pair<Int, String>> =
        db.openHelper.readableDatabase.query(
            "SELECT chunkIndex, content FROM snapshot_document_chunks WHERE snapshotId=? ORDER BY chunkIndex", arrayOf(id),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getInt(0) to cursor.getString(1)) }
        }

    private fun retainedBytes(db: NamazDatabase, id: String): ByteArray =
        chunks(db, id).joinToString(separator = "") { it.second }.encodeToByteArray()

    private fun replaceChunks(db: NamazDatabase, id: String, chunks: List<Pair<Int, String>>) {
        db.openHelper.writableDatabase.execSQL("DELETE FROM snapshot_document_chunks WHERE snapshotId=?", arrayOf(id))
        chunks.forEach { (index, text) ->
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO snapshot_document_chunks(snapshotId,chunkIndex,content) VALUES(?,?,?)", arrayOf<Any>(id, index, text),
            )
        }
    }

    private fun count(db: NamazDatabase, table: String, id: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table WHERE snapshotId=?", arrayOf(id)).use {
            check(it.moveToFirst())
            it.getInt(0)
        }

    private fun memory(): NamazDatabase = Room.inMemoryDatabaseBuilder(context, NamazDatabase::class.java)
        .allowMainThreadQueries().build().also(databases::add)

    private fun open(name: String): NamazDatabase = Room.databaseBuilder(context, NamazDatabase::class.java, name)
        .allowMainThreadQueries().build().also(databases::add)
}

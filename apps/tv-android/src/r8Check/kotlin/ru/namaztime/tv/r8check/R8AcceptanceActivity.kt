package ru.namaztime.tv.r8check

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import android.widget.TextView
import androidx.room.Room
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import ru.namaztime.tv.BuildConfig
import ru.namaztime.tv.R
import ru.namaztime.tv.data.local.NamazDatabase
import ru.namaztime.tv.data.local.SnapshotImporter
import ru.namaztime.tv.data.local.SnapshotSelectionGuard
import ru.namaztime.tv.data.local.SnapshotSelectionResolution
import ru.namaztime.tv.data.local.matchesPayload
import ru.namaztime.tv.data.snapshot.PILOT_LOCAL_SNAPSHOT_ASSET
import ru.namaztime.tv.data.snapshot.PILOT_LOCAL_SNAPSHOT_ID
import ru.namaztime.tv.data.snapshot.PilotLocalSnapshotTrust
import ru.namaztime.tv.data.snapshot.SnapshotActivationGate
import ru.namaztime.tv.data.snapshot.SnapshotAuthenticityException
import ru.namaztime.tv.data.snapshot.SnapshotDecoder
import ru.namaztime.tv.domain.PrayerSchedulePreparation
import ru.namaztime.tv.domain.PrayerTimeEngine
import ru.namaztime.tv.domain.PrayerTimeResolution
import ru.namaztime.tv.domain.QrCodeGenerator
import ru.namaztime.tv.presentation.TvBackgroundStyle
import ru.namaztime.tv.repository.CorruptLocalSnapshotException
import ru.namaztime.tv.repository.RoomPrayerScheduleRepository
import ru.namaztime.tv.repository.toTimeEngineInput
import ru.namaztime.tv.sync.SYNC_CODE_OUTPUT
import ru.namaztime.tv.sync.SnapshotSyncRunnerProvider
import ru.namaztime.tv.sync.SnapshotSyncWorker

/** Explicitly launched only in the separate test-only r8Check application. */
class R8AcceptanceActivity : Activity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val statusView = TextView(this).apply {
            text = "R8 acceptance checks running"
            textSize = 24f
            setPadding(32, 32, 32, 32)
        }
        setContentView(statusView)
        val runId = intent.getStringExtra("run_id")
        activityScope.launch {
            try {
                val status = withContext(Dispatchers.IO) {
                    R8AcceptanceChecks(applicationContext).run(runId)
                }
                statusView.text = "R8 acceptance checks: $status"
                Log.i(LOG_TAG, "status=$status")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // No stack trace or exception message: host timeout/missing final
                // report also fails acceptance when external storage is unusable.
                statusView.text = "R8 acceptance report unavailable"
                Log.e(LOG_TAG, "report_unavailable")
            }
        }
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }
}

private class R8AcceptanceChecks(private val context: Context) {
    private val startedAt = SystemClock.elapsedRealtime()
    private val results = mutableListOf<JsonObject>()
    private lateinit var report: AtomicFile
    private var runId = "invalid-run-id"

    suspend fun run(requestedRunId: String?): String {
        val directory = context.getExternalFilesDir(null) ?: throw IOException("external_files_unavailable")
        requireCheck(directory.isDirectory || directory.mkdirs(), "report_directory_unavailable")
        report = AtomicFile(File(directory, "r8-acceptance.json"))
        if (requestedRunId == null || !RUN_ID_PATTERN.matches(requestedRunId)) {
            writeReport("FAIL", "run_id_invalid")
            return "FAIL"
        }
        runId = requestedRunId
        writeReport("RUNNING")
        check("signed_snapshot_authenticity") { signedSnapshotAuthenticity() }
        check("room_persistence_and_recovery") { roomPersistenceAndRecovery() }
        check("workmanager_persisted_worker") { workManagerPersistedWorker() }
        check("packaged_resources") { packagedResources() }
        check("qr_generation") { qrGeneration() }
        val status = if (results.all { it["status"] == JsonPrimitive("PASS") }) "PASS" else "FAIL"
        writeReport(status)
        return status
    }

    private suspend fun check(name: String, action: suspend () -> JsonObject) {
        val start = SystemClock.elapsedRealtime()
        var details: JsonObject? = null
        val failure = try {
            requireCheck(Looper.myLooper() != Looper.getMainLooper(), "check_on_main_thread")
            details = withTimeout(CHECK_TIMEOUT_MILLIS) { action() }
            null
        } catch (_: TimeoutCancellationException) {
            "check_timeout"
        } catch (error: CancellationException) {
            throw error
        } catch (error: CheckFailure) {
            error.code
        } catch (error: SnapshotAuthenticityException) {
            error.code.takeIf(ERROR_CODE_PATTERN::matches) ?: "authenticity_failure"
        } catch (_: IOException) {
            "io_failure"
        } catch (_: LinkageError) {
            "linkage_failure"
        } catch (_: AssertionError) {
            "assertion_failure"
        } catch (_: Exception) {
            "unexpected_failure"
        }
        results += buildJsonObject {
            put("name", name)
            put("status", if (failure == null) "PASS" else "FAIL")
            put("elapsed_ms", SystemClock.elapsedRealtime() - start)
            if (failure != null) put("error_code", failure)
            details?.let { put("details", it) }
        }
        writeReport("RUNNING")
    }

    private fun signedSnapshotAuthenticity(): JsonObject {
        val original = pilotBytes()
        val verifier = PilotLocalSnapshotTrust.verifier(context)
        val verified = verifier.verifyAndDecode(original).payload
        requireCheck(verified.snapshotId == PILOT_LOCAL_SNAPSHOT_ID, "unexpected_pilot_snapshot")
        requireCheck(verified == SnapshotDecoder.decode(original), "decoded_snapshot_mismatch")
        val document = Json.parseToJsonElement(original.decodeToString()).jsonObject
        val mosque = document.getValue("mosque").jsonObject
        val changedPayload = JsonObject(document + ("mosque" to JsonObject(
            mosque + ("name" to JsonPrimitive("Changed acceptance fixture")),
        ))).toString().encodeToByteArray()
        val payloadFailure = runCatching { verifier.verifyAndDecode(changedPayload) }.exceptionOrNull()
        requireCheck((payloadFailure as? SnapshotAuthenticityException)?.code == "canonical_hash_mismatch", "payload_tamper_accepted")
        // Keep the canonical payload/hash intact so this reaches Ed25519 rather
        // than only checking the preceding SHA-256 rejection branch.
        val integrity = document.getValue("integrity").jsonObject
        val changedSignature = JsonObject(document + ("integrity" to JsonObject(integrity + (
            "signature_ed25519_base64" to JsonPrimitive(Base64.getEncoder().encodeToString(ByteArray(64)))
        )))).toString().encodeToByteArray()
        val signatureFailure = runCatching { verifier.verifyAndDecode(changedSignature) }.exceptionOrNull()
        requireCheck((signatureFailure as? SnapshotAuthenticityException)?.code == "signature_invalid", "signature_tamper_accepted")
        return buildJsonObject {
            put("prayer_days", verified.prayerDays.size)
            put("original_signature", "verified")
            put("payload_tamper", "rejected")
            put("signature_tamper", "rejected")
        }
    }

    private suspend fun roomPersistenceAndRecovery(): JsonObject {
        val original = pilotBytes()
        val verifier = PilotLocalSnapshotTrust.verifier(context)
        val input = SnapshotActivationGate.authenticated(original, verifier)
        // Never open or delete the application's normal namaz-time.db. A unique
        // database makes retries independent of previous acceptance attempts.
        val databaseName = "r8-acceptance-${UUID.randomUUID()}.db"
        val initialDatabase = Room.databaseBuilder(context, NamazDatabase::class.java, databaseName).build()
        try {
            SnapshotImporter(initialDatabase).importAndActivate(input)
        } finally {
            initialDatabase.close()
        }
        val database = Room.databaseBuilder(context, NamazDatabase::class.java, databaseName).build()
        try {
            val dao = database.snapshotDao()
            val id = input.payload.snapshotId
            val materialization = dao.getMaterialization(id)
                ?: throw CheckFailure("room_materialization_missing")
            requireCheck(materialization.matchesPayload(input.payload), "room_materialization_changed")
            val retained = dao.getDocumentChunks(id)
            requireCheck(retained.isNotEmpty(), "room_document_missing")
            requireCheck(retained.joinToString("") { it.content }.encodeToByteArray().contentEquals(original), "room_document_changed")
            requireCheck(
                SnapshotSelectionGuard(database, verifier.selectionTrust()).resolve() == SnapshotSelectionResolution.Active(id),
                "room_reopen_selection_rejected",
            )
            val repository = RoomPrayerScheduleRepository(dao, verifier.selectionTrust())
            val schedule = repository.observeActiveSchedule().first()
                ?: throw CheckFailure("room_schedule_missing")
            requireCheck(schedule.days.size == input.payload.prayerDays.size, "room_schedule_count_changed")
            requireCheck(schedule.iqamahRules.size == input.payload.iqamahRules.size, "room_iqamah_count_changed")
            requireCheck(schedule.jumuahSessions.size == input.payload.jumuahSessions.size, "room_jumuah_count_changed")
            val engine = PrayerTimeEngine()
            val prepared = engine.prepare(schedule.toTimeEngineInput())
            requireCheck(prepared is PrayerSchedulePreparation.Ready, "persisted_schedule_preparation_failed")
            val noon = LocalDate.parse(schedule.coverageFrom).atTime(12, 0).atZone(ZoneId.of(schedule.timezoneId)).toInstant()
            requireCheck(engine.resolve((prepared as PrayerSchedulePreparation.Ready).schedule, noon) is PrayerTimeResolution.Available, "persisted_schedule_resolution_failed")
            val first = input.payload.prayerDays.first()
            val changedFajr = LocalTime.parse(first.fajr).plusMinutes(1).toString()
            database.openHelper.writableDatabase.execSQL(
                "UPDATE prayer_days SET fajr=? WHERE snapshotId=? AND localDate=?",
                arrayOf(changedFajr, id, first.date),
            )
            val projectionFailure = runCatching { repository.observeActiveSchedule().first() }.exceptionOrNull()
            requireCheck(projectionFailure is CorruptLocalSnapshotException, "corrupt_rows_projected")
            requireCheck(
                SnapshotSelectionGuard(database, verifier.selectionTrust()).resolve() == SnapshotSelectionResolution.Corrupt,
                "corrupt_selection_accepted",
            )
            requireCheck(dao.getSelection()?.activeSnapshotId == null, "corrupt_selection_not_cleared")
            return buildJsonObject {
                put("schema_version", database.openHelper.readableDatabase.version)
                put("prayer_days", schedule.days.size)
                put("iqamah_rules", schedule.iqamahRules.size)
                put("jumuah_sessions", schedule.jumuahSessions.size)
                put("document_chunks", retained.size)
                put("reopen", "verified")
                put("persisted_tamper", "rejected")
            }
        } finally {
            database.close()
        }
    }

    private suspend fun workManagerPersistedWorker(): JsonObject {
        requireCheck(context.applicationContext !is SnapshotSyncRunnerProvider, "unexpected_sync_runner_provider")
        // WorkSpec persists this name. Existing pending jobs must still resolve
        // it after an upgrade from an unminified build.
        requireCheck(SnapshotSyncWorker::class.java.name == "ru.namaztime.tv.sync.SnapshotSyncWorker", "persisted_worker_name_changed")
        val manager = WorkManager.getInstance(context)
        val request = OneTimeWorkRequest.Builder(SnapshotSyncWorker::class.java).build()
        try {
            // The normal WorkManager initializer/default WorkerFactory constructs
            // the real worker from the persisted WorkSpec class name.
            manager.enqueue(request).result.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            var info: WorkInfo?
            do {
                info = manager.getWorkInfoById(request.id).get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (info?.state?.isFinished != true) delay(50)
            } while (info?.state?.isFinished != true)
            val finished = info ?: throw CheckFailure("worker_info_missing")
            requireCheck(finished.state == WorkInfo.State.FAILED, "unexpected_worker_state")
            requireCheck(finished.outputData.getString(SYNC_CODE_OUTPUT) == "sync_runner_unavailable", "worker_factory_or_output_failed")
            return buildJsonObject {
                put("state", "FAILED")
                put("output_code", "sync_runner_unavailable")
                put("persisted_name", "preserved")
                put("network_runner", "absent")
            }
        } finally {
            // Cancels only this test's generated work ID if a timeout interrupted
            // it. Completed work/output remains available for diagnosis.
            manager.cancelWorkById(request.id).result.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }
    }

    private fun packagedResources(): JsonObject {
        val canvasBitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(canvasBitmap)
            for (id in listOf(R.drawable.app_icon, R.drawable.tv_banner)) {
                val drawable = context.resources.getDrawable(id, null)
                requireCheck(drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0, "vector_resource_invalid")
                canvasBitmap.eraseColor(android.graphics.Color.TRANSPARENT)
                drawable.setBounds(0, 0, 96, 96)
                drawable.draw(canvas)
                val pixels = IntArray(96 * 96)
                canvasBitmap.getPixels(pixels, 0, 96, 0, 0, 96, 96)
                requireCheck(pixels.any { it ushr 24 != 0 }, "vector_resource_empty")
            }
            for (style in TvBackgroundStyle.entries) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeResource(context.resources, style.drawableRes, bounds)
                requireCheck(bounds.outWidth > 0 && bounds.outHeight > 0, "raster_resource_missing")
                var sample = 1
                while (bounds.outWidth / sample > 128 || bounds.outHeight / sample > 128) sample *= 2
                val bitmap = BitmapFactory.decodeResource(context.resources, style.drawableRes, BitmapFactory.Options().apply {
                    inSampleSize = sample
                }) ?: throw CheckFailure("raster_resource_decode_failed")
                try {
                    requireCheck(bitmap.width > 0 && bitmap.height > 0, "raster_resource_empty")
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                } finally {
                    bitmap.recycle()
                }
                requireCheck(context.getString(style.labelRes).isNotBlank(), "background_label_missing")
            }
            val russian = localizedContext(Locale.forLanguageTag("ru")).getString(R.string.open_settings)
            val english = localizedContext(Locale.ENGLISH).getString(R.string.open_settings)
            requireCheck(russian.isNotBlank() && english.isNotBlank() && russian != english, "localized_resources_missing")
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                textSize = 18f
            }
            for (glyph in listOf("A", "А", "م")) {
                requireCheck(paint.hasGlyph(glyph) && paint.measureText(glyph) > 0, "system_font_glyph_missing")
                canvas.drawText(glyph, 8f, 32f, paint)
            }
            return buildJsonObject {
                put("vector_resources", 2)
                put("raster_resources", TvBackgroundStyle.entries.size)
                put("locales", JsonArray(listOf(JsonPrimitive("ru"), JsonPrimitive("en"))))
                put("bundled_font_resources", 0)
                put("system_font_glyphs", 3)
            }
        } finally {
            canvasBitmap.recycle()
        }
    }

    private fun qrGeneration(): JsonObject {
        val qr = QrCodeGenerator().generate("https://example.invalid/r8-acceptance")
        requireCheck(qr.size == 256 && qr.darkPixels.size == qr.size * qr.size, "qr_raster_invalid")
        requireCheck(qr.moduleCount > 8 && qr.darkModules.size == qr.moduleCount * qr.moduleCount, "qr_modules_invalid")
        requireCheck(qr.darkModules.any { it } && qr.darkModules.any { !it }, "qr_modules_empty")
        for (index in 0 until qr.moduleCount) {
            requireCheck(!qr.darkModules[index] && !qr.darkModules[(qr.moduleCount - 1) * qr.moduleCount + index], "qr_quiet_zone_invalid")
        }
        return buildJsonObject {
            put("pixels", qr.size)
            put("modules", qr.moduleCount)
        }
    }

    private fun localizedContext(locale: Locale): Context = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply { setLocale(locale) },
    )

    private fun pilotBytes(): ByteArray = context.assets.open(PILOT_LOCAL_SNAPSHOT_ASSET).use { it.readBytes() }

    private fun writeReport(status: String, errorCode: String? = null) {
        val document = buildJsonObject {
            put("schema_version", "namaztime-r8-acceptance/v1")
            put("run_id", runId)
            put("status", status)
            put("r8_enabled", BuildConfig.R8_ENABLED)
            put("build_variant", BuildConfig.BUILD_VARIANT)
            put("build_commit", BuildConfig.BUILD_COMMIT)
            put("elapsed_ms", SystemClock.elapsedRealtime() - startedAt)
            put("checks", JsonArray(results.toList()))
            if (errorCode != null) put("error_code", errorCode)
        }.toString().encodeToByteArray()
        require(document.size <= MAX_REPORT_BYTES)
        val output = report.startWrite()
        try {
            output.write(document)
            report.finishWrite(output)
        } catch (error: Exception) {
            report.failWrite(output)
            throw error
        }
    }
}

private class CheckFailure(val code: String) : IllegalStateException(code)

private fun requireCheck(condition: Boolean, code: String) {
    if (!condition) throw CheckFailure(code)
}

private const val LOG_TAG = "NamazTimeR8Check"
private const val CHECK_TIMEOUT_MILLIS = 30_000L
private const val FUTURE_TIMEOUT_SECONDS = 10L
private const val MAX_REPORT_BYTES = 32 * 1024
private val RUN_ID_PATTERN = Regex("[A-Za-z0-9_-]{1,96}")
private val ERROR_CODE_PATTERN = Regex("[a-z0-9_]{1,96}")

package ru.namaztime.tv.data.local

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.namaztime.tv.data.snapshot.AndroidSnapshotAssetSource
import ru.namaztime.tv.data.snapshot.PILOT_LOCAL_SNAPSHOT_ASSET
import ru.namaztime.tv.data.snapshot.PILOT_LOCAL_SNAPSHOT_ID
import ru.namaztime.tv.data.snapshot.PilotLocalSnapshotTrust
import ru.namaztime.tv.data.snapshot.SnapshotActivationGate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class NamazDatabaseMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun deleteDatabase() {
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun migrationOneToThreePreservesActiveSnapshotAndDefaultsFlags() = runTest {
        createVersionDatabase(1).use { helper ->
            val database = helper.writableDatabase
            database.apply {
                execSQL(snapshotInsertSql("migration-snapshot"))
                insertPrayerDays(this, "migration-snapshot", includeFlags = false)
                execSQL(
                    """
                    INSERT INTO snapshot_selection (slot, activeSnapshotId, previousSnapshotId)
                    VALUES ('display', 'migration-snapshot', NULL)
                    """.trimIndent(),
                )
            }
        }

        val migrated = Room.databaseBuilder(context, NamazDatabase::class.java, DATABASE_NAME)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()

        assertEquals("migration-snapshot", migrated.snapshotDao().getSelection()?.activeSnapshotId)
        assertEquals("[]", migrated.snapshotDao().getPrayerDayFlags("migration-snapshot", "2026-08-19"))
        assertEquals("approved", migrated.snapshotDao().getSnapshot("migration-snapshot")?.approvalStatus)
        assertEquals(null, migrated.snapshotDao().getTheme("migration-snapshot"))
        assertEquals(
            SnapshotSelectionResolution.Corrupt,
            SnapshotSelectionGuard(migrated).resolve(),
        )
        migrated.close()
    }

    @Test
    fun migrationTwoToThreePreservesPopulatedChildrenFlagsAndPointers() = runTest {
        createVersionDatabase(2).use { helper ->
            helper.writableDatabase.apply {
                execSQL(snapshotInsertSql("migration-previous"))
                execSQL(snapshotInsertSql("migration-active"))
                insertPrayerDays(this, "migration-previous", includeFlags = true)
                insertPrayerDays(this, "migration-active", includeFlags = true)
                execSQL(
                    """
                    INSERT INTO iqamah_rules (
                        snapshotId, ruleId, prayer, validFrom, validTo, weekdaysMask,
                        priority, mode, fixedTime, offsetMinutes, reason
                    ) VALUES (
                        'migration-active', 'rule-fajr', 'fajr', '2026-08-19',
                        '2026-08-21', 127, 10, 'fixed_time', '04:00', NULL, 'migration'
                    )
                    """.trimIndent(),
                )
                execSQL(
                    """
                    INSERT INTO themes (snapshotId, themeId, overlayOpacity)
                    VALUES ('migration-active', 'builtin-default', 0.5)
                    """.trimIndent(),
                )
                execSQL(
                    """
                    INSERT INTO snapshot_selection (slot, activeSnapshotId, previousSnapshotId)
                    VALUES ('display', 'migration-active', 'migration-previous')
                    """.trimIndent(),
                )
            }
        }

        val migrated = Room.databaseBuilder(context, NamazDatabase::class.java, DATABASE_NAME)
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()

        val selection = migrated.snapshotDao().getSelection()
        assertEquals("migration-active", selection?.activeSnapshotId)
        assertEquals("migration-previous", selection?.previousSnapshotId)
        assertEquals(
            "[\"migrated\"]",
            migrated.snapshotDao().getPrayerDayFlags("migration-active", "2026-08-19"),
        )
        assertEquals(1, migrated.snapshotDao().countIqamahRules("migration-active"))
        assertEquals("builtin-default", migrated.snapshotDao().getTheme("migration-active")?.themeId)
        assertEquals(null, migrated.snapshotDao().getTheme("migration-active")?.landscapeAssetJson)
        assertEquals(
            SnapshotSelectionResolution.Corrupt,
            SnapshotSelectionGuard(migrated).resolve(),
        )
        migrated.close()
    }

    @Test
    fun migrationThreeToFourPreservesAllLegacyChildrenApprovalAndForeignKeys() = runTest {
        createVersionDatabase(3).use { helper ->
            helper.writableDatabase.apply {
                execSQL(snapshotInsertSql("migration-previous"))
                execSQL(snapshotInsertSql("migration-active"))
                execSQL("UPDATE snapshots SET authorityBranch='Legacy branch', canonicalUrl='https://authority.example/calendar', approvalNote='Retained note', attribution='Retained attribution'")
                insertPrayerDays(this, "migration-previous", includeFlags = true)
                insertPrayerDays(this, "migration-active", includeFlags = true)
                execSQL("INSERT INTO iqamah_rules VALUES ('migration-active', 'rule-fajr', 'fajr', '2026-08-19', '2026-08-21', 127, 10, 'fixed_time', '04:00', NULL, 'migration')")
                execSQL("INSERT INTO iqamah_date_overrides VALUES ('migration-active', '2026-08-20', 'asr', 'fixed_time', '17:00', NULL, 'migration override')")
                execSQL("INSERT INTO jumuah_sessions VALUES ('migration-active', 'friday', 'Friday session', '12:00', '12:30', '2026-08-19', '2026-08-21')")
                execSQL("INSERT INTO campaigns VALUES ('migration-active', 'campaign', 'donation', 'https://authority.example/give', 'Retained title', 'Retained subtitle', NULL, NULL, 'main')")
                execSQL("INSERT INTO themes VALUES ('migration-active', 'builtin-default', 0.5, '{\"retained\":true}', NULL)")
                execSQL("INSERT INTO snapshot_selection VALUES ('display', 'migration-active', 'migration-previous')")
            }
        }
        val migrated = Room.databaseBuilder(context, NamazDatabase::class.java, DATABASE_NAME)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .allowMainThreadQueries().build()
        assertEquals(5, migrated.openHelper.writableDatabase.version)
        val dao = migrated.snapshotDao()
        val active = dao.getSnapshot("migration-active")!!
        assertEquals("approval-test", active.approvalId)
        assertEquals("approved", active.approvalStatus)
        assertEquals("test-suite", active.approvedBy)
        assertEquals("Retained note", active.approvalNote)
        assertEquals("Legacy branch", active.authorityBranch)
        assertEquals("Retained attribution", active.attribution)
        assertEquals("migration-active", dao.getSelection()?.activeSnapshotId)
        assertEquals("migration-previous", dao.getSelection()?.previousSnapshotId)
        assertEquals(3, dao.countPrayerDays("migration-active"))
        assertEquals(3, dao.countPrayerDays("migration-previous"))
        assertEquals("[\"migrated\"]", dao.getPrayerDayFlags("migration-active", "2026-08-19"))
        assertEquals(1, dao.countIqamahRules("migration-active"))
        assertEquals(1, dao.countIqamahOverrides("migration-active"))
        assertEquals(1, dao.countJumuahSessions("migration-active"))
        assertEquals(1, dao.countCampaigns("migration-active"))
        assertEquals("{\"retained\":true}", dao.getTheme("migration-active")?.landscapeAssetJson)
        migrated.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
        assertEquals(SnapshotSelectionResolution.Corrupt, SnapshotSelectionGuard(migrated).resolve())
        migrated.close()
    }

    @Test
    fun migrationFourToFivePreservesPilotAndBackfillsOnlyAfterSignatureVerification() = runTest {
        val original = createLegacyPilot()
        val verifier = PilotLocalSnapshotTrust.verifier(context)
        val migrated = openMigrated()
        try {
            val dao = migrated.snapshotDao()
            val before = requireNotNull(dao.getMaterialization(PILOT_LOCAL_SNAPSHOT_ID))
            assertEquals(5, migrated.openHelper.writableDatabase.version)
            assertEquals(original.snapshot, before.snapshot)
            assertEquals(original.prayerDays, before.prayerDays)
            assertEquals(original.iqamahRules, before.iqamahRules)
            assertEquals(original.jumuahSessions, before.jumuahSessions)
            assertEquals(0, before.documentManifests.single().chunkCount)
            assertTrue(before.documentChunks.isEmpty())
            assertEquals(PILOT_LOCAL_SNAPSHOT_ID, dao.getSelection()?.activeSnapshotId)
            assertEquals(SnapshotSelectionResolution.Active(PILOT_LOCAL_SNAPSHOT_ID),
                SnapshotSelectionGuard(migrated, verifier.selectionTrust()).resolve())
            val after = requireNotNull(dao.getMaterialization(PILOT_LOCAL_SNAPSHOT_ID))
            assertTrue(after.documentManifests.single().chunkCount > 0)
            assertEquals(original.snapshot, after.snapshot)
            assertTrue(after.matchesPayload(verifier.verifyAndDecode(after.retainedDocument().encodeToByteArray()).payload))
            migrated.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrationDoesNotAssignIntegrityToValidShapedLegacyCorruption() = runTest {
        createLegacyPilot()
        createVersionDatabase(4).use { helper ->
            helper.writableDatabase.execSQL("UPDATE prayer_days SET fajr='06:53' WHERE localDate='2026-01-01'")
        }
        val migrated = openMigrated()
        try {
            val dao = migrated.snapshotDao()
            assertEquals(365, dao.countPrayerDays(PILOT_LOCAL_SNAPSHOT_ID))
            assertEquals(SnapshotSelectionResolution.Corrupt,
                SnapshotSelectionGuard(migrated, PilotLocalSnapshotTrust.verifier(context).selectionTrust()).resolve())
            assertEquals(0, dao.getDocumentChunks(PILOT_LOCAL_SNAPSHOT_ID).size)
            assertEquals(365, dao.countPrayerDays(PILOT_LOCAL_SNAPSHOT_ID))
            assertEquals(null, dao.getSelection()?.activeSnapshotId)
        } finally {
            migrated.close()
        }
    }

    @Test
    fun failedRetentionMigrationRollsBackAndCanRetryWithoutLosingPilot() = runTest {
        createLegacyPilot()
        val failing = Room.databaseBuilder(context, NamazDatabase::class.java, DATABASE_NAME)
            .addMigrations(object : Migration(4, 5) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    MIGRATION_4_5.migrate(db)
                    throw IllegalStateException("synthetic migration interruption")
                }
            }).allowMainThreadQueries().build()
        try {
            assertTrue(runCatching { failing.openHelper.writableDatabase }.isFailure)
        } finally {
            failing.close()
        }
        createVersionDatabase(4).use { helper ->
            val db = helper.writableDatabase
            assertEquals(4, db.version)
            db.query("SELECT name FROM sqlite_master WHERE name='snapshot_document_manifests'").use { assertEquals(0, it.count) }
            db.query("SELECT localDate FROM prayer_days").use { assertEquals(365, it.count) }
        }
        val migrated = openMigrated()
        try {
            assertEquals(SnapshotSelectionResolution.Active(PILOT_LOCAL_SNAPSHOT_ID),
                SnapshotSelectionGuard(migrated, PilotLocalSnapshotTrust.verifier(context).selectionTrust()).resolve())
        } finally {
            migrated.close()
        }
    }

    private fun openMigrated() = Room.databaseBuilder(context, NamazDatabase::class.java, DATABASE_NAME)
        .addMigrations(MIGRATION_4_5).allowMainThreadQueries().build()

    private suspend fun createLegacyPilot(): SnapshotMaterialization {
        val source = Room.inMemoryDatabaseBuilder(context, NamazDatabase::class.java).allowMainThreadQueries().build()
        try {
            val bytes = AndroidSnapshotAssetSource(context, PILOT_LOCAL_SNAPSHOT_ASSET).read()
            SnapshotImporter(source).importAndActivate(SnapshotActivationGate.authenticated(bytes, PilotLocalSnapshotTrust.verifier(context)))
            val original = requireNotNull(source.snapshotDao().getMaterialization(PILOT_LOCAL_SNAPSHOT_ID))
            // Copy precisely the columns available in v4. Retention was absent.
            createVersionDatabase(4).use { helper ->
                val target = helper.writableDatabase
                val tables = listOf("snapshots", "prayer_days", "iqamah_rules", "iqamah_date_overrides", "jumuah_sessions", "campaigns", "themes", "snapshot_selection")
                tables.forEach { table ->
                    source.openHelper.writableDatabase.query("SELECT * FROM $table").use { cursor ->
                        val placeholders = List(cursor.columnCount) { "?" }.joinToString(",")
                        while (cursor.moveToNext()) {
                            val values = Array<Any?>(cursor.columnCount) { column ->
                                when (cursor.getType(column)) {
                                    android.database.Cursor.FIELD_TYPE_NULL -> null
                                    android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(column)
                                    android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(column)
                                    android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(column)
                                    else -> cursor.getString(column)
                                }
                            }
                            target.execSQL("INSERT INTO $table VALUES ($placeholders)", values)
                        }
                    }
                }
            }
            return original
        } finally {
            source.close()
        }
    }

    private fun createVersionDatabase(version: Int): SupportSQLiteOpenHelper {
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(DATABASE_NAME)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(version) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        schemaQueries(version).forEach(db::execSQL)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            )
            .build()
        return FrameworkSQLiteOpenHelperFactory().create(configuration)
    }

    private fun schemaQueries(version: Int): List<String> {
        val schema = File(
            "schemas/ru.namaztime.tv.data.local.NamazDatabase/$version.json",
        )
        val database = Json.parseToJsonElement(schema.readText()).jsonObject
            .getValue("database").jsonObject
        val entityQueries = database.getValue("entities").jsonArray.flatMap { element ->
            val entity = element.jsonObject
            val tableName = entity.getValue("tableName").jsonPrimitive.content
            val table = entity.getValue("createSql").jsonPrimitive.content
                .replace("${'$'}{TABLE_NAME}", tableName)
            val indices = entity["indices"]?.jsonArray?.map { index ->
                index.jsonObject.getValue("createSql").jsonPrimitive.content
                    .replace("${'$'}{TABLE_NAME}", tableName)
            }.orEmpty()
            listOf(table) + indices
        }
        val setupQueries = database.getValue("setupQueries").jsonArray.map {
            it.jsonPrimitive.content
        }
        return entityQueries + setupQueries
    }

    private fun insertPrayerDays(
        database: SupportSQLiteDatabase,
        snapshotId: String,
        includeFlags: Boolean,
    ) {
        listOf("2026-08-19", "2026-08-20", "2026-08-21").forEachIndexed { index, date ->
            val flagsColumn = if (includeFlags) ", flagsJson" else ""
            val flagsValue = if (includeFlags) ", '[\"migrated\"]'" else ""
            database.execSQL(
                """
                INSERT INTO prayer_days (
                    snapshotId, localDate, fajr, sunrise, dhuhr, asr, maghrib, isha,
                    duha, middleOfNight, lastThirdOfNight$flagsColumn
                ) VALUES (
                    '$snapshotId', '$date', '03:1${index + 2}', '05:2${index + 1}', '12:08',
                    '16:47', '18:53', '21:01', NULL, NULL, NULL$flagsValue
                )
                """.trimIndent(),
            )
        }
    }

    private fun snapshotInsertSql(snapshotId: String) = """
        INSERT INTO snapshots (
            snapshotId, schemaVersion, dataClassification, generatedAt, mosqueId, mosqueName,
            countryCode, region, locality, timezoneId, sourceId, sourceKind, authorityName,
            geographicScope, retrievedAt, sourceEffectiveFrom, sourceEffectiveTo, rawSha256,
            parserVersion, approvalId, approvedBy, approvedAt, approvalScope, coverageFrom,
            coverageTo, canonicalSha256, signingKeyId, signatureEd25519Base64
        ) VALUES (
            '$snapshotId', '1.0', 'synthetic', '2026-08-19T10:00:00Z',
            'mosque-test', 'Synthetic mosque', 'RU', 'region', 'locality', 'Europe/Ulyanovsk',
            'source-test', 'manual_import', 'Synthetic authority', 'Synthetic scope',
            '2026-08-19T09:55:00Z', '2026-08-19', '2026-08-21', '${"1".repeat(64)}',
            'synthetic/1', 'approval-test', 'test-suite', '2026-08-19T09:59:00Z',
            'Synthetic only', '2026-08-19', '2026-08-21', '${"0".repeat(64)}',
            'test-placeholder-key', '${"A".repeat(86)}=='
        )
    """.trimIndent()

    private companion object {
        const val DATABASE_NAME = "namaz-migration-test.db"
    }
}

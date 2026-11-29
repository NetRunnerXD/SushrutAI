package ai.sushrut.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** v1 (single profile) → v2 (family members, reminders, check-ins, care): nothing the user had is lost. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), SushrutDatabase::class.java)

    @Test fun profileAndConsultationsBecomeSelf() {
        helper.createDatabase(DB, 1).apply {
            execSQL("INSERT INTO profile (id, payloadEnc) VALUES (1, 'enc-profile')")
            execSQL("INSERT INTO consultations (id, startedAt, endedAt, language, emergency, engine, stateEnc, summaryEnc) VALUES ('c1', 1, NULL, 'en', 0, 'firebase', 's', NULL)")
            execSQL("INSERT INTO turns (id, consultationId, at, role, payloadEnc) VALUES ('t1', 'c1', 2, 'user', 'p')")
            execSQL("INSERT INTO suggestions (kind, valueEnc, createdAt, consultationId) VALUES ('allergy', 'v', 3, 'c1')")
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 3, true, SushrutDatabase.MIGRATION_1_2, SushrutDatabase.MIGRATION_2_3)
        db.query("SELECT id, relation, payloadEnc FROM members").use { c ->
            assertEquals(1, c.count); c.moveToFirst()
            assertEquals("self", c.getString(0)); assertEquals("self", c.getString(1)); assertEquals("enc-profile", c.getString(2))
        }
        db.query("SELECT memberId FROM consultations WHERE id = 'c1'").use { c -> c.moveToFirst(); assertEquals("self", c.getString(0)) }
        db.query("SELECT memberId FROM suggestions").use { c -> c.moveToFirst(); assertEquals("self", c.getString(0)) }
        db.query("SELECT COUNT(*) FROM turns").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='profile'").use { c -> assertFalse(c.moveToFirst()) }
    }

    @Test fun emptyV1Migrates() {
        helper.createDatabase(DB, 1).close()
        val db = helper.runMigrationsAndValidate(DB, 3, true, SushrutDatabase.MIGRATION_1_2, SushrutDatabase.MIGRATION_2_3)
        db.query("SELECT COUNT(*) FROM members").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
    }

    @Test fun v2AddsRecords() {
        helper.createDatabase(DB, 2).apply {
            execSQL("INSERT INTO members (id, relation, payloadEnc, createdAt) VALUES ('self', 'self', 'p', 1)")
            execSQL("INSERT INTO reminders (memberId, payloadEnc, times, startDay, endDay, active) VALUES ('self', 'r', '08:00', '2026-11-01', NULL, 1)")
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 3, true, SushrutDatabase.MIGRATION_2_3)
        db.query("SELECT COUNT(*) FROM reminders").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        db.query("SELECT COUNT(*) FROM records").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
    }

    private companion object { const val DB = "migration-test" }
}

package ai.sushrut.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** The account holder's own member id; family members get random ids. */
const val SELF = "self"

/** `*Enc` columns hold [TextCipher] ciphertext; everything else is non-identifying metadata. */
@Entity(tableName = "consultations", indices = [Index("memberId")])
data class ConsultationEntity(
    @PrimaryKey val id: String,
    val startedAt: Long,
    val endedAt: Long?,
    val language: String,
    val emergency: Boolean,
    val engine: String,                 // which route produced it: device | firebase | server
    val stateEnc: String,               // EngineState JSON
    val summaryEnc: String?,            // ConsultationSummary JSON
    @ColumnInfo(defaultValue = SELF) val memberId: String = SELF,
)

@Entity(
    tableName = "turns",
    foreignKeys = [ForeignKey(entity = ConsultationEntity::class, parentColumns = ["id"], childColumns = ["consultationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("consultationId")],
)
data class TurnEntity(
    @PrimaryKey val id: String,
    val consultationId: String,
    val at: Long,
    val role: String,
    val payloadEnc: String,             // ChatTurn JSON (text, cards, classification)
)

/** One person whose health this phone keeps: the account holder ("self") and family members. */
@Entity(tableName = "members")
data class MemberEntity(
    @PrimaryKey val id: String,
    val relation: String,               // self | mother | father | child | spouse | … (not identifying on its own)
    val payloadEnc: String,             // Profile JSON (name, age, conditions …)
    val createdAt: Long,
)

@Entity(tableName = "suggestions", indices = [Index("memberId")])
data class SuggestionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val valueEnc: String,
    val createdAt: Long,
    val consultationId: String?,
    @ColumnInfo(defaultValue = SELF) val memberId: String = SELF,
)

/** A regular medicine with the times it should be taken. */
@Entity(tableName = "reminders", indices = [Index("memberId")])
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memberId: String,
    val payloadEnc: String,             // ReminderDetails JSON (medicine name, dose, notes)
    val times: String,                  // "08:00,20:00"
    val startDay: String,               // ISO date
    val endDay: String?,                // ISO date, null = ongoing
    val active: Boolean,
)

@Entity(
    tableName = "dose_log",
    foreignKeys = [ForeignKey(entity = ReminderEntity::class, parentColumns = ["id"], childColumns = ["reminderId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("reminderId"), Index("memberId")],
)
data class DoseLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val reminderId: Long,
    val memberId: String,
    val scheduledAt: Long,              // the dose time it answers (epoch ms)
    val status: String,                 // taken | skipped
    val at: Long,
)

/** The daily check-in: how the person feels, a note and any measured values — the health timeline. */
@Entity(tableName = "checkins", indices = [Index("memberId")])
data class CheckinEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memberId: String,
    val day: String,                    // ISO date
    val at: Long,
    val payloadEnc: String,             // CheckinDetails JSON
)

/** A vaccine / check-up from the care schedule marked as done. */
@Entity(tableName = "care_done", primaryKeys = ["memberId", "code"])
data class CareDoneEntity(val memberId: String, val code: String, val doneOn: String)

/** A prescription or lab report read from a photo and checked by the person (v3). */
@Entity(tableName = "records", indices = [Index("memberId")])
data class RecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memberId: String,
    val kind: String,                   // prescription | lab
    val at: Long,
    val payloadEnc: String,             // HealthRecord JSON
)

@Dao
interface RecordDao {
    @Query("SELECT * FROM records WHERE memberId = :member ORDER BY at DESC") fun observe(member: String): Flow<List<RecordEntity>>
    @Query("SELECT * FROM records WHERE memberId = :member ORDER BY at DESC") suspend fun all(member: String): List<RecordEntity>
    @Query("SELECT * FROM records WHERE id = :id") suspend fun get(id: Long): RecordEntity?
    @Insert suspend fun insert(r: RecordEntity): Long
    @Query("DELETE FROM records WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM records WHERE memberId = :member") suspend fun deleteMember(member: String)
    @Query("DELETE FROM records") suspend fun deleteAll()
}

@Dao
interface ConsultationDao {
    @Query("SELECT * FROM consultations WHERE memberId = :member ORDER BY startedAt DESC") fun observeAll(member: String): Flow<List<ConsultationEntity>>
    @Query("SELECT * FROM consultations ORDER BY startedAt DESC") suspend fun allOnce(): List<ConsultationEntity>
    @Query("SELECT * FROM consultations WHERE memberId = :member ORDER BY startedAt DESC") suspend fun forMember(member: String): List<ConsultationEntity>
    @Query("SELECT * FROM consultations WHERE id = :id") suspend fun get(id: String): ConsultationEntity?
    @Upsert suspend fun upsert(c: ConsultationEntity)
    @Query("DELETE FROM consultations WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM consultations WHERE memberId = :member") suspend fun deleteMember(member: String)
    @Query("DELETE FROM consultations") suspend fun deleteAll()

    @Query("SELECT * FROM turns WHERE consultationId = :id ORDER BY at, rowid") suspend fun turns(id: String): List<TurnEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertTurn(t: TurnEntity)
}

@Dao
interface MemberDao {
    @Query("SELECT * FROM members ORDER BY CASE WHEN id = 'self' THEN 0 ELSE 1 END, createdAt") fun observeAll(): Flow<List<MemberEntity>>
    @Query("SELECT * FROM members ORDER BY CASE WHEN id = 'self' THEN 0 ELSE 1 END, createdAt") suspend fun all(): List<MemberEntity>
    @Query("SELECT * FROM members WHERE id = :id") fun observe(id: String): Flow<MemberEntity?>
    @Query("SELECT * FROM members WHERE id = :id") suspend fun get(id: String): MemberEntity?
    @Upsert suspend fun upsert(m: MemberEntity)
    @Query("DELETE FROM members WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM members") suspend fun deleteAll()

    @Query("SELECT * FROM suggestions WHERE memberId = :member ORDER BY createdAt DESC") fun observeSuggestions(member: String): Flow<List<SuggestionEntity>>
    @Query("SELECT * FROM suggestions WHERE memberId = :member") suspend fun suggestions(member: String): List<SuggestionEntity>
    @Insert suspend fun insertSuggestion(s: SuggestionEntity)
    @Query("DELETE FROM suggestions WHERE id = :id") suspend fun deleteSuggestion(id: Long)
    @Query("DELETE FROM suggestions WHERE memberId = :member") suspend fun deleteSuggestions(member: String)
    @Query("DELETE FROM suggestions") suspend fun deleteAllSuggestions()
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders WHERE memberId = :member ORDER BY active DESC, id") fun observe(member: String): Flow<List<ReminderEntity>>
    @Query("SELECT * FROM reminders WHERE active = 1") suspend fun activeAll(): List<ReminderEntity>
    @Query("SELECT * FROM reminders WHERE id = :id") suspend fun get(id: Long): ReminderEntity?
    @Insert suspend fun insert(r: ReminderEntity): Long
    @Upsert suspend fun upsert(r: ReminderEntity)
    @Query("DELETE FROM reminders WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM reminders WHERE memberId = :member") suspend fun deleteMember(member: String)
    @Query("DELETE FROM reminders") suspend fun deleteAll()

    @Insert suspend fun log(l: DoseLogEntity)
    @Query("SELECT * FROM dose_log WHERE memberId = :member AND at >= :since ORDER BY at DESC") fun observeLog(member: String, since: Long): Flow<List<DoseLogEntity>>
    @Query("SELECT * FROM dose_log WHERE memberId = :member AND at >= :since ORDER BY at DESC") suspend fun logSince(member: String, since: Long): List<DoseLogEntity>
}

@Dao
interface CheckinDao {
    @Query("SELECT * FROM checkins WHERE memberId = :member ORDER BY at DESC") fun observe(member: String): Flow<List<CheckinEntity>>
    @Query("SELECT * FROM checkins WHERE memberId = :member ORDER BY at DESC") suspend fun all(member: String): List<CheckinEntity>
    @Insert suspend fun insert(c: CheckinEntity): Long
    @Query("DELETE FROM checkins WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM checkins WHERE memberId = :member") suspend fun deleteMember(member: String)
    @Query("DELETE FROM checkins") suspend fun deleteAll()
}

@Dao
interface CareDao {
    @Query("SELECT * FROM care_done WHERE memberId = :member") fun observe(member: String): Flow<List<CareDoneEntity>>
    @Query("SELECT * FROM care_done WHERE memberId = :member") suspend fun all(member: String): List<CareDoneEntity>
    @Upsert suspend fun upsert(c: CareDoneEntity)
    @Query("DELETE FROM care_done WHERE memberId = :member AND code = :code") suspend fun undo(member: String, code: String)
    @Query("DELETE FROM care_done WHERE memberId = :member") suspend fun deleteMember(member: String)
    @Query("DELETE FROM care_done") suspend fun deleteAll()
}

@Database(
    entities = [ConsultationEntity::class, TurnEntity::class, MemberEntity::class, SuggestionEntity::class, ReminderEntity::class,
        DoseLogEntity::class, CheckinEntity::class, CareDoneEntity::class, RecordEntity::class],
    version = 3, exportSchema = true,
)
abstract class SushrutDatabase : RoomDatabase() {
    abstract fun consultations(): ConsultationDao
    abstract fun members(): MemberDao
    abstract fun reminders(): ReminderDao
    abstract fun checkins(): CheckinDao
    abstract fun care(): CareDao
    abstract fun records(): RecordDao

    companion object {
        /**
         * v1 → v2 (family profiles, reminders, check-ins, care schedule). The single profile becomes member "self";
         * every existing consultation and suggestion belongs to "self". Nothing is dropped except the old profile table
         * after its row was copied.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `members` (`id` TEXT NOT NULL, `relation` TEXT NOT NULL, `payloadEnc` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("INSERT INTO `members` (`id`, `relation`, `payloadEnc`, `createdAt`) SELECT 'self', 'self', `payloadEnc`, CAST(strftime('%s','now') AS INTEGER) * 1000 FROM `profile` WHERE `id` = 1")
                db.execSQL("DROP TABLE IF EXISTS `profile`")
                db.execSQL("ALTER TABLE `consultations` ADD COLUMN `memberId` TEXT NOT NULL DEFAULT 'self'")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_consultations_memberId` ON `consultations` (`memberId`)")
                db.execSQL("ALTER TABLE `suggestions` ADD COLUMN `memberId` TEXT NOT NULL DEFAULT 'self'")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_suggestions_memberId` ON `suggestions` (`memberId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `reminders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `memberId` TEXT NOT NULL, `payloadEnc` TEXT NOT NULL, `times` TEXT NOT NULL, `startDay` TEXT NOT NULL, `endDay` TEXT, `active` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reminders_memberId` ON `reminders` (`memberId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `dose_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `reminderId` INTEGER NOT NULL, `memberId` TEXT NOT NULL, `scheduledAt` INTEGER NOT NULL, `status` TEXT NOT NULL, `at` INTEGER NOT NULL, FOREIGN KEY(`reminderId`) REFERENCES `reminders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_dose_log_reminderId` ON `dose_log` (`reminderId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_dose_log_memberId` ON `dose_log` (`memberId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `checkins` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `memberId` TEXT NOT NULL, `day` TEXT NOT NULL, `at` INTEGER NOT NULL, `payloadEnc` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_checkins_memberId` ON `checkins` (`memberId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `care_done` (`memberId` TEXT NOT NULL, `code` TEXT NOT NULL, `doneOn` TEXT NOT NULL, PRIMARY KEY(`memberId`, `code`))")
            }
        }

        /** v2 → v3: prescriptions and lab reports read from photos. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `records` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `memberId` TEXT NOT NULL, `kind` TEXT NOT NULL, `at` INTEGER NOT NULL, `payloadEnc` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_records_memberId` ON `records` (`memberId`)")
            }
        }
    }
}

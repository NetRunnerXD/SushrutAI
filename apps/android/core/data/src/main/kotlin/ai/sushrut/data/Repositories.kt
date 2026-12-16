package ai.sushrut.data

import ai.sushrut.conversation.ChatTurn
import ai.sushrut.conversation.ConsultationSummary
import ai.sushrut.conversation.EngineState
import ai.sushrut.conversation.ProfileFacts
import ai.sushrut.conversation.ProfileSuggestion
import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.Period
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** One row in History. */
data class ConsultationListItem(
    val id: String,
    val startedAt: Long,
    val endedAt: Long?,
    val emergency: Boolean,
    val summary: ConsultationSummary?,
)

data class ConsultationRecord(val item: ConsultationListItem, val language: String, val state: EngineState, val turns: List<ChatTurn>)

/** Consultations of the person currently selected (you, or a family member). */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class ConsultationRepository @Inject constructor(
    private val db: SushrutDatabase,
    private val cipher: TextCipher,
    private val settings: SettingsRepository,
    @ApplicationContext private val ctx: Context,
) {
    private val dao get() = db.consultations()

    private suspend fun debug(id: String, kind: String, body: () -> String) {
        if (settings.settings.first().debugLog) DebugLog.write(ctx, id, kind, body())
    }

    /** A line in the debug log only (connection drops and the like); nothing is saved to the consultation. */
    suspend fun note(id: String, kind: String, text: String) = debug(id, kind) { text }

    val all: Flow<List<ConsultationListItem>> = settings.activeMember.flatMapLatest { m -> dao.observeAll(m) }.map { rows -> rows.map(::toItem) }

    private fun toItem(e: ConsultationEntity) = ConsultationListItem(e.id, e.startedAt, e.endedAt, e.emergency,
        e.summaryEnc?.let { runCatching { json.decodeFromString<ConsultationSummary>(cipher.dec(it)) }.getOrNull() })

    suspend fun start(language: String, engine: String): String {
        val id = UUID.randomUUID().toString()
        dao.upsert(ConsultationEntity(id, System.currentTimeMillis(), null, language, false, engine,
            cipher.enc(json.encodeToString(EngineState())), null, settings.activeMember.first()))
        return id
    }

    suspend fun load(id: String): ConsultationRecord? {
        val e = dao.get(id) ?: return null
        val turns = dao.turns(id).mapNotNull { runCatching { json.decodeFromString<ChatTurn>(cipher.dec(it.payloadEnc)) }.getOrNull() }
        val state = runCatching { json.decodeFromString<EngineState>(cipher.dec(e.stateEnc)) }.getOrDefault(EngineState())
        return ConsultationRecord(toItem(e), e.language, state, turns)
    }

    suspend fun forMember(member: String): List<ConsultationRecord> = dao.forMember(member).mapNotNull { load(it.id) }

    suspend fun appendTurn(consultationId: String, turn: ChatTurn) {
        dao.insertTurn(TurnEntity(turn.id, consultationId, turn.at, turn.role, cipher.enc(json.encodeToString(turn))))
        debug(consultationId, turn.role.uppercase()) { turn.text }
        if (turn.cards != null || turn.classification != null) debug(consultationId, "${turn.role}-meta") {
            json.encodeToString(turn.copy(text = ""))
        }
    }

    suspend fun saveState(consultationId: String, state: EngineState, emergency: Boolean) {
        val e = dao.get(consultationId) ?: return
        dao.upsert(e.copy(stateEnc = cipher.enc(json.encodeToString(state)), emergency = e.emergency || emergency))
        debug(consultationId, if (emergency) "state (EMERGENCY)" else "state") { json.encodeToString(state) }
    }

    /** Running summary while the consultation is open (endedAt stays null). */
    suspend fun updateSummary(consultationId: String, summary: ConsultationSummary) {
        val e = dao.get(consultationId) ?: return
        dao.upsert(e.copy(summaryEnc = cipher.enc(json.encodeToString(summary))))
    }

    suspend fun finish(consultationId: String, summary: ConsultationSummary) {
        val e = dao.get(consultationId) ?: return
        dao.upsert(e.copy(endedAt = System.currentTimeMillis(), summaryEnc = cipher.enc(json.encodeToString(summary))))
        debug(consultationId, "summary") { json.encodeToString(summary) }
    }

    suspend fun delete(id: String) = dao.delete(id)
    suspend fun deleteAll() = dao.deleteAll()

    /** Consultations with no messages are discarded instead of cluttering History. */
    suspend fun discardIfEmpty(id: String) { if (dao.turns(id).isEmpty()) dao.delete(id) }
}

@Serializable
data class EmergencyContact(val name: String = "", val phone: String = "")

@Serializable
data class Profile(
    val name: String = "",
    val ageYears: Int? = null,
    val sex: String? = null,               // female | male | other
    val conditions: List<String> = emptyList(),
    val allergies: List<String> = emptyList(),
    val medications: List<String> = emptyList(),
    val smoking: String? = null,
    val emergencyContact: EmergencyContact = EmergencyContact(),
    val dob: String? = null,               // ISO date — drives the child vaccine schedule
    val lmp: String? = null,               // ISO date of the last period while pregnant — drives the check-ups; null = not pregnant
    val bloodGroup: String? = null,
) {
    /** Age from the date of birth when known (it stays right as time passes), otherwise the age given. */
    fun age(today: LocalDate = LocalDate.now()): Int? =
        dob?.let { runCatching { Period.between(LocalDate.parse(it), today).years }.getOrNull() } ?: ageYears

    fun facts() = ProfileFacts(name.ifBlank { null }, age(), sex, conditions, medications, allergies, smoking)
}

/** A person in the family list. */
data class Member(val id: String, val relation: String, val profile: Profile) {
    val isSelf: Boolean get() = id == SELF
}

data class PendingSuggestion(val id: Long, val kind: String, val value: String)

/**
 * Family profiles. "self" is the account holder; others are family members whose consultations, reminders,
 * check-ins and care schedule are kept separately. [profile] / [current] are the person currently selected.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class ProfileRepository @Inject constructor(
    private val db: SushrutDatabase,
    private val cipher: TextCipher,
    private val settings: SettingsRepository,
) {
    private val dao get() = db.members()

    val activeMemberId: Flow<String> = settings.activeMember

    /** Everyone on this phone; the account holder is always first, even before their profile is saved. */
    val members: Flow<List<Member>> = dao.observeAll().map { rows ->
        val all = rows.map(::toMember)
        (all.firstOrNull { it.isSelf } ?: Member(SELF, SELF, Profile())).let { self -> listOf(self) + all.filterNot { it.isSelf } }
    }

    val profile: Flow<Profile> = settings.activeMember.flatMapLatest { id -> dao.observe(id) }.map { decode(it) }
    val active: Flow<Member> = settings.activeMember.flatMapLatest { id -> dao.observe(id).map { it?.let(::toMember) ?: Member(id, if (id == SELF) SELF else "relative", Profile()) } }

    val suggestions: Flow<List<PendingSuggestion>> = settings.activeMember.flatMapLatest { dao.observeSuggestions(it) }.map { rows ->
        rows.mapNotNull { r -> runCatching { PendingSuggestion(r.id, r.kind, cipher.dec(r.valueEnc)) }.getOrNull() }
    }

    private fun decode(e: MemberEntity?) = e?.let { runCatching { json.decodeFromString<Profile>(cipher.dec(it.payloadEnc)) }.getOrNull() } ?: Profile()
    private fun toMember(e: MemberEntity) = Member(e.id, e.relation, decode(e))

    suspend fun current(): Profile = decode(dao.get(settings.activeMember.first()))
    suspend fun activeId(): String = settings.activeMember.first()

    suspend fun save(p: Profile) {
        val id = activeId()
        val existing = dao.get(id)
        dao.upsert(MemberEntity(id, existing?.relation ?: SELF, cipher.enc(json.encodeToString(p)), existing?.createdAt ?: System.currentTimeMillis()))
    }

    /** Adds a family member and makes them the selected person. */
    suspend fun addMember(relation: String, profile: Profile): String {
        val id = UUID.randomUUID().toString()
        dao.upsert(MemberEntity(id, relation, cipher.enc(json.encodeToString(profile)), System.currentTimeMillis()))
        settings.setActiveMember(id)
        return id
    }

    suspend fun switchTo(id: String) = settings.setActiveMember(id)

    /** Removes a family member and everything kept for them on this phone. The account holder can't be removed. */
    suspend fun removeMember(id: String) {
        if (id == SELF) return
        db.consultations().deleteMember(id); dao.deleteSuggestions(id); db.reminders().deleteMember(id)
        db.checkins().deleteMember(id); db.care().deleteMember(id); db.records().deleteMember(id); dao.delete(id)
        if (settings.activeMember.first() == id) settings.setActiveMember(SELF)
    }

    /** Adds suggestions the user has not already been offered (for the selected person). */
    suspend fun offer(items: List<ProfileSuggestion>, consultationId: String?) {
        if (items.isEmpty()) return
        val member = activeId()
        val existing = dao.suggestions(member).mapNotNull { runCatching { it.kind to cipher.dec(it.valueEnc).lowercase() }.getOrNull() }.toSet()
        items.filter { (it.kind to it.value.lowercase()) !in existing }.forEach {
            dao.insertSuggestion(SuggestionEntity(kind = it.kind, valueEnc = cipher.enc(it.value), createdAt = System.currentTimeMillis(),
                consultationId = consultationId, memberId = member))
        }
    }

    suspend fun accept(s: PendingSuggestion) {
        val p = current()
        val n = when (s.kind) {
            "age" -> p.copy(ageYears = s.value.toIntOrNull() ?: p.ageYears)
            "sex" -> p.copy(sex = s.value)
            "condition" -> p.copy(conditions = (p.conditions + s.value).distinct())
            "medication" -> p.copy(medications = (p.medications + s.value).distinct())
            "allergy" -> p.copy(allergies = (p.allergies + s.value).distinct())
            else -> p
        }
        save(n)
        dao.deleteSuggestion(s.id)
    }

    suspend fun dismiss(s: PendingSuggestion) = dao.deleteSuggestion(s.id)

    suspend fun deleteAll() { dao.deleteAll(); dao.deleteAllSuggestions(); settings.setActiveMember(SELF) }
}

/** All member rows, with an empty account-holder row first when "self" has never saved a profile. */
internal suspend fun SushrutDatabase.membersWithSelf(cipher: TextCipher): List<MemberEntity> {
    val rows = members().all()
    return if (rows.any { it.id == SELF }) rows
    else listOf(MemberEntity(SELF, SELF, cipher.enc(json.encodeToString(Profile())), 0)) + rows
}

/** Everything the user's device holds, as readable JSON (Settings → Export my data). */
@Singleton
class DataExporter @Inject constructor(
    private val consultations: ConsultationRepository,
    private val db: SushrutDatabase,
    private val cipher: TextCipher,
) {
    @Serializable private data class Export(val exportedAt: Long, val members: List<ExportedMember>)
    @Serializable private data class ExportedMember(val id: String, val relation: String, val profile: Profile,
                                                    val consultations: List<ExportedConsultation>)
    @Serializable private data class ExportedConsultation(val id: String, val startedAt: Long, val endedAt: Long?,
                                                          val summary: ConsultationSummary?, val turns: List<ChatTurn>)

    suspend fun exportJson(): String {
        val members = db.membersWithSelf(cipher).map { m ->
            val p = runCatching { json.decodeFromString<Profile>(cipher.dec(m.payloadEnc)) }.getOrDefault(Profile())
            ExportedMember(m.id, m.relation, p, consultations.forMember(m.id).map {
                ExportedConsultation(it.item.id, it.item.startedAt, it.item.endedAt, it.item.summary, it.turns)
            })
        }
        return Json { prettyPrint = true; encodeDefaults = true }.encodeToString(Export(System.currentTimeMillis(), members))
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides @Singleton
    fun database(@ApplicationContext ctx: Context): SushrutDatabase =
        Room.databaseBuilder(ctx, SushrutDatabase::class.java, "sushrut.db")
            .addMigrations(SushrutDatabase.MIGRATION_1_2, SushrutDatabase.MIGRATION_2_3)
            .build()

    @Provides @Singleton
    fun cipher(k: KeystoreCipher): TextCipher = k
}

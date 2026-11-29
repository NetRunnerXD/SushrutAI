package ai.sushrut.data

import ai.sushrut.clinical.CareSchedule
import ai.sushrut.clinical.CareStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

// ------------------------------------------------------------------------------------------------ reminders
@Serializable
data class ReminderDetails(val medicine: String, val dose: String = "", val notes: String = "")

data class Reminder(
    val id: Long,
    val memberId: String,
    val details: ReminderDetails,
    val times: List<LocalTime>,
    val startDay: LocalDate,
    val endDay: LocalDate?,
    val active: Boolean,
) {
    /** Scheduled dose times on [day] (empty outside the start/end dates or when paused). */
    fun dosesOn(day: LocalDate): List<LocalDateTime> =
        if (!active || day.isBefore(startDay) || (endDay != null && day.isAfter(endDay))) emptyList()
        else times.sorted().map { day.atTime(it) }

    /** The next dose after [now], looking up to a week ahead. */
    fun nextDose(now: LocalDateTime): LocalDateTime? =
        (0L..7L).asSequence().flatMap { dosesOn(now.toLocalDate().plusDays(it)).asSequence() }.firstOrNull { it.isAfter(now) }
}

data class DoseLog(val reminderId: Long, val scheduledAt: Long, val status: String, val at: Long)

object Times {
    fun parse(s: String): List<LocalTime> = s.split(',').mapNotNull { runCatching { LocalTime.parse(it.trim()) }.getOrNull() }.distinct().sorted()
    fun format(t: List<LocalTime>): String = t.distinct().sorted().joinToString(",") { "%02d:%02d".format(it.hour, it.minute) }
    fun epoch(t: LocalDateTime): Long = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}

/** Medicine reminders (the website's iCalendar reminders, as phone notifications — see app/reminders). */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class ReminderRepository @Inject constructor(private val db: SushrutDatabase, private val cipher: TextCipher, private val settings: SettingsRepository) {
    private val dao get() = db.reminders()

    val reminders: Flow<List<Reminder>> = settings.activeMember.flatMapLatest { dao.observe(it) }.map { rows -> rows.mapNotNull(::toReminder) }

    /** Doses answered in the last 2 days (taken / skipped), for "today" ticks and adherence. */
    val recentLog: Flow<List<DoseLog>> = settings.activeMember.flatMapLatest {
        dao.observeLog(it, System.currentTimeMillis() - 2 * 86_400_000L)
    }.map { rows -> rows.map { DoseLog(it.reminderId, it.scheduledAt, it.status, it.at) } }

    private fun toReminder(e: ReminderEntity): Reminder? = runCatching {
        Reminder(e.id, e.memberId, json.decodeFromString<ReminderDetails>(cipher.dec(e.payloadEnc)), Times.parse(e.times),
            LocalDate.parse(e.startDay), e.endDay?.let(LocalDate::parse), e.active)
    }.getOrNull()

    suspend fun allActive(): List<Reminder> = dao.activeAll().mapNotNull(::toReminder)
    suspend fun get(id: Long): Reminder? = dao.get(id)?.let(::toReminder)

    suspend fun add(details: ReminderDetails, times: List<LocalTime>, days: Int?): Long {
        val start = LocalDate.now()
        return dao.insert(ReminderEntity(memberId = settings.activeMember.first(), payloadEnc = cipher.enc(json.encodeToString(details)),
            times = Times.format(times), startDay = start.toString(), endDay = days?.let { start.plusDays(it - 1L).toString() }, active = true))
    }

    suspend fun setActive(id: Long, active: Boolean) { dao.get(id)?.let { dao.upsert(it.copy(active = active)) } }
    suspend fun delete(id: Long) = dao.delete(id)

    suspend fun record(reminderId: Long, scheduledAt: Long, status: String) {
        val r = dao.get(reminderId) ?: return
        dao.log(DoseLogEntity(reminderId = reminderId, memberId = r.memberId, scheduledAt = scheduledAt, status = status, at = System.currentTimeMillis()))
    }

    suspend fun deleteAll() = dao.deleteAll()
}

// ------------------------------------------------------------------------------------------------ check-ins
/** One daily check-in: how the person feels (1 bad … 5 great), optional measured values and a note. */
@Serializable
data class CheckinDetails(
    val feeling: Int,
    val note: String = "",
    val temperatureF: Double? = null,
    val systolic: Int? = null,
    val diastolic: Int? = null,
    val sugarMgDl: Int? = null,
    val weightKg: Double? = null,
)

data class Checkin(val id: Long, val day: LocalDate, val at: Long, val details: CheckinDetails)

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class CheckinRepository @Inject constructor(private val db: SushrutDatabase, private val cipher: TextCipher, private val settings: SettingsRepository) {
    private val dao get() = db.checkins()

    val checkins: Flow<List<Checkin>> = settings.activeMember.flatMapLatest { dao.observe(it) }.map { rows -> rows.mapNotNull(::toCheckin) }

    private fun toCheckin(e: CheckinEntity) = runCatching {
        Checkin(e.id, LocalDate.parse(e.day), e.at, json.decodeFromString<CheckinDetails>(cipher.dec(e.payloadEnc)))
    }.getOrNull()

    suspend fun forMember(member: String): List<Checkin> = dao.all(member).mapNotNull(::toCheckin)

    suspend fun add(d: CheckinDetails) {
        dao.insert(CheckinEntity(memberId = settings.activeMember.first(), day = LocalDate.now().toString(), at = System.currentTimeMillis(),
            payloadEnc = cipher.enc(json.encodeToString(d))))
    }

    suspend fun delete(id: Long) = dao.delete(id)
    suspend fun deleteAll() = dao.deleteAll()
}

// ------------------------------------------------------------------------------------------------ care schedule
/** The selected person's vaccines (child, from date of birth) and pregnancy check-ups (from the last period). */
data class CarePlan(
    val child: List<CareStatus>?,      // null: not a child or no date of birth
    val pregnancy: List<CareStatus>?,  // null: not pregnant
    val pregnancyWeeks: Int?,
    val dueDate: LocalDate?,
    val hasDob: Boolean,
) {
    /** What needs attention now (due, overdue, soon) — shown on Home. */
    val attention: List<CareStatus> get() = (child.orEmpty() + pregnancy.orEmpty()).filter { it.status in setOf("overdue", "due", "soon") }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class CareRepository @Inject constructor(private val db: SushrutDatabase, private val profiles: ProfileRepository, private val settings: SettingsRepository) {
    private val dao get() = db.care()

    val plan: Flow<CarePlan> = combine(profiles.profile, settings.activeMember.flatMapLatest { dao.observe(it) }) { p, done ->
        build(p, done.associate { it.code to LocalDate.parse(it.doneOn) }, LocalDate.now())
    }

    companion object {
        fun build(p: Profile, done: Map<String, LocalDate>, today: LocalDate): CarePlan {
            val dob = p.dob?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val child = dob?.takeIf { CareSchedule.isChild(it, today) }?.let { CareSchedule.child(it, today, done) }
            val lmp = p.lmp?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val weeks = lmp?.let { CareSchedule.pregnancyWeeks(it, today) }?.takeIf { it in 0..44 }
            val preg = if (weeks != null && lmp != null) CareSchedule.pregnancy(lmp, today, done) else null
            return CarePlan(child, preg, weeks, if (weeks != null) lmp?.let(CareSchedule::dueDate) else null, dob != null)
        }
    }

    suspend fun markDone(code: String, on: LocalDate = LocalDate.now()) = dao.upsert(CareDoneEntity(settings.activeMember.first(), code, on.toString()))
    suspend fun undo(code: String) = dao.undo(settings.activeMember.first(), code)
    suspend fun deleteAll() = dao.deleteAll()
}

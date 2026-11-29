package ai.sushrut.app.reminders

import ai.sushrut.app.MainActivity
import ai.sushrut.app.R
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.Reminder
import ai.sushrut.data.ReminderRepository
import ai.sushrut.data.SELF
import ai.sushrut.data.SettingsRepository
import ai.sushrut.data.Times
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One alarm per reminder, always set for its next dose; when it rings the next one is set. Alarms are
 * inexact-while-idle (no special exact-alarm permission), so a dose may ring a few minutes late in Doze.
 */
@Singleton
class ReminderScheduler @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val reminders: ReminderRepository,
) {
    private val alarms get() = ctx.getSystemService(AlarmManager::class.java)

    private fun pending(id: Long, at: Long, create: Boolean): PendingIntent? =
        PendingIntent.getBroadcast(ctx, id.toInt(),
            Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_RING).putExtra(EXTRA_ID, id).putExtra(EXTRA_AT, at),
            PendingIntent.FLAG_IMMUTABLE or if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE)

    fun schedule(r: Reminder, after: LocalDateTime = LocalDateTime.now()) {
        cancel(r.id)
        val next = r.nextDose(after) ?: return
        val at = Times.epoch(next)
        val pi = pending(r.id, at, create = true) ?: return
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    fun cancel(id: Long) { pending(id, 0, create = false)?.let { alarms.cancel(it); it.cancel() } }

    suspend fun rescheduleAll() = reminders.allActive().forEach { schedule(it) }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReminderDeps {
    fun reminders(): ReminderRepository
    fun profiles(): ProfileRepository
    fun settings(): SettingsRepository
    fun scheduler(): ReminderScheduler
}

private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

private fun deps(ctx: Context) = EntryPointAccessors.fromApplication(ctx.applicationContext, ReminderDeps::class.java)

/** Runs [block] off the main thread while keeping the receiver alive. */
private fun BroadcastReceiver.async(block: suspend () -> Unit) {
    val result = goAsync()
    receiverScope.launch { try { block() } finally { result.finish() } }
}

const val ACTION_RING = "ai.sushrut.app.reminder.RING"
const val ACTION_TAKEN = "ai.sushrut.app.reminder.TAKEN"
const val ACTION_SKIP = "ai.sushrut.app.reminder.SKIP"
const val EXTRA_ID = "id"
const val EXTRA_AT = "at"
const val REMINDER_CHANNEL = "reminders"

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, -1); val at = intent.getLongExtra(EXTRA_AT, 0)
        if (id < 0) return
        val d = deps(context)
        when (intent.action) {
            ACTION_RING -> async {
                val r = d.reminders().get(id) ?: return@async
                if (!r.active) return@async
                val s = d.settings().settings.first()
                // For a family member, say whose medicine it is
                val forName = if (r.memberId == SELF) null
                    else d.profiles().members.first().firstOrNull { it.id == r.memberId }?.profile?.name?.ifBlank { null }
                if (s.notifications) notify(context, s.language, r, at, forName)
                d.scheduler().schedule(r, LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault()))
            }
            ACTION_TAKEN, ACTION_SKIP -> async {
                d.reminders().record(id, at, if (intent.action == ACTION_TAKEN) "taken" else "skipped")
                NotificationManagerCompat.from(context).cancel(id.toInt())
            }
        }
    }

    private fun notify(base: Context, language: String, r: Reminder, at: Long, forName: String?) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(base, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val ctx = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) })
        ensureChannel(ctx)
        fun action(a: String, req: Int) = PendingIntent.getBroadcast(ctx, req,
            Intent(ctx, ReminderReceiver::class.java).setAction(a).putExtra(EXTRA_ID, r.id).putExtra(EXTRA_AT, at), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.forLanguageTag(language))
            .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
        val dose = listOf(r.details.dose, time).filter { it.isNotBlank() }.joinToString(" · ")
        val text = if (!forName.isNullOrBlank()) ctx.getString(R.string.med_notify_for, dose, forName) else dose
        val n = NotificationCompat.Builder(ctx, REMINDER_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(ctx.getString(R.string.med_notify_title, r.details.medicine))
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, ctx.getString(R.string.med_taken), action(ACTION_TAKEN, (r.id * 2).toInt() + 1_000_000))
            .addAction(0, ctx.getString(R.string.med_skip), action(ACTION_SKIP, (r.id * 2 + 1).toInt() + 1_000_000))
            .build()
        NotificationManagerCompat.from(ctx).notify(r.id.toInt(), n)
    }
}

fun ensureChannel(ctx: Context) {
    if (Build.VERSION.SDK_INT >= 26) ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(REMINDER_CHANNEL, ctx.getString(R.string.med_channel), NotificationManager.IMPORTANCE_HIGH))
}

/** Alarms are lost on restart and when the clock or time zone changes; set them again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        async { deps(context).scheduler().rescheduleAll() }
    }
}

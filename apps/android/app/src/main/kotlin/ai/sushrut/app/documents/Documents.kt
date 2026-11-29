package ai.sushrut.app.documents

import ai.sushrut.app.R
import ai.sushrut.data.ConsultationListItem
import ai.sushrut.data.ConsultationRecord
import ai.sushrut.data.Profile
import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The patient-facing documents: a visit summary to show a doctor, and a wallet-style health card. */
object Documents {
    private fun date(ctx: Context, millis: Long): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale(ctx))
            .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

    private fun locale(ctx: Context): Locale = ctx.resources.configuration.locales[0]

    private fun sex(ctx: Context, s: String?) = when (s) {
        "female" -> ctx.getString(R.string.sex_female); "male" -> ctx.getString(R.string.sex_male)
        "other" -> ctx.getString(R.string.sex_other); else -> null
    }

    private fun ageSex(ctx: Context, p: Profile) = listOfNotNull(p.age()?.toString(), sex(ctx, p.sex)).joinToString(" / ").ifEmpty { "—" }

    private fun PdfWriter.patient(ctx: Context, p: Profile) {
        row(ctx.getString(R.string.pdf_patient), p.name.ifBlank { "—" })
        row(ctx.getString(R.string.pdf_age_sex), ageSex(ctx, p))
        p.bloodGroup?.let { row(ctx.getString(R.string.pdf_blood), it) }
    }

    private fun PdfWriter.facts(ctx: Context, p: Profile) {
        val none = ctx.getString(R.string.pdf_none)
        heading(ctx.getString(R.string.profile_conditions)); bullets(p.conditions, none)
        heading(ctx.getString(R.string.profile_allergies)); bullets(p.allergies, none)
        heading(ctx.getString(R.string.profile_medications)); bullets(p.medications, none)
    }

    fun visitSummary(ctx: Context, rec: ConsultationRecord, p: Profile): File {
        val s = rec.item.summary
        val w = PdfWriter(ctx.getString(R.string.pdf_footer))
            .title(ctx.getString(R.string.pdf_summary_title), "${ctx.getString(R.string.app_name)} · ${date(ctx, rec.item.startedAt)}")
        w.patient(ctx, p)
        if (s != null) {
            if (s.emergency) w.paragraph("⚠ " + ctx.getString(R.string.card_emergency))
            w.heading(ctx.getString(R.string.summary_symptoms))
            w.bullets(s.symptoms.map { listOfNotNull(it.label, it.detail, it.severity).joinToString(" — ") }, ctx.getString(R.string.pdf_none))
            s.doctor?.let { d ->
                w.heading(ctx.getString(R.string.summary_doctor))
                val q = s.qualification?.takeIf { it !in d }   // the doctor line often already names the qualification
                w.paragraph(listOfNotNull(d, q, s.timing).joinToString(" · "))
            }
            if (s.tests.isNotEmpty()) { w.heading(ctx.getString(R.string.summary_tests)); w.bullets(s.tests, "") }
            if (s.text.isNotBlank()) { w.heading(ctx.getString(R.string.summary_title)); w.paragraph(s.text) }
        }
        w.facts(ctx, p)
        if (rec.turns.isNotEmpty()) {
            w.heading(ctx.getString(R.string.pdf_conversation))
            val you = ctx.getString(R.string.you); val ai = ctx.getString(R.string.app_name)
            rec.turns.forEach { t -> w.paragraph("${if (t.role == "user") you else ai}: ${t.text}", small = t.role != "user") }
        }
        return w.save(ctx, "visit-summary-${rec.item.id.take(8)}.pdf")
    }

    fun healthCard(ctx: Context, p: Profile, recent: List<ConsultationListItem>): File {
        val w = PdfWriter(ctx.getString(R.string.pdf_footer))
            .title(ctx.getString(R.string.pdf_health_card), ctx.getString(R.string.app_name))
        w.patient(ctx, p)
        p.dob?.let { w.row(ctx.getString(R.string.dob).substringBefore(" ("), it) }
        if (p.emergencyContact.phone.isNotBlank())
            w.row(ctx.getString(R.string.profile_emergency_contact), listOf(p.emergencyContact.name, p.emergencyContact.phone).filter { it.isNotBlank() }.joinToString(" · "))
        w.facts(ctx, p)
        val done = recent.filter { it.summary != null }.take(5)
        if (done.isNotEmpty()) {
            w.heading(ctx.getString(R.string.pdf_recent))
            done.forEach { c ->
                val s = c.summary!!
                w.paragraph(date(ctx, c.startedAt) + " — " + (s.symptoms.joinToString { it.label }.ifEmpty { "—" }) +
                    (s.doctor?.let { " → $it" } ?: ""))
            }
        }
        return w.save(ctx, "health-card.pdf")
    }
}

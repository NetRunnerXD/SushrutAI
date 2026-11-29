package ai.sushrut.app.ui.history

import ai.sushrut.app.R
import ai.sushrut.app.ui.common.BackButton
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.consultation.SummaryCardView
import ai.sushrut.app.ui.consultation.turnItems
import ai.sushrut.data.ConsultationListItem
import ai.sushrut.data.ConsultationRecord
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import ai.sushrut.app.ui.common.sharedHero
import ai.sushrut.designsystem.rise
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ai.sushrut.app.documents.Documents
import ai.sushrut.app.documents.shareFile
import ai.sushrut.app.ui.common.Field
import ai.sushrut.data.ProfileRepository
import android.content.Context
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@HiltViewModel
@OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HistoryViewModel @Inject constructor(private val repo: ConsultationRepository, private val profiles: ProfileRepository) : ViewModel() {
    val query = MutableStateFlow("")

    /** Matches the summary (symptoms, doctor, tests) and everything said in the consultation. */
    val items = combine(repo.all, query.debounce(200)) { all, q -> all to q.trim() }.mapLatest { (all, q) ->
        if (q.isEmpty()) all else {
            val text = repo.forMember(profiles.activeId()).associate { r -> r.item.id to r.turns.joinToString("\n") { it.text } }
            all.filter { c ->
                val s = c.summary
                listOfNotNull(s?.text, s?.doctor, s?.qualification, text[c.id]).plus(s?.symptoms?.map { it.label }.orEmpty()).plus(s?.tests.orEmpty())
                    .any { it.contains(q, ignoreCase = true) }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun deleteAll() = viewModelScope.launch { repo.deleteAll() }
}

@HiltViewModel
class HistoryDetailViewModel @Inject constructor(savedState: SavedStateHandle, private val repo: ConsultationRepository,
                                                 private val profiles: ProfileRepository) : ViewModel() {
    private val id: String = checkNotNull(savedState["id"])
    val record = MutableStateFlow<ConsultationRecord?>(null)
    init { viewModelScope.launch { record.value = repo.load(id) } }
    fun delete(then: () -> Unit) = viewModelScope.launch { repo.delete(id); then() }

    fun share(ctx: Context, title: String) = viewModelScope.launch {
        val r = record.value ?: return@launch
        shareFile(ctx, Documents.visitSummary(ctx, r, profiles.current()), "application/pdf", title)
    }
}

@Composable
fun HistoryScreen(onBack: () -> Unit, onOpen: (String) -> Unit, vm: HistoryViewModel = hiltViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    ScreenScaffold(stringResource(R.string.nav_history), onBack, heroKey = "hero-history", actions = {
        if (!items.isNullOrEmpty() && query.isBlank()) TextButton(onClick = { confirm = true }) {
            Text(stringResource(R.string.history_delete_all), color = Sushrut.colors.danger, style = Sushrut.type.labelLarge)
        }
    }) {
        // Shimmer placeholders until the encrypted records are read
        val list = items ?: run { repeat(3) { ai.sushrut.designsystem.SkeletonCard(lines = 2) }; return@ScreenScaffold }
        if (list.isNotEmpty() || query.isNotBlank()) Field(query, { vm.query.value = it }, stringResource(R.string.history_search))
        if (list.isEmpty()) {
            if (query.isBlank()) ai.sushrut.designsystem.StatusView(Icons.Filled.History, stringResource(R.string.history_empty_title),
                stringResource(R.string.history_empty_body), accent = Sushrut.colors.info)
            else ai.sushrut.designsystem.StatusView(Icons.Filled.SearchOff, stringResource(R.string.history_no_match, query.trim()), null,
                accent = Sushrut.colors.textMuted)
        }
        list.forEachIndexed { n, it -> ConsultationRow(it, Modifier.rise(n, "hist-${it.id}")) { onOpen(it.id) } }
    }
    if (confirm) ConfirmDialog(stringResource(R.string.history_delete_all_title), stringResource(R.string.history_delete_all_body),
        stringResource(R.string.delete), { confirm = false; vm.deleteAll() }, { confirm = false })
}

/** One consultation in History / on Home: when, how long, what it was about, which doctor. */
@Composable
fun ConsultationRow(item: ConsultationListItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Sushrut.colors
    val s = item.summary
    // Same key on Home, History and the detail screen: the row morphs into the detail's header
    SushrutCard(modifier.fillMaxWidth().sharedHero("consult-${item.id}"), tint = if (item.emergency) c.dangerSoft else null, onClick = onClick,
        accent = if (item.emergency) c.danger else c.accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]   // the app's language, not the phone's
            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(item.startedAt)),
                style = Sushrut.type.labelMedium, color = c.textMuted, modifier = Modifier.weight(1f))
            Text(item.endedAt?.let { stringResource(R.string.history_minutes, maxOf(1, ((it - item.startedAt) / 60_000).toInt())) }
                ?: stringResource(R.string.history_in_progress), style = Sushrut.type.labelMedium, color = c.textMuted)
        }
        val title = s?.symptoms?.joinToString(", ") { it.label }?.ifEmpty { null }
        if (title != null) Text(title, style = Sushrut.type.titleMedium, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        s?.doctor?.let { Text(it, style = Sushrut.type.bodyMedium, color = c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        if (s != null && s.tests.isNotEmpty()) Text(s.tests.joinToString(" · "), style = Sushrut.type.labelMedium, color = c.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (item.emergency) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = c.danger)
            Text(stringResource(R.string.history_emergency), style = Sushrut.type.labelMedium, color = c.danger)
        }
    }
}

@Composable
fun HistoryDetailScreen(onBack: () -> Unit, onContinue: (String) -> Unit, vm: HistoryDetailViewModel = hiltViewModel()) {
    val rec by vm.record.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    val c = Sushrut.colors
    val ctx = LocalContext.current
    val shareTitle = stringResource(R.string.share_with)
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.delete), color = c.danger, style = Sushrut.type.labelLarge) }
        }
        val r = rec ?: return@Column
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            item("head") { ConsultationRow(r.item) {} }
            r.item.summary?.takeIf { r.item.endedAt != null }?.let { s -> item("summary") { SummaryCardView(s, onDone = null) } }
            if (r.turns.isNotEmpty()) item("share") {
                SushrutButton(stringResource(R.string.share_summary), { vm.share(ctx, shareTitle) }, Modifier.fillMaxWidth(),
                    icon = Icons.AutoMirrored.Filled.Send, tone = ButtonTone.SECONDARY)
            }
            if (r.item.endedAt == null) item("continue") {
                SushrutButton(stringResource(R.string.history_continue), { onContinue(r.item.id) }, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
            }
            item("label") { SectionLabel(stringResource(R.string.history_transcript)) }
            turnItems(r.turns, interactive = false, onReply = {})
        }
    }
    if (confirm) ConfirmDialog(stringResource(R.string.history_delete_one_title), stringResource(R.string.history_delete_one_body),
        stringResource(R.string.delete), { confirm = false; vm.delete(onBack) }, { confirm = false })
}

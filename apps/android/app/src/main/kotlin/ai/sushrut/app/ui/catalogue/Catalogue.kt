package ai.sushrut.app.ui.catalogue

import ai.sushrut.ai.AiRouter
import ai.sushrut.ai.Medicine
import ai.sushrut.ai.MedicineAlternatives
import ai.sushrut.ai.ServerResult
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

sealed interface CatalogueState {
    data object Idle : CatalogueState
    data object Loading : CatalogueState
    data class NoServer(val why: String) : CatalogueState
    data class Results(val query: String, val items: List<Medicine>) : CatalogueState
    data class Detail(val medicine: Medicine, val alt: MedicineAlternatives?, val back: Results?) : CatalogueState
    data class Failed(val detail: String) : CatalogueState
}

@HiltViewModel
class CatalogueViewModel @Inject constructor(savedState: SavedStateHandle, private val router: AiRouter) : ViewModel() {
    val initial: String = savedState.get<String>("query").orEmpty()
    val state = MutableStateFlow<CatalogueState>(CatalogueState.Idle)

    fun search(q: String) = viewModelScope.launch {
        val query = q.trim().takeIf { it.length >= 2 } ?: return@launch
        val (server, why) = router.server()
        if (server == null) { state.value = CatalogueState.NoServer(why.orEmpty()); return@launch }
        state.value = CatalogueState.Loading
        state.value = when (val r = server.searchMedicines(query)) {
            is ServerResult.Ok -> CatalogueState.Results(query, r.value)
            is ServerResult.Failed -> CatalogueState.Failed(r.detail)
        }
    }

    fun open(m: Medicine) = viewModelScope.launch {
        val back = state.value as? CatalogueState.Results
        state.value = CatalogueState.Detail(m, null, back)
        val (server, _) = router.server()
        val alt = (server?.alternatives(m.id) as? ServerResult.Ok)?.value
        state.value = CatalogueState.Detail(m, alt ?: MedicineAlternatives(m, emptyList(), emptyList(), emptyList()), back)
    }

    fun back(): Boolean {
        val d = state.value as? CatalogueState.Detail ?: return false
        state.value = d.back ?: CatalogueState.Idle
        return true
    }
}

private fun rupees(v: Double) = String.format(Locale.ROOT, if (v < 10) "%.2f" else "%.0f", v)

@Composable
fun CatalogueScreen(onBack: () -> Unit, vm: CatalogueViewModel = hiltViewModel()) {
    val st by vm.state.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf(vm.initial) }
    val c = Sushrut.colors
    LaunchedEffect(Unit) { if (vm.initial.isNotBlank() && st is CatalogueState.Idle) vm.search(vm.initial) }
    BackHandler(enabled = st is CatalogueState.Detail) { vm.back() }

    ScreenScaffold(stringResource(R.string.cat_title), onBack = { if (!vm.back()) onBack() }) {
        Text(stringResource(R.string.cat_body), style = Sushrut.type.bodyMedium, color = c.textMuted)
        if (st !is CatalogueState.Detail) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Field(q, { q = it }, stringResource(R.string.cat_search), Modifier.weight(1f))
                SushrutButton(stringResource(R.string.search_action), { vm.search(q) }, icon = Icons.Filled.Search, enabled = q.trim().length >= 2)
            }
        }
        when (val s = st) {
            CatalogueState.Idle -> {}
            CatalogueState.Loading -> CircularProgressIndicator(color = c.accent)
            is CatalogueState.NoServer -> SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
                Text(stringResource(R.string.cat_needs_server), style = Sushrut.type.bodyLarge, color = c.text)
            }
            is CatalogueState.Failed -> Text(stringResource(R.string.cat_failed, s.detail), style = Sushrut.type.bodyLarge, color = c.danger)
            is CatalogueState.Results -> {
                if (s.items.isEmpty()) Text(stringResource(R.string.cat_no_results, s.query), style = Sushrut.type.bodyLarge, color = c.textMuted)
                s.items.forEach { m -> MedicineRow(m, null) { vm.open(m) } }
            }
            is CatalogueState.Detail -> {
                MedicineRow(s.medicine, null, null)
                val alt = s.alt
                if (alt == null) CircularProgressIndicator(color = c.accent)
                else {
                    alt.warnings.forEach { w -> SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) { Text(w, style = Sushrut.type.bodyLarge, color = c.text) } }
                    if (alt.narrowTherapeutic.isNotEmpty()) SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) {
                        Text(stringResource(R.string.cat_nti, alt.narrowTherapeutic.joinToString()), style = Sushrut.type.bodyLarge, color = c.text)
                    }
                    SectionLabel(stringResource(R.string.cat_alternatives))
                    val others = alt.alternatives.filter { it.id != s.medicine.id }
                    if (others.isEmpty()) Text(stringResource(R.string.cat_no_alternatives), style = Sushrut.type.bodyMedium, color = c.textMuted)
                    others.forEach { m -> MedicineRow(m, s.medicine.perUnit, null) }
                }
            }
        }
    }
}

@Composable
private fun MedicineRow(m: Medicine, comparedTo: Double?, onClick: (() -> Unit)?) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Column(Modifier.weight(1f)) {
                Text(m.name, style = Sushrut.type.titleMedium, color = c.text)
                if (m.composition.isNotBlank()) Text(m.composition, style = Sushrut.type.bodyMedium, color = c.textMuted)
                Text(listOf(m.manufacturer, m.form, m.pack).filter { it.isNotBlank() }.joinToString(" · "), style = Sushrut.type.labelMedium, color = c.textMuted)
            }
            if (m.janAushadhi) Text(stringResource(R.string.cat_janaushadhi), style = Sushrut.type.labelLarge, color = c.ok,
                modifier = Modifier.background(c.okSoft, RoundedCornerShape(50)).padding(horizontal = Spacing.md, vertical = Spacing.xs))
        }
        val price = listOfNotNull(m.mrp?.let { stringResource(R.string.cat_mrp, rupees(it)) }, m.perUnit?.let { stringResource(R.string.cat_per_unit, rupees(it)) })
        if (price.isNotEmpty()) Text(price.joinToString(" · "), style = Sushrut.type.bodyLarge, color = c.text)
        if (comparedTo != null && m.perUnit != null && m.perUnit!! < comparedTo)
            Text(stringResource(R.string.cat_save, rupees(comparedTo - m.perUnit!!)), style = Sushrut.type.labelLarge, color = c.ok)
    }
}

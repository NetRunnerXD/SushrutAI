package ai.sushrut.app.ui.nearby

import ai.sushrut.ai.AiRouter
import ai.sushrut.ai.findNearbyDirect
import ai.sushrut.ai.Nearby
import ai.sushrut.ai.NearbyStore
import ai.sushrut.ai.Place
import ai.sushrut.ai.ServerResult
import ai.sushrut.app.R
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import kotlin.coroutines.resume

sealed interface NearbyState {
    data object Idle : NearbyState
    data object Loading : NearbyState
    data object NoLocation : NearbyState
    /** [result] may be the list kept from an earlier lookup (savedAt set) while a fresh one could not be had. */
    data class Found(val result: Nearby, val refreshFailed: Boolean = false) : NearbyState
    data class Failed(val detail: String) : NearbyState
}

@HiltViewModel
class NearbyViewModel @Inject constructor(
    private val router: AiRouter,
    private val store: NearbyStore,
) : ViewModel() {
    val state = MutableStateFlow<NearbyState>(NearbyState.Idle)
    /** The place whose number was just handed to the dialler; asked about when the person comes back. */
    val calling = MutableStateFlow<Place?>(null)
    val askConnected = MutableStateFlow<Place?>(null)
    private var started = false

    /** Shows the kept list at once, so there is a number to call before any lookup finishes. */
    fun showSaved() = viewModelScope.launch {
        if (state.value != NearbyState.Idle) return@launch
        withContext(Dispatchers.IO) { store.load() }?.let { if (state.value == NearbyState.Idle) state.value = NearbyState.Found(it) }
    }

    /** Looks up once per visit on its own when location is already allowed; [find] again on a tap. */
    fun autoFind(ctx: Context) {
        if (started || !hasLocation(ctx)) return
        find(ctx)
    }

    fun find(ctx: Context) = viewModelScope.launch {
        started = true
        val saved = (state.value as? NearbyState.Found)?.result ?: withContext(Dispatchers.IO) { store.load() }
        if (saved == null) state.value = NearbyState.Loading
        val loc = approximateLocation(ctx) ?: run {
            state.value = saved?.let { NearbyState.Found(it, refreshFailed = true) } ?: NearbyState.NoLocation; return@launch
        }
        val (server, _) = router.server()
        // with a SushrutAI server, it asks OpenStreetMap (and checks numbers); without one, the phone asks directly
        val r = server?.nearby(loc.latitude, loc.longitude) ?: findNearbyDirect(loc.latitude, loc.longitude)
        val fresh = (r as? ServerResult.Ok)?.value?.takeIf { !it.unavailable }
        state.value = when {
            fresh != null -> {
                withContext(Dispatchers.IO) { store.save(fresh) }
                NearbyState.Found(store.withDeadMarked(fresh))
            }
            saved != null -> NearbyState.Found(saved, refreshFailed = true)
            r is ServerResult.Ok -> NearbyState.Found(r.value)
            else -> NearbyState.Failed((r as ServerResult.Failed).detail)
        }
    }

    fun dialled(p: Place) { calling.value = p }

    /** Back in the app after dialling: ask once whether the call went through. */
    fun resumed() {
        calling.value?.let { askConnected.value = it; calling.value = null }
    }

    fun answer(p: Place, connected: Boolean) = viewModelScope.launch {
        askConnected.value = null
        val dial = p.dial ?: return@launch
        withContext(Dispatchers.IO) { store.markDead(dial, !connected) }
        (state.value as? NearbyState.Found)?.let { state.value = it.copy(result = store.withDeadMarked(it.result)) }
        // the server counts answers from many people; a number several say is dead loses the button for everyone
        router.server().first?.reportNumber(dial, connected)
    }

    private fun hasLocation(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Network (cell / Wi-Fi) location, or the last known one; at most 10 s. Coarse permission only. */
    @SuppressLint("MissingPermission")
    private suspend fun approximateLocation(ctx: Context): Location? {
        if (!hasLocation(ctx)) return null
        val lm = ctx.getSystemService(LocationManager::class.java)
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (Build.VERSION.SDK_INT >= 30) for (p in providers) {
            val l = withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine { cont -> lm.getCurrentLocation(p, null, ctx.mainExecutor) { cont.resume(it) } }
            }
            if (l != null) return l
        }
        return providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }
}

/** Opens the phone's maps app on "hospitals" near wherever it is — nothing goes through SushrutAI. */
fun openMapsForHospitals(ctx: Context) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode("hospital")))) }
}

@Composable
private fun kindLabel(kind: String) = stringResource(when (kind) {
    "ambulance" -> R.string.near_kind_ambulance
    "clinic" -> R.string.near_kind_clinic
    else -> R.string.near_kind_hospital
})

private fun km(d: Double) = String.format(Locale.ROOT, "%.1f", d)

/**
 * The big button at the top of the Emergency screen: call the nearest ambulance station or hospital that has a
 * number. It opens the dialler (the person presses call); 108 and 112 stay right below it.
 */
@Composable
fun NearestCall(vm: NearbyViewModel = hiltViewModel()) {
    val st by vm.state.collectAsStateWithLifecycle()
    val ask by vm.askConnected.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val c = Sushrut.colors
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.find(ctx) }
    LaunchedEffect(Unit) { vm.showSaved(); vm.autoFind(ctx) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.resumed() }

    val best = (st as? NearbyState.Found)?.result?.best
    when {
        best?.dial != null -> {
            SushrutButton(stringResource(R.string.near_call_best, best.name), {
                vm.dialled(best)
                ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${best.dial}")))
            }, Modifier.fillMaxWidth(), Icons.Filled.Call, ButtonTone.DANGER)
            val found = st as NearbyState.Found
            val trust = stringResource(if (best.checked) R.string.near_checked else R.string.near_unchecked)
            val line = listOf(kindLabel(best.kind), stringResource(R.string.near_km, km(best.distanceKm)), best.dial, trust).joinToString(" · ")
            Text(line, style = Sushrut.type.bodyMedium, color = c.textMuted)
            found.result.savedAt?.let { at ->
                val ago = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                Text(stringResource(R.string.near_saved, ago), style = Sushrut.type.labelMedium, color = if (found.refreshFailed) c.warn else c.textMuted)
            }
        }
        st == NearbyState.Loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            CircularProgressIndicator(color = c.accent)
            Text(stringResource(R.string.near_locating), style = Sushrut.type.bodyLarge, color = c.text)
        }
        st == NearbyState.Idle -> SushrutButton(stringResource(R.string.near_find_best), {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) vm.find(ctx)
            else permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }, Modifier.fillMaxWidth(), Icons.Filled.LocalHospital, ButtonTone.SECONDARY)
        st is NearbyState.Found -> Text(stringResource(R.string.near_no_best), style = Sushrut.type.bodyMedium, color = c.textMuted)
        else -> Unit  // no location or lookup failed: the section further down says so; 108 is right below
    }

    ask?.let { p ->
        // resolved here, not inside the dialog (a dialog window would drop the in-app language)
        val title = stringResource(R.string.near_connect_q, p.name)
        val yes = stringResource(R.string.near_connect_yes)
        val no = stringResource(R.string.near_connect_no)
        AlertDialog(
            onDismissRequest = { vm.askConnected.value = null },
            containerColor = c.surfaceRaised, shape = RoundedCornerShape(Radius.xl),
            title = { Text(title, style = Sushrut.type.titleLarge, color = c.text) },
            confirmButton = { TextButton(onClick = { vm.answer(p, true) }) { Text(yes, color = c.text, style = Sushrut.type.labelLarge) } },
            dismissButton = {
                TextButton(onClick = {
                    vm.answer(p, false)
                    ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:108")))
                }) { Text(no, color = c.danger, style = Sushrut.type.labelLarge) }
            },
        )
    }
}

/** Section further down the Emergency screen: the full list, each with Call and Directions. */
@Composable
fun NearbyHospitals(vm: NearbyViewModel = hiltViewModel()) {
    val st by vm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val c = Sushrut.colors
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.find(ctx) }
    fun start() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) vm.find(ctx)
        else permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    SectionLabel(stringResource(R.string.near_title))
    when (val s = st) {
        NearbyState.Idle -> {
            Text(stringResource(R.string.near_body), style = Sushrut.type.bodyMedium, color = c.textMuted)
            SushrutButton(stringResource(R.string.near_find), ::start, Modifier.fillMaxWidth(), icon = Icons.Filled.LocalHospital, tone = ButtonTone.SECONDARY)
        }
        NearbyState.Loading -> Text(stringResource(R.string.near_locating), style = Sushrut.type.bodyMedium, color = c.textMuted)
        NearbyState.NoLocation -> Text(stringResource(R.string.near_no_location), style = Sushrut.type.bodyLarge, color = c.text)
        is NearbyState.Failed -> Text(stringResource(R.string.near_failed, s.detail), style = Sushrut.type.bodyLarge, color = c.danger)
        is NearbyState.Found -> {
            if (s.refreshFailed) Text(stringResource(R.string.near_unavailable), style = Sushrut.type.bodyMedium, color = c.warn)
            if (s.result.places.isEmpty()) Text(stringResource(if (s.result.unavailable) R.string.near_unavailable else R.string.near_none),
                style = Sushrut.type.bodyLarge, color = if (s.result.unavailable) c.warn else c.textMuted)
            s.result.places.forEach { p ->
                SushrutCard(Modifier.fillMaxWidth()) {
                    Text(p.name, style = Sushrut.type.titleMedium, color = c.text)
                    Text(listOfNotNull(kindLabel(p.kind), stringResource(R.string.near_km, km(p.distanceKm)),
                        if (p.emergencyDept) stringResource(R.string.near_emergency) else null, p.address).joinToString(" · "),
                        style = Sushrut.type.bodyMedium, color = if (p.emergencyDept) c.danger else c.textMuted)
                    when {
                        p.reportedDead -> Text(stringResource(R.string.near_dead), style = Sushrut.type.labelMedium, color = c.warn)
                        p.dial != null && p.checked -> Text(stringResource(R.string.near_checked), style = Sushrut.type.labelMedium, color = c.textMuted)
                        p.phone != null && p.dial == null -> Text(stringResource(R.string.near_not_dialable, p.phone!!), style = Sushrut.type.labelMedium, color = c.textMuted)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        p.dial?.let { d ->
                            SushrutButton(stringResource(R.string.near_call), {
                                vm.dialled(p)
                                ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$d")))
                            }, Modifier.weight(1f), icon = Icons.Filled.Call)
                        }
                        SushrutButton(stringResource(R.string.near_directions), {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(p.name)})"))) }
                        }, Modifier.weight(1f), icon = Icons.Filled.Directions, tone = ButtonTone.SECONDARY)
                    }
                }
            }
            if (s.result.note.isNotBlank()) Text(s.result.note, style = Sushrut.type.labelMedium, color = c.textMuted)
        }
    }
    SushrutButton(stringResource(R.string.near_maps), { openMapsForHospitals(ctx) }, Modifier.fillMaxWidth(), icon = Icons.Filled.Map, tone = ButtonTone.QUIET)
}

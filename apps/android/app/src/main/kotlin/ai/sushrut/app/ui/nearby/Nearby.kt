package ai.sushrut.app.ui.nearby

import ai.sushrut.ai.AiRouter
import ai.sushrut.ai.Nearby
import ai.sushrut.ai.ServerResult
import ai.sushrut.app.R
import ai.sushrut.designsystem.ButtonTone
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import kotlin.coroutines.resume

sealed interface NearbyState {
    data object Idle : NearbyState
    data object Loading : NearbyState
    data object NoLocation : NearbyState
    data class NoServer(val why: String) : NearbyState
    data class Found(val result: Nearby) : NearbyState
    data class Failed(val detail: String) : NearbyState
}

@HiltViewModel
class NearbyViewModel @Inject constructor(private val router: AiRouter) : ViewModel() {
    val state = MutableStateFlow<NearbyState>(NearbyState.Idle)

    fun find(ctx: Context) = viewModelScope.launch {
        val (server, why) = router.server()
        if (server == null) { state.value = NearbyState.NoServer(why.orEmpty()); return@launch }
        state.value = NearbyState.Loading
        val loc = approximateLocation(ctx) ?: run { state.value = NearbyState.NoLocation; return@launch }
        state.value = when (val r = server.nearby(loc.latitude, loc.longitude)) {
            is ServerResult.Ok -> NearbyState.Found(r.value)
            is ServerResult.Failed -> NearbyState.Failed(r.detail)
        }
    }

    /** Network (cell / Wi-Fi) location, or the last known one; at most 10 s. Coarse permission only. */
    @SuppressLint("MissingPermission")
    private suspend fun approximateLocation(ctx: Context): Location? {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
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

/** Section for the Emergency screen. */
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
        NearbyState.Loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            CircularProgressIndicator(color = c.accent)
            Text(stringResource(R.string.near_locating), style = Sushrut.type.bodyLarge, color = c.text)
        }
        NearbyState.NoLocation -> Text(stringResource(R.string.near_no_location), style = Sushrut.type.bodyLarge, color = c.text)
        is NearbyState.NoServer -> Text(stringResource(R.string.cat_needs_server), style = Sushrut.type.bodyMedium, color = c.textMuted)
        is NearbyState.Failed -> Text(stringResource(R.string.near_failed, s.detail), style = Sushrut.type.bodyLarge, color = c.danger)
        is NearbyState.Found -> {
            if (s.result.places.isEmpty()) Text(stringResource(if (s.result.unavailable) R.string.near_unavailable else R.string.near_none),
                style = Sushrut.type.bodyLarge, color = if (s.result.unavailable) c.warn else c.textMuted)
            s.result.places.forEach { p ->
                SushrutCard(Modifier.fillMaxWidth()) {
                    Text(p.name, style = Sushrut.type.titleMedium, color = c.text)
                    Text(listOfNotNull(p.distanceKm?.let { stringResource(R.string.near_km, String.format(Locale.ROOT, "%.1f", it)) },
                        if (p.emergencyDept) stringResource(R.string.near_emergency) else null, p.address).joinToString(" · "),
                        style = Sushrut.type.bodyMedium, color = if (p.emergencyDept) c.danger else c.textMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        p.phone?.let { ph ->
                            SushrutButton(stringResource(R.string.near_call), { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$ph"))) },
                                Modifier.weight(1f), icon = Icons.Filled.Call)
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

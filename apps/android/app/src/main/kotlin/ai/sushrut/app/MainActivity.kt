package ai.sushrut.app

import ai.sushrut.app.navigation.SushrutNavHost
import ai.sushrut.data.AppSettings
import ai.sushrut.data.SettingsRepository
import ai.sushrut.data.ThemeChoice
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutTheme
import ai.sushrut.designsystem.ThemeMode
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.util.Locale
import javax.inject.Inject
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen

@HiltViewModel
class AppViewModel @Inject constructor(repo: SettingsRepository) : ViewModel() {
    /** null until DataStore has been read once, so the first frame never shows the wrong screen or language. */
    val settings: StateFlow<AppSettings?> = repo.settings.map<AppSettings, AppSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val pendingConsultation = MutableStateFlow<Pair<Long, String?>?>(null)

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_CONSULTATION, false) == true) {
            val id = intent.getStringExtra(EXTRA_OPEN_CONSULTATION_ID)
            pendingConsultation.value = System.nanoTime() to id
            intent.removeExtra(EXTRA_OPEN_CONSULTATION)
            intent.removeExtra(EXTRA_OPEN_CONSULTATION_ID)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The logo mark shows until settings are read (first frame is the right screen in the right theme), then it
        // hands off to the orb: the mark settles and dissolves into the glow while the splash fades onto the app,
        // whose orb is already breathing underneath
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        splash.setKeepOnScreenCondition { vm.settings.value == null }
        splash.setOnExitAnimationListener { screen ->
            val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
            // core-splashscreen 1.0.1 reads iconView with !!, but Android 17 on this phone hands over a
            // splash with no icon view. Touching it crashed every launch. Fade the splash either way.
            val icon = runCatching { screen.iconView }.getOrNull()
            icon?.animate()?.scaleX(0.42f)?.scaleY(0.42f)?.alpha(0f)?.setDuration(460)?.setInterpolator(ease)?.start()
            screen.view.animate().alpha(0f).setStartDelay(if (icon == null) 0L else 140L).setDuration(380)
                .setInterpolator(ease).withEndAction { screen.remove() }.start()
        }
        // Fully transparent system bars, also with 3-button navigation: the app draws its own scrim behind the tab bar
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent {
            val s by vm.settings.collectAsStateWithLifecycle()
            val settings = s
            if (settings == null) {
                SushrutTheme { Box(Modifier.fillMaxSize().background(Sushrut.colors.background)) }
            } else {
                Localized(settings.language) {
                    SushrutTheme(
                        mode = when (settings.theme) {
                            ThemeChoice.SYSTEM -> ThemeMode.SYSTEM; ThemeChoice.LIGHT -> ThemeMode.LIGHT
                            ThemeChoice.DARK -> ThemeMode.DARK; ThemeChoice.HIGH_CONTRAST -> ThemeMode.HIGH_CONTRAST
                        },
                        palette = settings.palette.toPalette(),
                        orbStyle = if (settings.orb == ai.sushrut.data.OrbChoice.CLASSIC) ai.sushrut.designsystem.OrbStyle.CLASSIC else ai.sushrut.designsystem.OrbStyle.NEURAL,
                        textScale = settings.effectiveTextScale,
                        reducedMotion = settings.reducedMotion,
                    ) {
                        // Light system-bar icons on Midnight, dark ones on the light themes
                        val dark = Sushrut.colors.isDark
                        val view = androidx.compose.ui.platform.LocalView.current
                        androidx.compose.runtime.SideEffect {
                            androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                                isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
                            }
                        }
                        ai.sushrut.designsystem.ThemeTransitionHost {
                            Box(Modifier.fillMaxSize().background(Sushrut.colors.background)) {
                                val pending by pendingConsultation.collectAsStateWithLifecycle()
                                SushrutNavHost(
                                    startOnboarding = !settings.onboarded,
                                    pendingConsultation = pending,
                                    onConsumedConsultation = { pendingConsultation.value = null },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_CONSULTATION = "ai.sushrut.app.OPEN_CONSULTATION"
        const val EXTRA_OPEN_CONSULTATION_ID = "ai.sushrut.app.OPEN_CONSULTATION_ID"

        fun openConsultationIntent(context: Context, consultationId: String? = null): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_OPEN_CONSULTATION, true)
                if (!consultationId.isNullOrBlank()) putExtra(EXTRA_OPEN_CONSULTATION_ID, consultationId)
            }
    }
}

fun ai.sushrut.data.PaletteChoice.toPalette(): ai.sushrut.designsystem.AppPalette = when (this) {
    ai.sushrut.data.PaletteChoice.ORIGINAL -> ai.sushrut.designsystem.AppPalette.ORIGINAL
    ai.sushrut.data.PaletteChoice.MIDNIGHT -> ai.sushrut.designsystem.AppPalette.MIDNIGHT
    ai.sushrut.data.PaletteChoice.OCEAN -> ai.sushrut.designsystem.AppPalette.OCEAN
    ai.sushrut.data.PaletteChoice.WELLNESS -> ai.sushrut.designsystem.AppPalette.WELLNESS
}

/**
 * Applies the in-app language to string resources. The Activity stays the base context (dialer intents,
 * permission requests keep working); only Resources are swapped for the chosen locale.
 */
@Composable
private fun Localized(language: String, content: @Composable () -> Unit) {
    val base = LocalContext.current
    // Start from Compose's configuration (it follows font size, dark mode and rotation), then set the language
    val current = LocalConfiguration.current
    val ctx = remember(base, current, language) {
        val conf = Configuration(current).apply { setLocale(Locale.forLanguageTag(language)) }
        val res = base.createConfigurationContext(conf).resources
        LocaleContext(base, res)
    }
    CompositionLocalProvider(LocalContext provides ctx, LocalConfiguration provides ctx.resources.configuration, content = content)
}

private class LocaleContext(base: Context, private val res: Resources) : ContextWrapper(base) {
    override fun getResources(): Resources = res
}

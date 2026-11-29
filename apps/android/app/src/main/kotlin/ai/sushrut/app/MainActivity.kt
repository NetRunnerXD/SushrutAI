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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.util.Locale
import javax.inject.Inject
import androidx.activity.viewModels

@HiltViewModel
class AppViewModel @Inject constructor(repo: SettingsRepository) : ViewModel() {
    /** null until DataStore has been read once, so the first frame never shows the wrong screen or language. */
    val settings: StateFlow<AppSettings?> = repo.settings.map<AppSettings, AppSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                        SushrutNavHost(startOnboarding = !settings.onboarded)
                    }
                }
            }
        }
    }
}

/**
 * Applies the in-app language to string resources. The Activity stays the base context (dialer intents,
 * permission requests keep working); only Resources are swapped for the chosen locale.
 */
@Composable
private fun Localized(language: String, content: @Composable () -> Unit) {
    val base = LocalContext.current
    val ctx = remember(base, language) {
        val conf = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        val res = base.createConfigurationContext(conf).resources
        LocaleContext(base, res)
    }
    CompositionLocalProvider(LocalContext provides ctx, LocalConfiguration provides ctx.resources.configuration, content = content)
}

private class LocaleContext(base: Context, private val res: Resources) : ContextWrapper(base) {
    override fun getResources(): Resources = res
}

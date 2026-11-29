package ai.sushrut.app.navigation

import ai.sushrut.app.ui.DesignGalleryScreen
import ai.sushrut.app.ui.EmergencyScreen
import ai.sushrut.app.ui.care.CareScreen
import ai.sushrut.app.ui.consultation.ConsultationScreen
import ai.sushrut.app.ui.health.HealthScreen
import ai.sushrut.app.ui.medicines.MedicinesScreen
import ai.sushrut.app.ui.scan.ScanScreen
import ai.sushrut.app.ui.catalogue.CatalogueScreen
import ai.sushrut.app.ui.history.HistoryDetailScreen
import ai.sushrut.app.ui.history.HistoryScreen
import ai.sushrut.app.ui.home.HomeScreen
import ai.sushrut.app.ui.onboarding.OnboardingScreen
import ai.sushrut.app.ui.profile.ProfileScreen
import ai.sushrut.app.ui.settings.SettingsScreen
import ai.sushrut.designsystem.MotionTokens
import ai.sushrut.designsystem.Sushrut
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable

/** Type-safe routes. */
@Serializable object OnboardingRoute
@Serializable object HomeRoute
@Serializable data class ConsultationRoute(val id: String? = null)
@Serializable object HistoryRoute
@Serializable data class HistoryDetailRoute(val id: String)
@Serializable object ProfileRoute
@Serializable object SettingsRoute
@Serializable object EmergencyRoute
@Serializable object DesignGalleryRoute
@Serializable object MedicinesRoute
@Serializable object CareRoute
@Serializable object HealthRoute
@Serializable object ScanRoute
@Serializable data class CatalogueRoute(val query: String? = null)

@Composable
fun SushrutNavHost(startOnboarding: Boolean) {
    val nav = rememberNavController()
    val reduced = Sushrut.motion.reduced
    val d = if (reduced) 0 else MotionTokens.SCREEN
    // Fixed for the lifetime of the host: later changes navigate explicitly instead of swapping the graph
    val start: Any = androidx.compose.runtime.remember { if (startOnboarding) OnboardingRoute else HomeRoute }
    NavHost(
        navController = nav,
        startDestination = start,
        enterTransition = { fadeIn(tween(d)) + slideInHorizontally(tween(d)) { if (reduced) 0 else it / 8 } },
        exitTransition = { fadeOut(tween(d)) },
        popEnterTransition = { fadeIn(tween(d)) },
        popExitTransition = { fadeOut(tween(d)) + slideOutHorizontally(tween(d)) { if (reduced) 0 else it / 8 } },
    ) {
        composable<OnboardingRoute> {
            OnboardingScreen(onDone = { nav.navigate(HomeRoute) { popUpTo(OnboardingRoute) { inclusive = true } } })
        }
        composable<HomeRoute> {
            HomeScreen(
                onTalk = { nav.navigate(ConsultationRoute()) },
                onOpenConsultation = { nav.navigate(HistoryDetailRoute(it)) },
                onHistory = { nav.navigate(HistoryRoute) },
                onProfile = { nav.navigate(ProfileRoute) },
                onSettings = { nav.navigate(SettingsRoute) },
                onEmergency = { nav.navigate(EmergencyRoute) },
                onMedicines = { nav.navigate(MedicinesRoute) },
                onCare = { nav.navigate(CareRoute) },
                onHealth = { nav.navigate(HealthRoute) },
                onScan = { nav.navigate(ScanRoute) },
            )
        }
        composable<ConsultationRoute> {
            ConsultationScreen(onBack = nav::up, onEmergency = { nav.navigate(EmergencyRoute) },
                onNewChat = { nav.navigate(ConsultationRoute()) { popUpTo(HomeRoute) } },
                onHistory = { nav.navigate(HistoryRoute) }, onPhoto = { nav.navigate(ScanRoute) })
        }
        composable<HistoryRoute> { HistoryScreen(onBack = nav::up, onOpen = { nav.navigate(HistoryDetailRoute(it)) }) }
        composable<HistoryDetailRoute> {
            HistoryDetailScreen(onBack = nav::up, onContinue = { id ->
                nav.navigate(ConsultationRoute(id)) { popUpTo(HomeRoute) }
            })
        }
        composable<ProfileRoute> { ProfileScreen(onBack = nav::up) }
        composable<SettingsRoute> {
            SettingsScreen(onBack = nav::up, onAllDeleted = {
                nav.navigate(OnboardingRoute) { popUpTo(0) { inclusive = true } }
            })
        }
        composable<EmergencyRoute> { EmergencyScreen(onBack = nav::up) }
        composable<MedicinesRoute> { MedicinesScreen(onBack = nav::up, onPrices = { nav.navigate(CatalogueRoute(it)) }) }
        composable<CatalogueRoute> { CatalogueScreen(onBack = nav::up) }
        composable<CareRoute> { CareScreen(onBack = nav::up, onProfile = { nav.navigate(ProfileRoute) }) }
        composable<HealthRoute> {
            HealthScreen(onBack = nav::up, onOpenConsultation = { nav.navigate(HistoryDetailRoute(it)) },
                onTalk = { nav.navigate(ConsultationRoute()) })
        }
        composable<ScanRoute> { ScanScreen(onBack = nav::up) }
        composable<DesignGalleryRoute> { DesignGalleryScreen(onBack = nav::up) }
    }
}

/** Back that never pops past the start destination (avoids a blank screen on double taps). */
private fun NavHostController.up() { if (previousBackStackEntry != null) popBackStack() }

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import ai.sushrut.app.ui.common.LocalInTab
import ai.sushrut.app.ui.common.LocalNavScope
import ai.sushrut.app.ui.common.LocalSharedScope
import ai.sushrut.designsystem.AuroraBackground
import ai.sushrut.designsystem.EmphasizedDecelerate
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

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SushrutNavHost(
    startOnboarding: Boolean,
    pendingConsultation: Pair<Long, String?>? = null,
    onConsumedConsultation: () -> Unit = {},
) {
    val nav = rememberNavController()
    val reduced = Sushrut.motion.reduced
    val d = if (reduced) 0 else MotionTokens.SCREEN
    // Fixed for the lifetime of the host: later changes navigate explicitly instead of swapping the graph
    val start: Any = androidx.compose.runtime.remember { if (startOnboarding) OnboardingRoute else HomeRoute }
    val entry by nav.currentBackStackEntryAsState()
    val dest = entry?.destination
    val tab = when {
        dest == null -> null
        dest.hasRoute(HomeRoute::class) -> Tab.TODAY
        dest.hasRoute(HealthRoute::class) -> Tab.HEALTH
        dest.hasRoute(MedicinesRoute::class) -> Tab.MEDS
        dest.hasRoute(ProfileRoute::class) -> Tab.ME
        else -> null
    }
    fun openTab(t: Tab) {
        val route: Any = when (t) { Tab.TODAY -> HomeRoute; Tab.HEALTH -> HealthRoute; Tab.MEDS -> MedicinesRoute; Tab.ME -> ProfileRoute }
        nav.navigate(route) { popUpTo(HomeRoute) { saveState = true }; launchSingleTop = true; restoreState = true }
    }
    // Hide the tab bar while you scroll down to read; any scroll up (or a new tab) brings it back
    var barShown by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
    androidx.compose.runtime.LaunchedEffect(tab) { barShown = true }
    androidx.compose.runtime.LaunchedEffect(pendingConsultation) {
        val req = pendingConsultation ?: return@LaunchedEffect
        if (!startOnboarding) {
            nav.navigate(ConsultationRoute(req.second)) {
                popUpTo(HomeRoute)
                launchSingleTop = true
            }
        }
        onConsumedConsultation()
    }
    val barScroll = androidx.compose.runtime.remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset,
                                      source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (consumed.y < -6f) barShown = false else if (consumed.y > 6f || available.y > 0f) barShown = true
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    Box(Modifier.fillMaxSize().nestedScroll(barScroll)) {
        // One living backdrop behind every screen; screens are transparent over it
        AuroraBackground()
        SharedTransitionLayout {
            CompositionLocalProvider(LocalSharedScope provides this) {
                NavHost(
                    navController = nav,
                    startDestination = start,
                    enterTransition = { fadeIn(tween(d)) + slideInVertically(tween(d, easing = EmphasizedDecelerate)) { if (reduced) 0 else it / 24 } },
                    exitTransition = { fadeOut(tween(d / 2)) },
                    popEnterTransition = { fadeIn(tween(d)) },
                    popExitTransition = { fadeOut(tween(d / 2)) + slideOutVertically(tween(d)) { if (reduced) 0 else it / 24 } },
                ) {
                    screen<OnboardingRoute> {
                        OnboardingScreen(onDone = { nav.navigate(HomeRoute) { popUpTo(OnboardingRoute) { inclusive = true } } })
                    }
                    screen<HomeRoute>(tab = true) {
                        HomeScreen(
                            onTalk = { nav.navigate(ConsultationRoute()) },
                            onOpenConsultation = { nav.navigate(HistoryDetailRoute(it)) },
                            onHistory = { nav.navigate(HistoryRoute) },
                            onProfile = { openTab(Tab.ME) },
                            onSettings = { nav.navigate(SettingsRoute) },
                            onEmergency = { nav.navigate(EmergencyRoute) },
                            onMedicines = { openTab(Tab.MEDS) },
                            onCare = { nav.navigate(CareRoute) },
                            onHealth = { openTab(Tab.HEALTH) },
                            onScan = { nav.navigate(ScanRoute) },
                        )
                    }
                    screen<ConsultationRoute> {
                        ConsultationScreen(onBack = nav::up, onEmergency = { nav.navigate(EmergencyRoute) },
                            onNewChat = { nav.navigate(ConsultationRoute()) { popUpTo(HomeRoute) } },
                            onHistory = { nav.navigate(HistoryRoute) }, onPhoto = { nav.navigate(ScanRoute) })
                    }
                    screen<HistoryRoute> { HistoryScreen(onBack = nav::up, onOpen = { nav.navigate(HistoryDetailRoute(it)) }) }
                    screen<HistoryDetailRoute> {
                        HistoryDetailScreen(onBack = nav::up, onContinue = { id ->
                            nav.navigate(ConsultationRoute(id)) { popUpTo(HomeRoute) }
                        })
                    }
                    screen<ProfileRoute>(tab = true) { ProfileScreen(onBack = nav::up, onSettings = { nav.navigate(SettingsRoute) }) }
                    screen<SettingsRoute> {
                        SettingsScreen(onBack = nav::up, onAllDeleted = {
                            nav.navigate(OnboardingRoute) { popUpTo(0) { inclusive = true } }
                        })
                    }
                    screen<EmergencyRoute> { EmergencyScreen(onBack = nav::up) }
                    screen<MedicinesRoute>(tab = true) { MedicinesScreen(onBack = nav::up, onPrices = { nav.navigate(CatalogueRoute(it)) }) }
                    screen<CatalogueRoute> { CatalogueScreen(onBack = nav::up) }
                    screen<CareRoute> { CareScreen(onBack = nav::up, onProfile = { openTab(Tab.ME) }) }
                    screen<HealthRoute>(tab = true) {
                        HealthScreen(onBack = nav::up, onOpenConsultation = { nav.navigate(HistoryDetailRoute(it)) },
                            onTalk = { nav.navigate(ConsultationRoute()) },
                            onHistory = { nav.navigate(HistoryRoute) }, onCare = { nav.navigate(CareRoute) })
                    }
                    screen<ScanRoute> { ScanScreen(onBack = nav::up) }
                    screen<DesignGalleryRoute> { DesignGalleryScreen(onBack = nav::up) }
                }
            }
        }
        AnimatedVisibility(
            visible = tab != null && barShown,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (reduced) fadeIn(tween(0)) else slideInVertically(spring(dampingRatio = 0.8f, stiffness = 420f)) { it } + fadeIn(tween(160)),
            exit = if (reduced) fadeOut(tween(0)) else slideOutVertically(tween(220, easing = EmphasizedDecelerate)) { it } + fadeOut(tween(180)),
        ) {
            BottomBar(tab, ::openTab, onAsk = { nav.navigate(ConsultationRoute()) })
        }
    }
}

/** A destination that provides its animation scope (for shared elements) and whether it is a bottom-bar tab. */
private inline fun <reified T : Any> NavGraphBuilder.screen(tab: Boolean = false, noinline content: @Composable () -> Unit) {
    composable<T> {
        CompositionLocalProvider(LocalNavScope provides this, LocalInTab provides tab) { content() }
    }
}

/** Back that never pops past the start destination (avoids a blank screen on double taps). */
private fun NavHostController.up() { if (previousBackStackEntry != null) popBackStack() }

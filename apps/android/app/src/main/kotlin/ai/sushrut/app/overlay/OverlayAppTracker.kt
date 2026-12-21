package ai.sushrut.app.overlay

import ai.sushrut.data.SettingsRepository
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Watches Activity foreground/background transitions across the whole app:
 * - When the last Activity stops (not for a configuration change), shows [OverlayService] if the user
 *   enabled the floating assistant and granted "Display over other apps".
 * - When any Activity returns to the foreground, hides [OverlayService] so it never duplicates the in-app orb.
 */
class OverlayAppTracker(
    private val app: Application,
    private val settingsRepo: SettingsRepository,
) : Application.ActivityLifecycleCallbacks {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var startedActivities = 0

    override fun onActivityStarted(activity: Activity) {
        val wasBackground = startedActivities == 0
        startedActivities++
        if (wasBackground) {
            OverlayService.hide(app)
        }
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        if (startedActivities == 0 && !activity.isChangingConfigurations) {
            scope.launch {
                val s = runCatching { settingsRepo.settings.first() }.getOrNull() ?: return@launch
                if (s.onboarded && s.floatingAssistant && Settings.canDrawOverlays(app)) {
                    OverlayService.show(app)
                }
            }
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

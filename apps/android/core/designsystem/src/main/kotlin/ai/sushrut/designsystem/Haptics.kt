package ai.sushrut.designsystem

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * The app's haptics map — one meaning per pattern, so touch feedback stays consistent. Uses the platform's
 * semantic constants, which follow the user's system "touch feedback" setting (off there = off here).
 */
enum class Haptic {
    /** A light tick: send, a quick-reply chip, a choice. */
    TAP,
    /** The answer arrived. */
    REPLY,
    /** Voice started / the assistant stopped talking because you interrupted it. */
    CONFIRM,
    /** An emergency card appeared — a distinct, stronger pattern. */
    ALERT,
}

class Haptics internal constructor(private val view: View) {
    fun play(h: Haptic) {
        val c = when (h) {
            Haptic.TAP -> HapticFeedbackConstants.KEYBOARD_TAP
            Haptic.REPLY -> HapticFeedbackConstants.CLOCK_TICK
            Haptic.CONFIRM -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
            Haptic.ALERT -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(c)
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}

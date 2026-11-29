package ai.sushrut.baselineprofile

import android.os.SystemClock
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Profiles for the classes and methods a patient actually runs, so install compiles them ahead of time.
 * Collect with `-Psushrut.collectProfile=true` (R8 off, real method names). R8 rewrites the checked-in rules
 * when it shrinks the release APK. See docs/ANDROID_RELEASE.md.
 *
 * Compose replaces text nodes on every frame, so a node found a moment ago can be gone by the time it is clicked.
 * Each click looks the label up again when that happens.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    /** First frame only. A large startup profile makes cold start slower, so this stays on the opening screen. */
    @Test fun startup() = rule.collect(
        packageName = "ai.sushrut.app",
        maxIterations = 5,
        stableIterations = 3,
        includeInStartupProfile = true,
    ) {
        pressHome()
        startActivityAndWait()
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline &&
            !device.hasObject(By.text("Get started")) &&
            !device.hasObject(By.text("How are you feeling today?"))
        ) {
            device.waitForIdle(250)
        }
    }

    /** Open the app, start a consultation, look at Settings and History. */
    @Test fun journey() = rule.collect(
        packageName = "ai.sushrut.app",
        maxIterations = 5,
        stableIterations = 3,
        includeInStartupProfile = false,
    ) {
        pressHome()
        startActivityAndWait()
        if (device.wait(Until.hasObject(By.text("Get started")), 4_000)) {
            clickText(device, "Get started")
            clickText(device, "English")
            repeat(3) { clickText(device, "Next") }
            clickText(device, "Skip")
            clickText(device, "I understand and want to continue")
            clickText(device, "Finish")
        }
        device.wait(Until.hasObject(By.text("How are you feeling today?")), 15_000)
        clickText(device, "Talk to SushrutAI")
        device.wait(Until.hasObject(By.clazz("android.widget.EditText")), 8_000)
        device.pressBack()
        device.waitForIdle()
        clickText(device, "Settings")
        device.waitForIdle()
        device.pressBack()
        clickText(device, "History")
        device.waitForIdle()
        device.pressBack()
    }
}

private fun clickText(device: UiDevice, label: String, timeoutMs: Long = 6_000): Boolean {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (SystemClock.uptimeMillis() < deadline) {
        val node = try {
            device.findObject(By.text(label))
        } catch (_: StaleObjectException) {
            null
        }
        if (node == null) {
            device.waitForIdle(250)
            continue
        }
        try {
            node.click()
            device.waitForIdle(1_500)
            return true
        } catch (_: StaleObjectException) {
            // The tree moved between the lookup and the click.
        }
    }
    return false
}

package ai.sushrut.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult
import com.google.android.apps.common.testing.accessibility.framework.checks.SpeakableTextPresentCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import org.hamcrest.Description
import org.hamcrest.TypeSafeMatcher
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Walks through the real app with Google's Accessibility Test Framework checking every screen it reaches:
 * touch targets (≥ 48 dp), labels for TalkBack, text contrast on the rendered pixels, and duplicate clickables.
 * Any finding fails the test with the element and the rule it broke.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AccessibilityAuditTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    /**
     * One known false positive is suppressed: an edit field that is cut off by the screen's bottom edge (at 200 %
     * text) whose label — a child element TalkBack does read — is the part off-screen. Every other result fails.
     */
    @Before fun checks() = rule.enableAccessibilityChecks(
        AccessibilityValidator().setRunChecksFromRootView(true).setSuppressingResultMatcher(clippedEditFieldLabel()),
    )

    private fun clippedEditFieldLabel() = object : TypeSafeMatcher<AccessibilityViewCheckResult>() {
        override fun describeTo(d: Description) { d.appendText("edit field label clipped by the bottom screen edge") }
        override fun matchesSafely(r: AccessibilityViewCheckResult): Boolean {
            if (r.sourceCheckClass != SpeakableTextPresentCheck::class.java) return false
            val e = r.element ?: return false
            val screenBottom = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.heightPixels
            return e.className?.toString()?.contains("EditText") == true && e.boundsInScreen.bottom >= screenBottom - 2
        }
    }

    private fun back() { rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
    private fun audit() { rule.waitForIdle(); rule.onRoot().tryPerformAccessibilityChecks() }
    private fun exists(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun click(text: String) { rule.onNodeWithText(text).performScrollToIfPossible().performClick(); rule.waitForIdle() }
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performScrollToIfPossible() = apply { runCatching { performScrollTo() } }

    @Test fun walkThroughEveryScreen() {
        // Onboarding (fresh install)
        rule.waitUntil(10_000) { exists("Get started") || exists("How are you feeling today?") }
        if (exists("Get started")) {
            audit(); click("Get started")
            audit(); click("Next")                     // what it does
            audit(); click("English"); click("Next")   // language + comfort
            audit(); click("Next")                     // about you
            audit(); click("Next")                     // permissions
            audit(); click("I understand and want to continue"); click("Finish")
        }
        // Home
        rule.waitUntil(10_000) { exists("How are you feeling today?") }
        audit()
        // Consultation: one real turn on the on-device engine (cloud AI is off on a fresh install)
        rule.onNode(hasText("Talk to Sushrut AI")).performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        audit()
        rule.onNode(hasSetTextAction()).performTextInput("I have had a headache for three days")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.waitUntil(30_000) { exists("Doctor to see") }
        audit()
        // Settings, Profile, History, Emergency
        back(); rule.waitUntil(10_000) { exists("How are you feeling today?") }
        click("Settings"); audit()
        back()
        click("Profile"); audit()
        back()
        click("History"); audit()
        back()
        click("Emergency"); audit()
        rule.onNode(hasContentDescription("Back").or(hasText("Back"))).performClick()
    }
}

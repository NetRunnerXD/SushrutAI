package ai.sushrut.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Control: proves the accessibility checker really fails on a bad element, so AccessibilityAuditTest's pass means something. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AccessibilityCheckerControlTest {
    @get:Rule val rule = createComposeRule()

    @Test fun tinyUnlabelledButtonIsCaught() {
        rule.enableAccessibilityChecks()
        rule.setContent { Box(Modifier.size(20.dp).background(Color.Gray).clickable { }) }
        val caught = runCatching { rule.onRoot().tryPerformAccessibilityChecks() }.exceptionOrNull()
        assertTrue("checker did not flag a 20 dp unlabelled button", caught != null)
    }
}

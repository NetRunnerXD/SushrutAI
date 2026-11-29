package ai.sushrut.app

import ai.sushrut.app.ui.consultation.ChatFollow
import ai.sushrut.app.ui.consultation.rememberChatFollow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The chat's auto-scroll: pinned while content streams, grows and arrives; only the person's drag stops it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w434dp-h800dp-450dpi")
class ChatFollowTest {
    @get:Rule val rule = createComposeRule()

    private class Msg(val id: String, text: String) { val text = mutableStateOf(text) }

    @Test fun followsStreamingAndNewItemsUntilTheUserScrollsAway() {
        val msgs = mutableStateListOf<Msg>().apply { repeat(30) { add(0, Msg("m$it", "message $it")) } }   // newest first
        lateinit var follow: ChatFollow
        rule.setContent {
            val list = rememberLazyListState()
            follow = rememberChatFollow(list)
            val head = msgs.firstOrNull()?.id
            remember(head) { follow.onNewest(); head }
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize().testTag("chat").nestedScroll(follow.connection), state = list, reverseLayout = true) {
                    items(msgs, key = { it.id }) { m ->
                        // height grows with the text, like a streaming answer
                        Text(m.text.value, Modifier.fillMaxWidth().height((60 + m.text.value.length).dp))
                    }
                }
            }
        }
        fun pinned() = follow.list.firstVisibleItemIndex == 0 && follow.list.firstVisibleItemScrollOffset == 0

        rule.waitForIdle(); assertTrue(pinned())
        // the newest answer streams word by word (grows in place)
        repeat(40) { rule.runOnIdle { msgs[0].text.value += " word" } }
        rule.waitForIdle(); assertTrue("pinned while streaming", pinned())
        // new items arrive (a sent message, then the pending answer)
        repeat(3) { i -> rule.runOnIdle { msgs.add(0, Msg("new$i", "new $i")) }; rule.waitForIdle(); assertTrue("pinned on new item $i", pinned()) }
        assertEquals("new2", msgs[0].id)

        // the person drags up into older turns (reverse layout: finger moves down)
        rule.onNodeWithTag("chat").performTouchInput { swipeDown(startY = centerY - 300f, endY = centerY + 300f) }
        rule.waitForIdle()
        assertFalse("stopped following after the user's drag", follow.following)
        val idx = follow.list.firstVisibleItemIndex; val off = follow.list.firstVisibleItemScrollOffset
        // streaming and new items no longer move what they are reading
        repeat(10) { rule.runOnIdle { msgs[0].text.value += " more" } }
        rule.runOnIdle { msgs.add(0, Msg("later", "later")) }
        rule.waitForIdle()
        assertFalse(pinned())
        assertTrue("reading position kept", follow.list.firstVisibleItemIndex >= idx || follow.list.firstVisibleItemScrollOffset != off)

        // back to the bottom by their own drag: following resumes
        repeat(4) { rule.onNodeWithTag("chat").performTouchInput { swipeUp(startY = centerY + 350f, endY = centerY - 350f) } }
        rule.waitForIdle()
        assertTrue("following again near the bottom", follow.following)
        rule.runOnIdle { msgs.add(0, Msg("after", "after")) }
        rule.waitForIdle(); assertTrue(pinned())
    }
}

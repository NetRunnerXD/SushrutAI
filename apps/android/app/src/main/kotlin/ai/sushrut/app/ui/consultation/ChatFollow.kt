package ai.sushrut.app.ui.consultation

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Keeps a chat (a LazyColumn with reverseLayout: item 0 is the newest, at the bottom) pinned to its latest content.
 *
 * - Growth in place (text and captions streaming word by word, cards expanding) needs no scrolling at all: with the
 *   list at index 0 / offset 0 the newest item is anchored by its bottom edge and grows upwards. Keyboard, the
 *   question dock and other viewport changes keep that anchor too.
 * - A NEW newest item would otherwise keep the old one in place (lazy lists anchor on the first visible key) and appear
 *   below the screen; [onNewest] asks for index 0 before the next measure (requestScrollToItem), so it appears in place
 *   in the same frame — no animated chase per word, no fight with the user.
 * - Only the person's own drag or fling (nested scroll with a UserInput/SideEffect source; programmatic scrolls never
 *   dispatch nested scroll) stops following, and only when it takes them away from the bottom. Coming back within
 *   [near] of the bottom, or tapping the "Latest" pill ([jumpToLatest]), resumes it.
 */
@Stable
class ChatFollow(val list: LazyListState, private val nearPx: Int) {
    /** Pinned to the newest content. */
    var following by mutableStateOf(true)
        private set
    /** The person's finger (or their fling) is moving the list right now. */
    var userScrolling by mutableStateOf(false)
        private set

    /** Within [nearPx] of the newest content. */
    val nearBottom: Boolean get() = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= nearPx

    /** Something new became the newest item (a message, the pending answer, the live row, the summary). */
    fun onNewest() {
        if (following && !userScrolling) list.requestScrollToItem(0)
    }

    /** The "Latest" pill. */
    suspend fun jumpToLatest() {
        following = true
        if (list.firstVisibleItemIndex > 6) list.scrollToItem(3)     // a long way up: skip most of it, then glide
        list.animateScrollToItem(0)
    }

    /** Back at the bottom after something moved us a little (e.g. an item above changed size while following). */
    suspend fun settle() {
        if (!following || userScrolling) return
        if (list.firstVisibleItemIndex == 0) list.animateScrollToItem(0) else list.scrollToItem(0)
    }

    internal fun userScrolled() {
        userScrolling = true
        // Moving away from the latest stops following at once (so streaming text never pulls against the finger)
        if (!nearBottom) following = false
    }

    internal fun userScrollEnded() {
        userScrolling = false
        following = nearBottom
    }

    /** Put on the LazyColumn: sees the person's drags and flings, never our own programmatic scrolls. */
    val connection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect) userScrolled()
            return Offset.Zero
        }
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (userScrolling) userScrollEnded()
            return Velocity.Zero
        }
    }
}

@Composable
fun rememberChatFollow(list: LazyListState, near: Dp = 48.dp): ChatFollow {
    val px = with(LocalDensity.current) { near.roundToPx() }
    val follow = remember(list) { ChatFollow(list, px) }
    // A drag that ends without a fling still has to settle the decision; also catches any drift while following
    LaunchedEffect(follow) {
        snapshotFlow { list.isScrollInProgress }.distinctUntilChanged().collect { scrolling ->
            if (!scrolling && follow.userScrolling) follow.userScrollEnded()
        }
    }
    LaunchedEffect(follow) {
        snapshotFlow { follow.following && !follow.userScrolling && !list.isScrollInProgress &&
            (list.firstVisibleItemIndex != 0 || list.firstVisibleItemScrollOffset != 0) }
            .distinctUntilChanged().collect { drifted -> if (drifted) follow.settle() }
    }
    return follow
}

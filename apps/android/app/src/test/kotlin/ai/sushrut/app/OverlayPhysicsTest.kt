package ai.sushrut.app

import ai.sushrut.app.overlay.OverlayPhysics
import ai.sushrut.app.overlay.ScreenEdge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayPhysicsTest {
    private val density = 3f
    private val screenW = 1302 // ~434dp * 3
    private val screenH = 2796
    private val bubblePx = 228 // 76dp * 3

    @Test fun `nearestEdge picks left or right by bubble center`() {
        assertEquals(ScreenEdge.LEFT, OverlayPhysics.nearestEdge(100, bubblePx, screenW))
        assertEquals(ScreenEdge.RIGHT, OverlayPhysics.nearestEdge(900, bubblePx, screenW))
    }

    @Test fun `targetX snaps inside margins when active and tucks off-screen when idle`() {
        val leftActive = OverlayPhysics.targetX(ScreenEdge.LEFT, tucked = false, bubblePx, screenW, density)
        val leftTucked = OverlayPhysics.targetX(ScreenEdge.LEFT, tucked = true, bubblePx, screenW, density)
        assertTrue(leftActive > 0)
        assertTrue(leftTucked < 0)

        val rightActive = OverlayPhysics.targetX(ScreenEdge.RIGHT, tucked = false, bubblePx, screenW, density)
        val rightTucked = OverlayPhysics.targetX(ScreenEdge.RIGHT, tucked = true, bubblePx, screenW, density)
        assertTrue(rightActive + bubblePx < screenW)
        assertTrue(rightTucked + bubblePx > screenW)
    }

    @Test fun `clampY keeps bubble within safe vertical bounds`() {
        val top = OverlayPhysics.clampY(-500, bubblePx, screenH, density)
        val bottom = OverlayPhysics.clampY(screenH + 500, bubblePx, screenH, density)
        assertTrue(top >= (44f * density).toInt())
        assertTrue(bottom + bubblePx <= screenH - (84f * density).toInt())
    }

    @Test fun `isInDismissZone detects bottom-center target and rejects edges`() {
        val (dx, dy) = OverlayPhysics.dismissCenter(screenW, screenH, density)
        val nearX = (dx - bubblePx / 2f).toInt()
        val nearY = (dy - bubblePx / 2f).toInt()
        assertTrue(OverlayPhysics.isInDismissZone(nearX, nearY, bubblePx, screenW, screenH, density))
        assertFalse(OverlayPhysics.isInDismissZone(0, 400, bubblePx, screenW, screenH, density))
    }

    @Test fun `panelWidthPx and panelPosition center the mini panel cleanly`() {
        val w = OverlayPhysics.panelWidthPx(screenW, density)
        assertTrue(w in (260f * density).toInt()..(392f * density).toInt())
        val (px, py) = OverlayPhysics.panelPosition(screenW, screenH, w, density)
        assertEquals((screenW - w) / 2, px)
        assertTrue(py >= (52f * density).toInt())
    }
}

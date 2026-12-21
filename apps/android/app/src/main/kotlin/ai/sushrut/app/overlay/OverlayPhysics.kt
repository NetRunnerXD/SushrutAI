package ai.sushrut.app.overlay

import kotlin.math.hypot

/** Which horizontal edge of the screen the floating bubble is snapped to. */
enum class ScreenEdge { LEFT, RIGHT }

/**
 * Pure geometry and physics helpers for the floating assistant bubble.
 * Kept free of Android framework calls so every edge case can be unit-tested on the JVM.
 */
object OverlayPhysics {
    /** Fraction of the bubble width tucked off the snapped screen edge when idle. */
    const val IDLE_TUCK_FRACTION = 0.36f

    /** Margin from the left/right screen edge when the bubble is active (not tucked). */
    fun edgeMarginPx(density: Float): Int = (12f * density).toInt()

    /** Safe vertical bounds so the bubble never hides behind the status bar or navigation bar. */
    fun clampY(y: Int, bubbleHeightPx: Int, screenHeightPx: Int, density: Float): Int {
        val topMin = (44f * density).toInt()
        val bottomMax = (screenHeightPx - bubbleHeightPx - (84f * density).toInt()).coerceAtLeast(topMin)
        return y.coerceIn(topMin, bottomMax)
    }

    /** Nearest horizontal screen edge for a bubble whose top-left is at [x]. */
    fun nearestEdge(x: Int, bubbleWidthPx: Int, screenWidthPx: Int): ScreenEdge {
        val centerX = x + bubbleWidthPx / 2f
        return if (centerX < screenWidthPx / 2f) ScreenEdge.LEFT else ScreenEdge.RIGHT
    }

    /** Target X for the bubble when snapped to [edge], optionally tucked partly off-screen when idle. */
    fun targetX(
        edge: ScreenEdge,
        tucked: Boolean,
        bubbleWidthPx: Int,
        screenWidthPx: Int,
        density: Float,
    ): Int {
        val margin = edgeMarginPx(density)
        val tuckOffset = (bubbleWidthPx * IDLE_TUCK_FRACTION).toInt()
        return when (edge) {
            ScreenEdge.LEFT -> if (tucked) -tuckOffset else margin
            ScreenEdge.RIGHT -> if (tucked) screenWidthPx - bubbleWidthPx + tuckOffset else screenWidthPx - bubbleWidthPx - margin
        }
    }

    /** Default resting position on first show: right edge, upper-middle third of the screen. */
    fun defaultPosition(bubbleSizePx: Int, screenWidthPx: Int, screenHeightPx: Int, density: Float): Pair<Int, Int> {
        val x = targetX(ScreenEdge.RIGHT, tucked = false, bubbleWidthPx = bubbleSizePx, screenWidthPx = screenWidthPx, density = density)
        val y = clampY((screenHeightPx * 0.34f).toInt(), bubbleSizePx, screenHeightPx, density)
        return x to y
    }

    /** Center of the bottom-center dismiss target in screen coordinates. */
    fun dismissCenter(screenWidthPx: Int, screenHeightPx: Int, density: Float): Pair<Float, Float> {
        val cx = screenWidthPx / 2f
        val cy = screenHeightPx - (76f * density)
        return cx to cy
    }

    /** True when the dragged bubble is inside the magnetic dismiss zone at bottom-center. */
    fun isInDismissZone(
        bubbleX: Int,
        bubbleY: Int,
        bubbleSizePx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        density: Float,
    ): Boolean {
        val bx = bubbleX + bubbleSizePx / 2f
        val by = bubbleY + bubbleSizePx / 2f
        val (dx, dy) = dismissCenter(screenWidthPx, screenHeightPx, density)
        val radius = 74f * density
        return hypot(bx - dx, by - dy) <= radius
    }

    /** Width of the expanded mini panel in pixels (bounded for tablets and narrow phones alike). */
    fun panelWidthPx(screenWidthPx: Int, density: Float): Int {
        val maxPx = (392f * density).toInt()
        val inset = (24f * density).toInt()
        return (screenWidthPx - inset).coerceIn((260f * density).toInt(), maxPx)
    }

    /** Top-left position for the expanded mini panel: horizontally centered, comfortably above the IME. */
    fun panelPosition(screenWidthPx: Int, screenHeightPx: Int, panelWidthPx: Int, density: Float): Pair<Int, Int> {
        val x = ((screenWidthPx - panelWidthPx) / 2).coerceAtLeast(0)
        val y = (screenHeightPx * 0.14f).toInt().coerceAtLeast((52f * density).toInt())
        return x to y
    }
}

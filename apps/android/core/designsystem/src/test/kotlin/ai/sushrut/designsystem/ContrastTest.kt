package ai.sushrut.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WCAG 2.1 contrast for every text/background pairing the screens use, in all three themes.
 * Body text ≥ 4.5:1 (AA); large text / bold labels on buttons ≥ 3:1 is allowed by WCAG, but we hold buttons to
 * 4.5:1 too because elderly users are a core audience. High contrast must reach 7:1 (AAA) for body text.
 */
class ContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05; val lb = b.luminance() + 0.05
        return maxOf(la, lb) / minOf(la, lb).toDouble()
    }

    private fun pairs(c: SushrutColors) = listOf(
        "text/background" to (c.text to c.background),
        "text/surface" to (c.text to c.surface),
        "text/surfaceSunken" to (c.text to c.surfaceSunken),
        "muted/background" to (c.textMuted to c.background),
        "muted/surface" to (c.textMuted to c.surface),
        "muted/surfaceSunken" to (c.textMuted to c.surfaceSunken),
        "onAccent/accent (primary button, my bubble)" to (c.onAccent to c.accent),
        "accent/background (links, labels)" to (c.accent to c.background),
        "accent/surface" to (c.accent to c.surface),
        "text/accentSoft (question card)" to (c.text to c.accentSoft),
        "text/dangerSoft (emergency card)" to (c.text to c.dangerSoft),
        "text/warnSoft" to (c.text to c.warnSoft),
        "text/infoSoft" to (c.text to c.infoSoft),
        "text/okSoft" to (c.text to c.okSoft),
        "danger/background (Delete, Emergency text)" to (c.danger to c.background),
        "danger/dangerSoft" to (c.danger to c.dangerSoft),
        "warn/background (notes)" to (c.warn to c.background),
        "ok/background" to (c.ok to c.background),
        "info/infoSoft" to (c.info to c.infoSoft),
        "dangerButtonText/danger" to ((if (c.isDark) Color(0xFF2A0705) else Color.White) to c.danger),
    )

    private fun check(name: String, c: SushrutColors, min: Double) {
        val bad = pairs(c).map { (n, p) -> Triple(n, p, ratio(p.first, p.second)) }.filter { it.third < min }
        assertTrue("$name below $min:1 →\n" + bad.joinToString("\n") { "  ${it.first}: %.2f".format(it.third) }, bad.isEmpty())
    }

    @Test fun `light theme meets AA`() = check("light", LightColors, 4.5)
    @Test fun `dark theme meets AA`() = check("dark", DarkColors, 4.5)
    @Test fun `every palette meets AA in light and dark`() {
        val bad = AppPalette.entries.flatMap { p -> listOf(false, true).mapNotNull { d ->
            runCatching { check("${p.name} ${if (d) "dark" else "light"}", p.colors(d), 4.5) }.exceptionOrNull()?.message } }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }
    @Test fun `high contrast meets AAA for body text`() {
        val c = HighContrastColors
        listOf(c.text to c.background, c.text to c.surface, c.textMuted to c.background, c.onAccent to c.accent)
            .forEach { (a, b) -> assertTrue("HC %.2f".format(ratio(a, b)), ratio(a, b) >= 7.0) }
        check("high contrast", c, 4.5)
    }
}

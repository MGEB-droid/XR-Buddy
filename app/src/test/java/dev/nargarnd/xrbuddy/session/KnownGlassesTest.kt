package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.glasses.DisplayOnlyGlasses
import dev.nargarnd.xrbuddy.glasses.GlassesCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which displays count as glasses without asking, and what display-only glasses report. */
class KnownGlassesTest {

    @Test fun vitureBeastIsVitureWithSdk() {
        val m = KnownGlasses.match("VITURE Beast")
        assertEquals("VITURE", m?.brand)
        assertTrue(m!!.vitureSdk)
    }

    @Test fun matchIgnoresCase() {
        assertEquals("XREAL", KnownGlasses.match("xreal One Pro")?.brand)
        assertEquals("XREAL", KnownGlasses.match("Nreal Air")?.brand)
        assertEquals("Rokid", KnownGlasses.match("ROKID Max 2")?.brand)
    }

    @Test fun otherGlassesHaveNoSdk() {
        listOf("XREAL One", "RayNeo Air 3s", "Rokid Max").forEach { assertFalse(it, KnownGlasses.match(it)!!.vitureSdk) }
    }

    @Test fun monitorsAndEmptyNamesAreUnknown() {
        assertNull(KnownGlasses.match("DELL U2720Q"))
        assertNull(KnownGlasses.match("LG TV SSCR2"))
        assertNull(KnownGlasses.match(""))
        assertNull(KnownGlasses.match("   "))
    }

    @Test fun displayOnlyGlassesCanvasFollowsTheDisplay() {
        val g = DisplayOnlyGlasses()
        assertNull(g.currentCanvas)
        g.update("XREAL One", 1920, wideIsSbs = true)
        assertEquals(Canvas.Standard, g.currentCanvas)
        g.update("XREAL One", 3840, wideIsSbs = true)
        assertEquals(Canvas.Sbs3D, g.currentCanvas)
        g.update("XREAL One", 3840, wideIsSbs = false)
        assertEquals(Canvas.UltraWide, g.currentCanvas)
        assertEquals("XREAL One", g.state.value.marketName)
    }

    @Test fun displayOnlyGlassesControlNothing() {
        assertEquals(GlassesCapabilities.NONE, DisplayOnlyGlasses().capabilities.value)
        assertTrue(GlassesCapabilities.NONE.canvases.isEmpty())
        assertEquals(Canvas.entries.toSet(), GlassesCapabilities.VITURE_BEAST.canvases)
    }
}

package dev.nargarnd.xrbuddy.media.depth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure parts of the NPU setup. */
class NpuRuntimeTest {

    @Test fun supportedSnapdragonsMapToTheirHexagonVersion() {
        assertEquals(81, NpuRuntime.hexagonFor("QTI", "SM8850"))
        assertEquals(79, NpuRuntime.hexagonFor("QTI", "SM8750"))
        assertEquals(69, NpuRuntime.hexagonFor("QTI", "SM8475"))
        // Variants of a chip share its NPU.
        assertEquals(75, NpuRuntime.hexagonFor("QTI", "SM8650-AC"))
        assertNull(NpuRuntime.unavailableReason("QTI", "SM8850"))
    }

    @Test fun otherPhonesGetAReason() {
        assertNull(NpuRuntime.hexagonFor("QTI", "SM7450"))
        assertTrue(NpuRuntime.unavailableReason("QTI", "SM7450")!!.contains("8 Gen 1"))
        assertNull(NpuRuntime.hexagonFor("Google", "Tensor G4"))
        assertTrue(NpuRuntime.unavailableReason("Google", "Tensor G4")!!.contains("Snapdragon"))
    }

    @Test fun theLibrariesForAChipAreItsOwn() {
        val libs = NpuRuntime.neededLibraries(81)
        assertTrue("libQnnHtpV81Skel.so" in libs && "libQnnHtpV81Stub.so" in libs)
        assertTrue("libQnnHtp.so" in libs && "libQnnSystem.so" in libs && "libQnnHtpPrepare.so" in libs)
        assertTrue(libs.none { "V79" in it })
    }

    @Test fun knownReleasesPointAtMavenCentral() {
        val r = NpuRuntime.LATEST
        assertEquals("https://repo1.maven.org/maven2/com/qualcomm/qti/qnn-runtime/${r.version}/qnn-runtime-${r.version}.aar", r.url)
        NpuRuntime.RELEASES.forEach { assertTrue(it.sha256.matches(Regex("[0-9a-f]{64}"))) }
        assertEquals(82, r.megabytes)
    }

    @Test fun sha256IsTheStandardOne() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", NpuRuntime.sha256("abc".byteInputStream()))
    }

    @Test fun correlationTellsMatchingDepthFromNoise() {
        val a = FloatArray(1000) { (it % 37) * 0.1f }
        assertEquals(1.0, NpuRuntime.correlation(a, a), 1e-9)
        // A scaled and shifted copy (another accelerator's raw range) still matches.
        assertEquals(1.0, NpuRuntime.correlation(a, FloatArray(a.size) { a[it] * 2f + 1f }), 1e-6)
        val noise = FloatArray(1000) { ((it * 7919) % 101) * 0.01f }
        assertTrue(NpuRuntime.correlation(a, noise) < NpuRuntime.MIN_CORRELATION)
    }

    @Test fun theSetupPictureIsFiniteAndHasDepthCues() {
        val w = 546; val h = 308
        val p = DepthEngine.testPicture(w, h)
        assertEquals(3 * w * h, p.size)
        assertTrue(p.all { it.isFinite() })
        // Not flat: sky, floor and discs differ.
        assertNotNull(p.toSet().takeIf { it.size > 10 })
    }
}

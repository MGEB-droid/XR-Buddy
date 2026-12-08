package dev.nargarnd.xrbuddy.glasses

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** XR Buddy's VITURE protocol pieces that don't need glasses: V1 framing, the model table, display-mode mapping. */
class VitureProtocolTest {

    @Test fun crcIsXmodem() {
        val check = "123456789".toByteArray()
        assertEquals(0x31C3, HidLink.crc16Xmodem(check, 0, check.size))
    }

    @Test fun v1PacketRoundTrip() {
        val payload = byteArrayOf(5, 0)
        val p = HidLink.buildV1(0x0006, payload)
        assertEquals(64, p.size)
        assertEquals(0xFF.toByte(), p[0]); assertEquals(0xFE.toByte(), p[1])
        assertEquals(14, p[4].toInt())            // payload + 12
        assertEquals(0x06, p[14].toInt())
        val crc = (p[2].toInt() and 0xff) or ((p[3].toInt() and 0xff) shl 8)
        assertEquals(HidLink.crc16Xmodem(p, 4, 14 + 2), crc)
        val back = HidLink.parseV1(p, p.size)
        assertNotNull(back)
        assertEquals(0x0006, back!!.msgId)
        assertArrayEquals(payload, back.payload)
    }

    @Test fun v1RejectsOtherFraming() {
        val v2 = ByteArray(64).also { it[0] = 0x10 }
        assertNull(HidLink.parseV1(v2, v2.size))
    }

    @Test fun modelTable() {
        val beast = VitureModel.of(0x1201)!!
        assertTrue(beast.native && beast.verified)
        assertEquals(5, beast.hidInterface)
        assertEquals(VitureFamily.Gen1, VitureModel.of(0x101D)!!.family)
        assertEquals(1, VitureModel.of(0x1141)!!.hidInterface)
        assertEquals(0, VitureModel.of(0x1301)!!.hidInterface)
        assertNull("Luma Ultra needs libcarina_vio", VitureModel.of(0x1101))
        val pids = VitureModel.ALL.flatMap { it.pids }
        assertEquals(pids.size, pids.toSet().size)
    }

    @Test fun bypassDisplayModes() {
        assertEquals(0x41, VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_1920_1200_60, 1200))
        assertEquals(0x31, VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_1920_1200_60, 1080))
        assertEquals(0x42, VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60, 1200))
        assertEquals(0x32, VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_3D_SBS_3840_1200_60, 1080))
        assertNull(VitureModel.nativeToBypass(Viture.NATIVE_DISPLAY_ULTRAWIDE_3840_1200_60, 1200))
        assertEquals(Canvas.Sbs3D, Canvas.of(VitureModel.bypassToNative(0x32)))
        assertEquals(Canvas.Standard, Canvas.of(VitureModel.bypassToNative(0x31)))
        assertEquals(Canvas.Standard, Canvas.of(VitureModel.bypassToNative(0x44)))
    }

    @Test fun capabilitiesFollowTheModel() {
        val pro = VitureModel.of(0x1019)!!.capabilities(camera = false)
        assertEquals(setOf(Canvas.Standard, Canvas.Sbs3D), pro.canvases)
        assertFalse(pro.dof || pro.displaySize || pro.wearSensor)
        assertTrue(pro.brightness && pro.dimming)
        assertFalse(VitureModel.of(0x1301)!!.capabilities(camera = false).dimming)
    }
}

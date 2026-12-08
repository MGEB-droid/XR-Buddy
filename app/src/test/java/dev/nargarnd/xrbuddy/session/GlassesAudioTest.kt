package dev.nargarnd.xrbuddy.session

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When media is sent to the glasses' DisplayPort audio. */
class GlassesAudioTest {
    private val dp = "controller=0;stream=0"

    @Test fun inASessionMediaGoesToTheDisplayPortAudio() {
        assertEquals(dp, GlassesAudio.wanted(session = true, enabled = true, displayAudio = dp, userOutput = false, applied = null))
    }

    @Test fun noSessionOrSettingOffMeansNoPreference() {
        assertNull(GlassesAudio.wanted(session = false, enabled = true, displayAudio = dp, userOutput = false, applied = dp))
        assertNull(GlassesAudio.wanted(session = true, enabled = false, displayAudio = dp, userOutput = false, applied = dp))
    }

    @Test fun aDisplayReplugKeepsThePreference() {
        // The DisplayPort output is away for about a second while the display re-plugs.
        assertEquals(dp, GlassesAudio.wanted(session = true, enabled = true, displayAudio = null, userOutput = false, applied = dp))
    }

    @Test fun glassesWithoutDisplayPortAudioAreLeftAlone() {
        assertNull(GlassesAudio.wanted(session = true, enabled = true, displayAudio = null, userOutput = false, applied = null))
    }

    @Test fun anOutputTheUserConnectsWins() {
        assertNull(GlassesAudio.wanted(session = true, enabled = true, displayAudio = dp, userOutput = true, applied = dp))
        assertTrue(GlassesAudio.isUserOutput(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(GlassesAudio.isUserOutput(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        // The glasses' own outputs aren't.
        assertFalse(GlassesAudio.isUserOutput(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertFalse(GlassesAudio.isUserOutput(AudioDeviceInfo.TYPE_HDMI))
    }
}

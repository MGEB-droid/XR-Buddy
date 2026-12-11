package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VendorTipTest {
    @Test fun findsTheHonorTipAmongDisplays() {
        val out = """
              mCurrentFocus=null
              mCurrentFocus=Window{fd56cfe u0 ShowDpLinkErrorTipDialog}
              mCurrentFocus=Window{c0c6ab0 u0 dev.nargarnd.xrbuddy/dev.nargarnd.xrbuddy.trackpad.TrackpadActivity}
        """.trimIndent()
        assertEquals("ShowDpLinkErrorTipDialog", VendorTip.tipFocused(out))
    }

    /** The close command sends Back only for a focus line that ends with a tip's name. */
    @Test fun closeCommandMatchesEachTip() {
        for (tip in VendorTip.TIPS) assertTrue(VendorTip.CLOSE_COMMAND.contains("*\" $tip}\"*"))
        assertTrue(VendorTip.CLOSE_COMMAND.startsWith("f=\$(${VendorTip.FOCUS_COMMAND});"))
        assertTrue(VendorTip.CLOSE_COMMAND.contains("input -d 0 keyevent 4; echo ${VendorTip.BACK_SENT};"))
    }

    @Test fun ignoresOtherWindowsAndNames() {
        assertNull(VendorTip.tipFocused(""))
        assertNull(VendorTip.tipFocused("  mCurrentFocus=null"))
        assertNull(VendorTip.tipFocused("  mCurrentFocus=Window{1 u0 com.app/.ShowDpLinkErrorTipDialogLike}"))
        // Only the focused window counts, not a tip that is merely listed.
        assertNull(VendorTip.tipFocused("  Window #14 Window{fd56cfe u0 ShowDpLinkErrorTipDialog}:"))
        assertNull(VendorTip.tipFocused("  mFocusedApp=Window{fd56cfe u0 ShowDpLinkErrorTipDialog}"))
    }
}

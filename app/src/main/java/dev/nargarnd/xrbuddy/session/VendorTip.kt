package dev.nargarnd.xrbuddy.session

import dev.nargarnd.xrbuddy.shell.ShellClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Closes the phone maker's "connection error" tip that some phones show when the glasses'
 * DisplayPort link needs a second try on plug-in, although the picture then comes up fine. On Honor
 * (MagicOS) it is the "Easy Projection" dialog `ShowDpLinkErrorTipDialog` of HwPCManagerService,
 * raised by the kernel's DP_LINK_EVENT (LINK_FAILED, AUX_FAILED, EDID_FAILED); it has only an OK
 * button, cannot be turned off and takes the focus from the trackpad. Closed with Back on the phone
 * display through the shell, only while that very window has the focus.
 */
class VendorTip(private val shell: ShellClient, private val scope: CoroutineScope, private val log: (String) -> Unit) {
    private var watch: Job? = null

    /** Looks once; returns what it did, for the log and the diag check. */
    fun check(): String {
        val service = shell.service ?: return "shell not ready"
        val out = runCatching { service.exec(CLOSE_COMMAND) }.getOrElse { return "failed: $it" }
        if (out.lineSequence().none { it.trim() == BACK_SENT }) return "no tip"
        val tip = tipFocused(out) ?: TIPS.joinToString("/")
        val after = runCatching { service.exec(FOCUS_COMMAND) }.getOrDefault("")
        return if (tipFocused(after) == null) "closed $tip" else "closed $tip, still shown"
    }

    /**
     * Looks [times] times, [everyMs] apart: the tip comes some seconds after the plug-in. Only on
     * phones that have the tip ([PhoneProfile.hasProjectionTip]): each look dumps the window manager's
     * state, which takes its lock (25-37 ms on a POCO F8 Ultra).
     */
    fun watch(times: Int = WATCH_TIMES, everyMs: Long = WATCH_EVERY_MS) {
        if (!PhoneProfile.hasProjectionTip) return
        watch?.cancel()
        watch = scope.launch(Dispatchers.IO) {
            repeat(times) {
                delay(everyMs)
                val r = check()
                if (r.startsWith("closed")) log("vendor tip: $r")
            }
        }
    }

    /** Checks soon, after the trackpad lost the focus to a window that may be the tip ([watch]). */
    fun checkSoon() {
        if (!PhoneProfile.hasProjectionTip) return
        scope.launch(Dispatchers.IO) {
            delay(SETTLE_MS)
            val r = check()
            if (r != "no tip") log("vendor tip: $r")
        }
    }

    companion object {
        /** The phone maker tips this closes, by window title. */
        val TIPS = listOf("ShowDpLinkErrorTipDialog")
        const val FOCUS_COMMAND = "dumpsys window | grep mCurrentFocus="

        /** Printed by [CLOSE_COMMAND] when it sent Back. */
        const val BACK_SENT = "back-sent"

        /**
         * Back on the phone display (where these tips are shown) only while one of [TIPS] has the
         * focus, in one shell command: two `exec` calls left time for the user to close the tip
         * first, and Back then went to the window that had the focus next. Prints [BACK_SENT] and the
         * focus lines when it sent Back, nothing otherwise.
         */
        val CLOSE_COMMAND = "f=\$($FOCUS_COMMAND); case \"\$f\" in " +
            TIPS.joinToString("|") { "*\" $it}\"*" } +
            ") input -d 0 keyevent 4; echo $BACK_SENT; echo \"\$f\";; esac"
        const val WATCH_TIMES = 15
        const val WATCH_EVERY_MS = 2000L
        const val SETTLE_MS = 300L

        /** The tip that has the focus in `dumpsys window` output, or null. */
        fun tipFocused(dumpsys: String): String? = dumpsys.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("mCurrentFocus=Window{") }
            .mapNotNull { line -> TIPS.firstOrNull { line.endsWith(" $it}") } }
            .firstOrNull()
    }
}

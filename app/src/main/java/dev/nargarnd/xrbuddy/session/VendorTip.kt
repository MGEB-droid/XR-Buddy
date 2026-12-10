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
        val focus = runCatching { service.exec(FOCUS_COMMAND) }.getOrElse { return "failed: $it" }
        val tip = tipFocused(focus) ?: return "no tip"
        runCatching { service.exec(BACK_COMMAND) }.onFailure { return "failed to close $tip: $it" }
        val after = runCatching { service.exec(FOCUS_COMMAND) }.getOrDefault("")
        return if (tipFocused(after) == null) "closed $tip" else "closed $tip, still shown"
    }

    /** Looks [times] times, [everyMs] apart: the tip comes some seconds after the plug-in. */
    fun watch(times: Int = WATCH_TIMES, everyMs: Long = WATCH_EVERY_MS) {
        watch?.cancel()
        watch = scope.launch(Dispatchers.IO) {
            repeat(times) {
                delay(everyMs)
                val r = check()
                if (r.startsWith("closed")) log("vendor tip: $r")
            }
        }
    }

    /** Checks soon, after the trackpad lost the focus to a window that may be the tip. */
    fun checkSoon() {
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
        /** Back on the phone display, where these tips are shown and have the focus. */
        const val BACK_COMMAND = "input -d 0 keyevent 4"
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

package dev.nargarnd.xrbuddy.session

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import dev.nargarnd.xrbuddy.home.GlassesHomeActivity
import dev.nargarnd.xrbuddy.shell.IShellService
import kotlin.concurrent.thread

/** Starts activities on the glasses display. Third-party apps go through the shell service. */
class AppLauncher(private val context: Context, private val log: (String) -> Unit) {

    /**
     * Launches [component] on [displayId] via `am start` as shell. If Android reused an existing
     * task that lives on another display (it happens after the glasses re-plug), the task is
     * force-stopped and started again so it lands on the glasses.
     */
    fun launch(shell: IShellService, component: ComponentName, displayId: Int): String {
        val cmd = "am start -W --display $displayId -a android.intent.action.MAIN " +
            "-c android.intent.category.LAUNCHER -f 0x10000000 -n ${component.flattenToShortString()}"
        var out = shell.exec(cmd)
        if (out.contains("delivered to currently running top-most instance") || !out.contains("Status: ok")) {
            if (!isOnDisplay(shell, component.packageName, displayId)) {
                log("Task of ${component.packageName} is elsewhere; restarting it on display $displayId")
                shell.exec("am force-stop ${component.packageName}")
                out = shell.exec(cmd)
            }
        }
        return out
    }

    private fun isOnDisplay(shell: IShellService, pkg: String, displayId: Int): Boolean {
        val dump = shell.exec("dumpsys window windows | grep -E 'Window #|mDisplayId=' | grep -A1 '$pkg' | grep -c 'mDisplayId=$displayId'")
        return dump.trim().toIntOrNull()?.let { it > 0 } ?: false
    }

    /** Our own home activity: no shell privilege needed for our own activity on a public display. */
    fun launchHome(displayId: Int, shell: IShellService?, showRunning: Boolean = false) {
        val intent = Intent(context, GlassesHomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(GlassesHomeActivity.EXTRA_SHOW_RUNNING, showRunning)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        try {
            context.startActivity(intent, options.toBundle())
        } catch (t: Throwable) {
            log("startActivity on display $displayId failed (${t.message}); falling back to shell")
            // Callers are often on the main thread; the shell round trip must not block it.
            thread(name = "launch-home") {
                shell?.exec(
                    "am start -W --display $displayId -f 0x10000000 -n ${ComponentName(context, GlassesHomeActivity::class.java).flattenToShortString()}"
                )
            }
        }
    }

    /** Experimental: moves Xiaomi's Recents to the glasses. It lists phone tasks too and may open them on the phone. */
    fun launchXiaomiRecents(shell: IShellService, displayId: Int): String =
        shell.exec("am start -W --display $displayId -n ${PhoneProfile.XIAOMI_LAUNCHER}/com.miui.home.recents.RecentsActivity")
}

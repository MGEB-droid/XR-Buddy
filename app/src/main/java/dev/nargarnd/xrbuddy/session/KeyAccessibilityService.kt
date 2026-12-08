package dev.nargarnd.xrbuddy.session

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import dev.nargarnd.xrbuddy.XrBuddyApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The only reason XR Buddy has an accessibility service: seeing the volume keys while the phone
 * panel is off and the trackpad is not necessarily in front (unlock, answer/reject calls).
 * It filters key events and nothing else; UI events are ignored.
 *
 * Lock mode depends on it: locking moves input focus to the glasses, so without this filter the
 * volume keys reach the app on the glasses and just change the volume.
 */
class KeyAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        _connected.value = true
        markEnabledOnce(this)
        XrBuddyApp.from(this).log.log("Key service connected")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _connected.value = false
        XrBuddyApp.from(this).log.log("Key service unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        _connected.value = false
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean =
        XrBuddyApp.from(this).session.handleGlobalKey(event)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        private val _connected = MutableStateFlow(false)
        /** True while Android has the service bound in this process. */
        val connected: StateFlow<Boolean> = _connected

        /** Listed in the enabled services *and* the master accessibility switch is on. */
        fun isEnabled(context: Context): Boolean = isListed(context) && isMasterOn(context)

        /** The user enabled it at some point (it is in the enabled-services list). */
        fun isListed(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(context, KeyAccessibilityService::class.java)
            return enabled.split(':').any { it.equals(me.flattenToString(), true) || it.equals(me.flattenToShortString(), true) }
        }

        fun isMasterOn(context: Context): Boolean =
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1

        /**
         * Shell commands that bring the service back, for the two ways Android drops it:
         *  - the process died (an update, a crash): the service stays listed but is flagged as
         *    crashed and the master switch goes to 0. Android only re-evaluates when the list
         *    *changes*, so the service is taken out and put back, as toggling it in Settings does;
         *  - the app was force-stopped (HyperOS does that when you swipe it from recents): the
         *    package monitor removes the service from the list altogether, so it is re-added.
         */
        fun repairCommands(context: Context): List<String> {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val me = ComponentName(context, KeyAccessibilityService::class.java)
            val without = list.split(':').filter { it.isNotBlank() && !it.equals(me.flattenToString(), true) && !it.equals(me.flattenToShortString(), true) }
            val with = without + me.flattenToString()
            return listOf(
                "settings put secure enabled_accessibility_services '${without.joinToString(":")}'",
                "sleep 1",
                "settings put secure enabled_accessibility_services '${with.joinToString(":")}'",
                "settings put secure accessibility_enabled 1",
            )
        }

        private const val PREF_ENABLED_ONCE = "keyServiceEnabledOnce"

        /** The user enabled the service at least once on this phone; re-adding it is then their intent, not ours. */
        fun wasEnabledOnce(context: Context): Boolean =
            context.getSharedPreferences("session", Context.MODE_PRIVATE).getBoolean(PREF_ENABLED_ONCE, false)

        fun markEnabledOnce(context: Context) {
            context.getSharedPreferences("session", Context.MODE_PRIVATE).edit().putBoolean(PREF_ENABLED_ONCE, true).apply()
        }

        /** Enabled but not running, or dropped by a force-stop after the user had enabled it. */
        fun needsRepair(context: Context): Boolean =
            !connected.value && (isListed(context) || wasEnabledOnce(context))
    }
}

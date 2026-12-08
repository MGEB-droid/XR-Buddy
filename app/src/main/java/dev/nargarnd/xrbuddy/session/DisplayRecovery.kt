package dev.nargarnd.xrbuddy.session

import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A record of the enable-display recovery ([SessionManager]'s `reenableDisplay`), kept across app
 * restarts to answer one question: does it still do anything? Each time the glasses display stays
 * away with the glasses on USB, the session looks at `dumpsys display` before it runs
 * `cmd display enable-display`, and one run is recorded here by what the dump said:
 *
 *  - listed but disabled: the case the recovery exists for (HyperOS re-added the display disabled);
 *  - not listed: the display was really gone (a slow re-plug), so the command had nothing to enable;
 *  - listed and enabled: the system shows it, only the app does not see it yet.
 *
 * Read it with the diag check `recovery` or in the device report. If "listed but disabled" stays at
 * zero over weeks of mode switches, the standby foreground service was the whole fix and the
 * recovery can go.
 */
class DisplayRecovery(private val prefs: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {

    /** What `dumpsys display` says about one logical display. Ordered by how much it tells. */
    enum class Presence(val label: String) {
        Unknown("display dump not understood"),
        Missing("not listed"),
        Enabled("listed and enabled"),
        Disabled("listed but disabled"),
    }

    /** One run: the most telling [Presence] over its tries, how many tries ran, and how it ended. */
    fun record(displayId: Int, seen: Presence, tries: Int, cameBack: Boolean): String {
        val last = "display $displayId ${seen.label}; ${if (cameBack) "it came back after try $tries" else "still away after $tries tries"}"
        prefs.edit()
            .putLong(KEY_SINCE, since())
            .putInt(KEY_RUNS, prefs.getInt(KEY_RUNS, 0) + 1)
            .putInt(seen.name, prefs.getInt(seen.name, 0) + 1)
            .putInt(KEY_CAME_BACK, prefs.getInt(KEY_CAME_BACK, 0) + if (cameBack) 1 else 0)
            .putLong(KEY_LAST_AT, now())
            .putString(KEY_LAST, last)
            .apply()
        return last
    }

    fun reset() = prefs.edit().clear().putLong(KEY_SINCE, now()).apply()

    /** One line for the log and the device report. */
    fun summary(): String {
        val runs = prefs.getInt(KEY_RUNS, 0)
        val since = DAY.format(Date(since()))
        if (runs == 0) return "enable-display recovery: never ran since $since"
        val counts = Presence.entries.reversed().filter { prefs.getInt(it.name, 0) > 0 }
            .joinToString { "${it.label} ${prefs.getInt(it.name, 0)}" }
        return "enable-display recovery: $runs run(s) since $since ($counts); the display came back in ${prefs.getInt(KEY_CAME_BACK, 0)}; " +
            "last ${MINUTE.format(Date(prefs.getLong(KEY_LAST_AT, 0)))}: ${prefs.getString(KEY_LAST, "")}"
    }

    /** When counting started: the first use, or the last [reset]. */
    private fun since(): Long = prefs.getLong(KEY_SINCE, 0L).takeIf { it > 0 } ?: now().also { prefs.edit().putLong(KEY_SINCE, it).apply() }

    companion object {
        private const val KEY_SINCE = "since"
        private const val KEY_RUNS = "runs"
        private const val KEY_CAME_BACK = "cameBack"
        private const val KEY_LAST_AT = "lastAt"
        private const val KEY_LAST = "last"
        private val DAY = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        private val MINUTE = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        private val ENTRY = Regex("""Display (\d+):""")

        /**
         * Every logical display in a `dumpsys display` dump: id to enabled. Null when the dump has no
         * "Logical Displays" section in the form Android 14 to 17 print it:
         *
         *     Logical Displays: size=2
         *     Display 0:
         *       mDisplayId=0
         *       mIsEnabled=true
         */
        fun logicalDisplays(dump: String): Map<Int, Boolean>? {
            val lines = dump.lines().map { it.trim() }
            val start = lines.indexOfFirst { it.startsWith("Logical Displays:") }
            if (start < 0) return null
            val count = lines[start].substringAfter("size=", "").toIntOrNull() ?: return null
            val found = LinkedHashMap<Int, Boolean>()
            var id: Int? = null
            for (i in start + 1 until lines.size) {
                val entry = ENTRY.matchEntire(lines[i])
                if (entry != null) {
                    // The section ends after `count` entries; later sections reuse "Display <n>:" headings.
                    if (found.size == count) break
                    id = entry.groupValues[1].toInt()
                } else if (id != null && lines[i].startsWith("mIsEnabled=")) {
                    found[id] = lines[i].endsWith("true")
                    id = null
                    if (found.size == count) break
                }
            }
            return found.takeIf { it.size == count }
        }

        fun presence(dump: String, displayId: Int): Presence {
            val all = logicalDisplays(dump) ?: return Presence.Unknown
            return when (all[displayId]) {
                null -> Presence.Missing
                true -> Presence.Enabled
                false -> Presence.Disabled
            }
        }
    }
}

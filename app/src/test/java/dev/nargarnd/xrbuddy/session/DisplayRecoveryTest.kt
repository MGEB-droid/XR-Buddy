package dev.nargarnd.xrbuddy.session

import android.content.SharedPreferences
import dev.nargarnd.xrbuddy.session.DisplayRecovery.Presence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The enable-display record: reading `dumpsys display`, and the tally it keeps. */
class DisplayRecoveryTest {

    /** The section as Android 17 (HyperOS) prints it, with a later section that reuses the field names. */
    private fun dump(vararg displays: Pair<Int, Boolean>) = buildString {
        appendLine("DISPLAY MANAGER (dumpsys display)")
        appendLine("  mDeviceStateToBeAppliedAfterBoot=-1")
        appendLine()
        appendLine("  Logical Displays: size=${displays.size}")
        displays.forEach { (id, enabled) ->
            appendLine("  Display $id:")
            appendLine("    mDisplayId=$id")
            appendLine("    mPrimaryDisplayDevice=device $id")
            appendLine("    mIsEnabled=$enabled")
            appendLine("    mIsInTransition=false")
            appendLine("    mLayerStack=$id")
        }
        appendLine()
        appendLine("Callbacks: size=2")
        appendLine("  0: mPid=452 mUid=10189")
        appendLine()
        appendLine("Display 7:")
        appendLine("  mDisplayId=7")
        appendLine("  mIsEnabled=false")
    }

    @Test fun readsEveryLogicalDisplay() {
        assertEquals(mapOf(0 to true, 2 to false), DisplayRecovery.logicalDisplays(dump(0 to true, 2 to false)))
        assertEquals(mapOf(0 to true), DisplayRecovery.logicalDisplays(dump(0 to true)))
    }

    @Test fun tellsDisabledFromMissingFromEnabled() {
        assertEquals(Presence.Disabled, DisplayRecovery.presence(dump(0 to true, 2 to false), 2))
        assertEquals(Presence.Enabled, DisplayRecovery.presence(dump(0 to true, 2 to true), 2))
        assertEquals(Presence.Missing, DisplayRecovery.presence(dump(0 to true), 2))
        // Sections after the logical displays must not count as one.
        assertEquals(Presence.Missing, DisplayRecovery.presence(dump(0 to true), 7))
    }

    @Test fun aDumpInAnotherFormatIsUnknown() {
        assertNull(DisplayRecovery.logicalDisplays(""))
        assertNull(DisplayRecovery.logicalDisplays("[exec failed: java.io.IOException]"))
        assertEquals(Presence.Unknown, DisplayRecovery.presence("Logical Displays: size=1\n  Display 0:\n    mDisplayId=0\n", 0))
        assertEquals(Presence.Unknown, DisplayRecovery.presence("Logical Displays:\n", 0))
    }

    @Test fun theMostTellingPresenceWins() {
        assertTrue(Presence.Disabled > Presence.Enabled)
        assertTrue(Presence.Enabled > Presence.Missing)
        assertTrue(Presence.Missing > Presence.Unknown)
    }

    @Test fun talliesRunsByWhatTheDumpSaid() {
        val day = 86_400_000L
        var clock = 20 * day
        // Days as the record prints them, in whatever time zone the test runs.
        fun today() = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(clock))
        val r = DisplayRecovery(FakePrefs()) { clock }
        val first = today()
        assertEquals("enable-display recovery: never ran since $first", r.summary())

        clock += day
        assertEquals("display 2 not listed; it came back after try 1", r.record(2, Presence.Missing, tries = 1, cameBack = true))
        r.record(2, Presence.Missing, tries = 2, cameBack = true)
        r.record(2, Presence.Disabled, tries = 4, cameBack = false)
        val s = r.summary()
        assertTrue(s, s.startsWith("enable-display recovery: 3 run(s) since $first (listed but disabled 1, not listed 2); the display came back in 2; last ${today()} "))
        assertTrue(s, s.endsWith(": display 2 listed but disabled; still away after 4 tries"))

        clock += day
        r.reset()
        assertEquals("enable-display recovery: never ran since ${today()}", r.summary())
    }

    /** SharedPreferences over a map: just what [DisplayRecovery] uses. */
    private class FakePrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun contains(key: String) = key in map
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = ArrayList<() -> Unit>()
            private fun put(key: String, value: Any?): SharedPreferences.Editor = apply { pending += { map[key] = value } }
            override fun putString(key: String, value: String?) = put(key, value)
            override fun putStringSet(key: String, values: MutableSet<String>?) = put(key, values)
            override fun putInt(key: String, value: Int) = put(key, value)
            override fun putLong(key: String, value: Long) = put(key, value)
            override fun putFloat(key: String, value: Float) = put(key, value)
            override fun putBoolean(key: String, value: Boolean) = put(key, value)
            override fun remove(key: String) = apply { pending += { map.remove(key) } }
            // As on Android: a clear runs before the puts of the same edit, whatever the order of the calls.
            override fun clear() = apply { pending.add(0) { map.clear() } }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { pending.forEach { it() }; pending.clear() }
        }
    }
}

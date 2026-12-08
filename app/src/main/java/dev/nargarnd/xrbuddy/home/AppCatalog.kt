package dev.nargarnd.xrbuddy.home

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AppEntry(val label: String, val component: ComponentName, val icon: ImageBitmap)

/**
 * Every launchable activity except our own, sorted by label. Rasterising ~100 icons is slow, so the
 * list is cached process-wide and dropped when a package is installed, removed or updated;
 * [version] bumps on each drop so screens can reload.
 */
object AppCatalog {
    private val _version = MutableStateFlow(0)
    /** Increments whenever the cached list was invalidated. */
    val version: StateFlow<Int> = _version

    /** The list and the [version] it was built for; a list built before an invalidation is never served. */
    @Volatile private var cache: Pair<Int, List<AppEntry>>? = null
    @Volatile private var watching = false

    /**
     * Cached when available; otherwise queries PackageManager (call off the main thread). One load at
     * a time: the warm-up at process start and Glasses Home can ask together, and the second waits
     * for the first instead of rasterising every icon again.
     */
    fun load(context: Context): List<AppEntry> {
        current()?.let { return it }
        synchronized(this) {
            current()?.let { return it }
            val v = _version.value
            val list = query(context)
            // Dropped while it was being built: return it, but do not keep it.
            if (_version.value == v) cache = v to list
            return list
        }
    }

    private fun current(): List<AppEntry>? = cache?.takeIf { it.first == _version.value }?.second

    /** Registers the package-change receiver once (from the Application). */
    fun watch(context: Context) {
        if (watching) return
        watching = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        context.applicationContext.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                // An update sends REMOVED and ADDED with EXTRA_REPLACING, then REPLACED: one reload,
                // on REPLACED, is enough. Archiving an app also sends REMOVED with EXTRA_REPLACING, but
                // no REPLACED follows (EXTRA_ARCHIVAL marks it), so that one reloads.
                val replacing = i.getBooleanExtra(Intent.EXTRA_REPLACING, false) && !i.getBooleanExtra(Intent.EXTRA_ARCHIVAL, false)
                if (replacing && (i.action == Intent.ACTION_PACKAGE_REMOVED || i.action == Intent.ACTION_PACKAGE_ADDED)) return
                invalidate()
            }
        }, filter, Context.RECEIVER_EXPORTED)
    }

    fun invalidate() {
        _version.value++
        cache = null
    }

    private fun query(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            .filter { it.activityInfo.packageName != context.packageName }
            .map { ri ->
                AppEntry(
                    label = ri.loadLabel(pm).toString(),
                    component = ComponentName(ri.activityInfo.packageName, ri.activityInfo.name),
                    icon = ri.loadIcon(pm).toBitmap(ICON_PX, ICON_PX).asImageBitmap(),
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    private const val ICON_PX = 128
}

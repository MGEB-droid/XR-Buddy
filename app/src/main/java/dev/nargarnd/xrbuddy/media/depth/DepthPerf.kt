package dev.nargarnd.xrbuddy.media.depth

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * How fast the depth model runs on this phone, per profile, as last measured by [DepthEngine] (the
 * first report after 5 inferences, then every 30). The live 3D modes need a map every few frames: a
 * phone whose GPU can't run the model falls back to the CPU, and there the 3D is greyed out with the
 * number. A GPU is never ruled out, however slow (heat throttles even the reference phone at times).
 */
object DepthPerf {

    data class Measure(val accelerator: String, val ms: Long)

    /** Slower than this on the CPU is no use for live 3D (under ~10 depth maps a second). */
    const val CPU_LIMIT_MS = 100L

    private var prefs: SharedPreferences? = null
    private val _measures = MutableStateFlow<Map<DepthEngine.Profile, Measure>>(emptyMap())
    val measures: StateFlow<Map<DepthEngine.Profile, Measure>> = _measures

    fun init(context: Context) {
        val p = context.getSharedPreferences("depth_perf", Context.MODE_PRIVATE)
        prefs = p
        _measures.value = DepthEngine.Profile.entries.mapNotNull { profile ->
            val acc = p.getString("${profile.name}.acc", null) ?: return@mapNotNull null
            profile to Measure(acc, p.getLong("${profile.name}.ms", 0))
        }.toMap()
    }

    fun record(profile: DepthEngine.Profile, accelerator: String, ms: Long) {
        val m = Measure(accelerator, ms)
        // Reported every ~30 maps for as long as 3D runs, mostly with the same value: write only news.
        if (_measures.value[profile] == m) return
        _measures.value = _measures.value + (profile to m)
        prefs?.edit()?.putString("${profile.name}.acc", accelerator)?.putLong("${profile.name}.ms", ms)?.apply()
    }

    fun reset() {
        _measures.value = emptyMap()
        prefs?.edit()?.clear()?.apply()
    }

    /** Why live 3D with [profile] is off on this phone; null when it runs (or hasn't been measured yet). */
    fun tooSlow(profile: DepthEngine.Profile): String? {
        val m = _measures.value[profile] ?: return null
        // The NPU counts as an accelerator like the GPU.
        val accelerated = m.accelerator.contains("GPU", ignoreCase = true) || m.accelerator.contains("NPU", ignoreCase = true)
        return if (!accelerated && m.ms > CPU_LIMIT_MS) "This phone can't run the depth model on its GPU (${m.ms} ms per map on the CPU)" else null
    }
}

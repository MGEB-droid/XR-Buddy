package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import dev.nargarnd.xrbuddy.shell.ShellClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sends media to the glasses' DisplayPort audio while a session runs.
 *
 * Glasses such as the VITURE Beast offer two outputs: their USB audio and DisplayPort audio over the
 * display link. Android plays media on the one that connected last, which after a plug-in is the USB
 * audio (it comes up about 1.7 s after the display), and on the POCO F8 Ultra the Beast's USB audio
 * crackles while its DisplayPort audio is clean. So during a session, with the setting on, media gets
 * the DisplayPort output as Android's preferred device (through the shell service).
 *
 * - The preference names the device by type and address, so it holds across display re-plugs; it is
 *   removed [REMOVE_AFTER_MS] after the session ends, so a session restart keeps it.
 * - What Android has is read back before each change, never assumed: the system output switcher
 *   can remove the preference, and so can the other XR Buddy build.
 * - An output the user connects during the session (Bluetooth, wired headphones) wins, as it would
 *   without XR Buddy: the preference goes until that output is gone or the session ends.
 * - Glasses without DisplayPort audio are left alone.
 */
class GlassesAudio(
    context: Context,
    private val shell: ShellClient,
    private val log: (String) -> Unit,
    /** The other XR Buddy build may be running a session ([SiblingBuild]): its preference is left alone. */
    private val otherBuildHolds: () -> Boolean = { false },
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    private val _displayAudio = MutableStateFlow(findDisplayAudio())

    /** The DisplayPort (HDMI) audio output, while there is one. */
    val displayAudio: StateFlow<AudioDeviceInfo?> = _displayAudio

    /** An output the user connected during the session (Bluetooth, wired), while it is there. */
    private val userOutput = MutableStateFlow(false)

    /** Bumped on every output change: the preference is checked again then. */
    private val outputsChanged = MutableStateFlow(0)

    /** The address this class last asked for, or null for no preference. Diag only. */
    @Volatile private var applied: String? = null

    @Volatile private var session = false

    /** Watches the outputs, and applies [enabled] while [inSession]. */
    fun start(inSession: StateFlow<Boolean>, enabled: StateFlow<Boolean>, shellReady: StateFlow<Boolean>) {
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                if (session && added.any { isUserOutput(it.type) }) {
                    if (!userOutput.value) log("Glasses sound: ${added.first { isUserOutput(it.type) }.productName} connected; Android chooses the output")
                    userOutput.value = true
                }
                changed()
            }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                if (userOutput.value && audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { isUserOutput(it.type) }) userOutput.value = false
                changed()
            }
        }, Handler(Looper.getMainLooper()))
        scope.launch {
            combine(inSession, enabled, shellReady, _displayAudio, userOutput) { s, on, ready, dp, user ->
                session = s
                if (!s) userOutput.value = false
                Inputs(ready, wanted(s, on, dp?.address, user, applied))
            }.combine(outputsChanged) { inputs, _ -> inputs }.collectLatest { inputs ->
                if (!inputs.ready) return@collectLatest
                // A session restart (mode change, display re-plug) passes through Idle for a moment:
                // keep the preference unless the session stays away.
                if (inputs.address == null && applied != null) delay(REMOVE_AFTER_MS)
                withContext(NonCancellable) { apply(inputs.address) }
            }
        }
    }

    private fun changed() {
        _displayAudio.value = findDisplayAudio()
        outputsChanged.value++
    }

    private data class Inputs(val ready: Boolean, val address: String?)

    /** Makes Android's preference for media [address] (the DisplayPort output), or none. */
    private suspend fun apply(address: String?) {
        val service = shell.service ?: return
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val now = service.mediaPreferredDevice
                val want = if (address != null) "${AudioDeviceInfo.TYPE_HDMI} $address" else "none"
                when {
                    now == want -> "same"
                    address != null -> service.setMediaPreferredDevice(AudioDeviceInfo.TYPE_HDMI, address)
                    // Only a DisplayPort preference is removed (XR Buddy's), not one for another
                    // device, and not while the other build may be running a session with it.
                    now.startsWith("${AudioDeviceInfo.TYPE_HDMI} ") && !otherBuildHolds() -> service.setMediaPreferredDevice(0, "")
                    else -> "same"
                }
            }.getOrElse { it.toString() }
        }
        when (result) {
            "same" -> applied = address
            "ok" -> {
                log(if (address != null) "Glasses sound: media to the DisplayPort audio ($address)" else "Glasses sound: Android chooses the output again")
                applied = address
            }
            else -> log("Glasses sound: could not ${if (address != null) "prefer the DisplayPort audio" else "remove the preference"}: $result")
        }
    }

    private fun findDisplayAudio(): AudioDeviceInfo? =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_HDMI }

    /** Diag `audio`: the glasses' outputs and the one preferred for media. Blocking IPC. */
    fun report(): String {
        val outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type == AudioDeviceInfo.TYPE_HDMI || it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
            .joinToString { "${typeName(it.type)} '${it.address}' id=${it.id}" }
        val preferred = runCatching { shell.service?.mediaPreferredDevice ?: "shell not ready" }.getOrElse { it.toString() }
        return "glasses outputs: ${outs.ifEmpty { "none" }}; preferred for media: $preferred; applied: ${applied ?: "none"}; user output: ${userOutput.value}"
    }

    private fun typeName(type: Int) = when (type) {
        AudioDeviceInfo.TYPE_HDMI -> "hdmi"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "usb_headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "usb_device"
        else -> "type$type"
    }

    companion object {
        /** How long the session must stay away before the preference goes. */
        const val REMOVE_AFTER_MS = 5_000L

        /**
         * The address to prefer for media, or null for none. A DisplayPort output that is away for a
         * moment (a display re-plug) keeps the address already [applied].
         */
        fun wanted(session: Boolean, enabled: Boolean, displayAudio: String?, userOutput: Boolean, applied: String?): String? =
            if (session && enabled && !userOutput) displayAudio ?: applied else null

        /** Outputs a user picks on purpose; connected during a session, they win over the glasses. */
        fun isUserOutput(type: Int) = type in setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG,
        )
    }
}

package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import dev.nargarnd.xrbuddy.shell.IShellService
import java.io.File

/**
 * Debug only (DiagReceiver `vd:*`): finds out whether a virtual display created by this app can
 * host other apps' tasks, which a "3D desktop" (apps rendered off-screen, shown in stereo on the
 * glasses) depends on. Frames land in an ImageReader so a shot can be pulled with adb.
 */
object VirtualDisplayProbe {
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val thread by lazy { HandlerThread("vd-probe").apply { start() } }

    fun create(context: Context, flags: Int, log: (String) -> Unit) {
        close(log)
        val w = 1920; val h = 1080; val dpi = 240
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        val dm = context.getSystemService(DisplayManager::class.java)
        val vd = runCatching { dm.createVirtualDisplay("XrBuddyProbe", w, h, dpi, r.surface, flags, null, Handler(thread.looper)) }
            .getOrElse { log("vd: create(flags=$flags) failed: ${it.javaClass.simpleName}: ${it.message}"); r.close(); return }
        reader = r
        display = vd
        val d = vd.display
        log("vd: created id=${d.displayId} flags=$flags displayFlags=0x${Integer.toHexString(d.flags)} valid=${d.isValid}")
    }

    private var shellId = -1

    /** Same, but the display is created by the Shizuku service as shell (trusted flags allowed). */
    fun createViaShell(shell: IShellService?, flags: Int, log: (String) -> Unit) {
        if (shell == null) { log("vd: no shell service"); return }
        close(log, shell)
        val r = ImageReader.newInstance(1920, 1080, PixelFormat.RGBA_8888, 2)
        val id = shell.createVirtualDisplay("XrBuddyProbe", 1920, 1080, 240, flags, r.surface)
        if (id < 0) { log("vd: shell create(flags=$flags) failed, see logcat XrBuddyShell"); r.close(); return }
        reader = r
        shellId = id
        log("vd: shell created id=$id flags=$flags")
    }

    fun shot(context: Context, log: (String) -> Unit) {
        val img = reader?.acquireLatestImage() ?: run { log("vd: no frame yet"); return }
        img.use {
            val plane = it.planes[0]
            val bmp = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, it.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(plane.buffer)
            val f = File(context.filesDir, "vd_probe.png")
            f.outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) }
            log("vd: shot saved to ${f.path}")
        }
    }

    fun close(log: (String) -> Unit, shell: IShellService? = null) {
        display?.let { log("vd: releasing ${it.display.displayId}") }
        display?.release(); display = null
        if (shellId >= 0) { log("vd: releasing shell display $shellId"); shell?.releaseVirtualDisplay(shellId); shellId = -1 }
        reader?.close(); reader = null
    }
}

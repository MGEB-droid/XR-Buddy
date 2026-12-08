package dev.nargarnd.xrbuddy.desktop

import android.content.Context
import android.graphics.PixelFormat
import android.util.Size
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import dev.nargarnd.xrbuddy.media.StereoView

/**
 * The glasses side of the work display on Android 17+, where the glasses display can't host tasks
 * (it mirrors the phone unless something is drawn on it): an overlay window instead of an activity.
 * Apps run on the virtual display; this window shows it.
 *
 * Two kinds of view:
 *  - [plain]: a SurfaceView the virtual display renders into directly (Standard canvas, SBS player),
 *    no copy at all;
 *  - otherwise a [StereoView] (3D desktop, 3D Game, HUD), as in [Desktop3DActivity].
 *
 * Touchable on purpose: Android caps non-touchable overlays at 80 % opacity. Input reaches the
 * virtual display through the pointer, not through this window.
 */
class RendererOverlay(
    context: Context,
    display: Display,
    private val plain: Boolean,
    private val bufferSize: Size,
    private val onSurface: (Surface) -> Unit,
    private val onGone: () -> Unit,
) {
    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = windowContext.getSystemService(WindowManager::class.java)

    /** The stereo / HUD renderer, null for a plain overlay. */
    var stereo: StereoView? = null
        private set

    private val view: View = if (plain) {
        SurfaceView(windowContext).apply {
            holder.setFixedSize(bufferSize.width, bufferSize.height)
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) = onSurface(h.surface)
                override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                override fun surfaceDestroyed(h: SurfaceHolder) { if (shown) onGone() }
            })
        }
    } else {
        StereoView(windowContext).apply {
            this.bufferSize = this@RendererOverlay.bufferSize
            onSurface = this@RendererOverlay.onSurface
        }.also { stereo = it }
    }

    private var shown = false

    fun show() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        ).apply { title = "XR Buddy work display" }
        wm.addView(view, params)
        shown = true
    }

    /** Removes the window; [onGone] is not called for a removal asked for here. */
    fun hide() {
        if (!shown) return
        shown = false
        stereo?.release()
        runCatching { wm.removeViewImmediate(view) }
    }
}

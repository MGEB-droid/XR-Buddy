package dev.nargarnd.xrbuddy.trackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Full-screen, non-touchable overlay window on the glasses display that draws the mouse cursor.
 * Injected events never move the system pointer, so we draw our own. Needs SYSTEM_ALERT_WINDOW.
 *
 * The arrow is a small view inside the full-screen window, moved by translation: a move redraws
 * only the old and the new cursor box instead of the whole window, and needs no new drawing.
 */
class CursorOverlay(context: Context, display: Display) {

    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = windowContext.getSystemService(WindowManager::class.java)
    private val view = CursorView(windowContext)
    // Pinned to the top left: the translation is in screen pixels, whatever the layout direction
    // (TOP|START would put the view at the right edge in a right-to-left locale).
    private val root = FrameLayout(windowContext).apply {
        addView(view, FrameLayout.LayoutParams(CursorView.BOX, CursorView.BOX, Gravity.TOP or Gravity.LEFT))
    }
    private val main = Handler(Looper.getMainLooper())
    private var shown = false

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        title = "XR Buddy cursor"
        fitInsetsTypes = 0
    }

    fun show() {
        if (shown) return
        wm.addView(root, params)
        shown = true
    }

    fun hide() {
        if (!shown) return
        runCatching { wm.removeViewImmediate(root) }
        shown = false
    }

    /** Overlay windows stack in creation order; call after adding another overlay on this display. */
    fun bringToFront() = main.post { hide(); runCatching { show() } }

    /**
     * Moves the cursor. From the main thread (the trackpad's touch events) it moves at once, so it is
     * drawn in the same frame as the touch that moved it; posting would leave it a frame behind.
     */
    fun setPosition(x: Float, y: Float) {
        if (Looper.myLooper() === main.looper) view.moveTo(x, y) else main.post { view.moveTo(x, y) }
    }
    fun setDragging(dragging: Boolean) = main.post { view.dragging = dragging; view.invalidate() }
    fun flash() = main.post { view.flash() }

    private class CursorView(context: Context) : View(context) {
        var dragging = false
        private var visible = true
        private var flashUntil = 0L
        private val hideRunnable = Runnable { visible = false; invalidate() }

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2.5f
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(160, 124, 199, 255); style = Paint.Style.STROKE; strokeWidth = 3f
        }
        fun moveTo(x: Float, y: Float) {
            // The arrow's tip sits at (ORIGIN, ORIGIN) in this view; the translation puts it at (x, y).
            translationX = x - ORIGIN
            translationY = y - ORIGIN
            keepShown()
        }

        fun keepShown() {
            removeCallbacks(hideRunnable)
            postDelayed(hideRunnable, IDLE_HIDE_MS)
            if (!visible) { visible = true; invalidate() }
        }

        /** Click ring. Also brings the cursor back if it idled away, so a click always shows where it landed. */
        fun flash() {
            flashUntil = System.currentTimeMillis() + 180
            visible = true
            removeCallbacks(hideRunnable)
            postDelayed(hideRunnable, IDLE_HIDE_MS)
            invalidate()
        }

        /** The arrow, with its tip at (ORIGIN, ORIGIN); built once. */
        private val arrow = Path().apply {
            val s = SIZE
            val o = ORIGIN
            moveTo(o, o)
            lineTo(o, o + s)
            lineTo(o + s * 0.28f, o + s * 0.76f)
            lineTo(o + s * 0.5f, o + s * 1.15f)
            lineTo(o + s * 0.66f, o + s * 1.05f)
            lineTo(o + s * 0.44f, o + s * 0.68f)
            lineTo(o + s * 0.78f, o + s * 0.68f)
            close()
        }

        override fun onDraw(canvas: Canvas) {
            if (!visible) return
            canvas.drawPath(arrow, stroke)
            fill.color = if (dragging) Color.rgb(124, 199, 255) else Color.WHITE
            canvas.drawPath(arrow, fill)
            if (System.currentTimeMillis() < flashUntil) {
                canvas.drawCircle(ORIGIN, ORIGIN, SIZE * 0.9f, ring)
                postInvalidateDelayed(40)
            }
        }

        companion object {
            const val SIZE = 22f
            const val IDLE_HIDE_MS = 3000L
            /** Where the tip is inside the view: room for the click ring (radius 0.9 x SIZE) around it. */
            const val ORIGIN = 24f
            /** Side of the view in px: the ring above and left of the tip, the arrow below and right. */
            const val BOX = 56
        }
    }

    companion object {
        /** Logical size of [display]. A plain display context reports the phone's metrics; a window context does not. */
        fun logicalSize(context: Context, display: Display): Pair<Int, Int> {
            val wctx = context.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            val b = wctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            if (b.width() > 0 && b.height() > 0) return b.width() to b.height()
            val m = display.mode
            return m.physicalWidth to m.physicalHeight
        }
    }
}

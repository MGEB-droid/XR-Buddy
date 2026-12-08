package dev.nargarnd.xrbuddy.media

import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.ui.theme.Xr
import dev.nargarnd.xrbuddy.ui.theme.XrTheme
import kotlinx.coroutines.delay

/**
 * The screen half of the SBS player: a black fullscreen activity on the glasses display holding
 * the video surface. All state lives in [SbsSession]; the phone is the remote. Tap = play/pause,
 * Back = stop. Text is drawn once per half so each eye sees it.
 */
class SbsPlayerActivity : ComponentActivity() {

    private val app by lazy { XrBuddyApp.from(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (display.displayId == Display.DEFAULT_DISPLAY) {
            // Tasks migrate to the phone when the glasses display drops; never show the video there.
            app.log.log("SBS player landed on the phone display; closing")
            finishAndRemoveTask()
            return
        }
        current = this
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { app.sbs.stop() }
        })
        setContent { XrTheme { SbsPlayerScreen(app.sbs) } }
    }

    override fun onResume() {
        super.onResume()
        if (display.displayId == Display.DEFAULT_DISPLAY) { finishAndRemoveTask(); return }
        app.session.onPlayerShown(display.displayId)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (current === this) {
            current = null
            app.session.onPlayerShown(null)
            app.sbs.onPlayerActivityGone()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { app.sbs.togglePause(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { app.sbs.player?.play(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { app.sbs.player?.pause(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> { app.sbs.seekBy(-10_000); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { app.sbs.seekBy(10_000); return true }
                KeyEvent.KEYCODE_MEDIA_STOP -> { app.sbs.stop(); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        @Volatile var current: SbsPlayerActivity? = null
    }
}

@Composable
private fun SbsPlayerScreen(sbs: SbsSession) {
    val state by sbs.state.collectAsStateWithLifecycle()
    val playing = state as? SbsSession.State.Playing
    val depth by sbs.depth.collectAsStateWithLifecycle()
    var overlay by remember { mutableStateOf(true) }
    LaunchedEffect(overlay, playing?.paused) {
        if (overlay && playing?.paused != true) { delay(2_500); overlay = false }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { sbs.togglePause(); overlay = true } },
    ) {
        AndroidView(
            // The view letterboxes each eye itself; the surface covers the whole display.
            factory = { ctx -> StereoView(ctx).apply { onSurface = sbs::attachSurface } },
            update = { view -> view.frame = playing?.frame; view.depth = depth },
            onRelease = { view -> view.release()?.let(sbs::detachSurface) },
            modifier = Modifier.fillMaxSize(),
        )
        if (overlay || playing == null || playing.paused) {
            // One copy per eye.
            Row(Modifier.fillMaxSize()) {
                repeat(2) {
                    Box(Modifier.weight(1f).fillMaxSize().padding(bottom = 48.dp), contentAlignment = Alignment.BottomCenter) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            when (val s = state) {
                                is SbsSession.State.Playing -> {
                                    Text(s.title, color = Xr.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${clock(s.positionMs)} / ${clock(s.durationMs)}" + if (s.paused) "  ·  paused, tap to play" else "",
                                        color = Xr.TextDim, fontSize = 15.sp,
                                    )
                                }
                                is SbsSession.State.Preparing -> Text(s.step.replaceFirstChar { it.uppercase() } + "…", color = Xr.TextDim, fontSize = 16.sp)
                                else -> Text("Loading…", color = Xr.TextDim, fontSize = 16.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

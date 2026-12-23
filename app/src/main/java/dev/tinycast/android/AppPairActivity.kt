package dev.tinycast.android

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Opens two apps in split screen, then closes itself and the palette.
 *
 * Android offers one tool for this: an adjacent launch, which opens a window opposite the one that asks. It leaves a
 * blank or broken split behind if a half empties meanwhile, for example because an app moves to the other side. So
 * this window first takes one half and a second copy of it the other. Each then opens an app opposite itself, and
 * closes once an app covers it.
 */
class AppPairActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val first = intent.getStringExtra(FIRST)
        val second = intent.getStringExtra(SECOND)
        if (savedInstanceState != null || first == null) { finishAndRemoveTask(); return }
        setContent { Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Opening side by side…", color = PaletteTheme.secondary, fontSize = 14.sp) } }
        lifecycleScope.launch {
            try { if (second != null) openSecond(first, second) else openFirst(first) }
            catch (e: RuntimeException) { // The app was removed or refused a moment ago.
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(applicationContext, "One of these apps could not be opened.", Toast.LENGTH_LONG).show()
            }
            finishAndRemoveTask()
        }
    }

    private suspend fun openSecond(first: String, second: String) {
        if (!placed()) {
            Toast.makeText(applicationContext, "Android did not start split screen.", Toast.LENGTH_LONG).show()
            startActivity(app(first))
            closePalette()
            return
        }
        startActivity(window(this, first, null))
        if (!until { !visible }) return
        delay(SETTLE)
        // Android ends split screen when an app refuses it, and can leave Home in front. An ordinary launch then brings
        // the app forward, and changes nothing for an app that did get its half.
        if (!otherHalfVisible) return startActivity(app(first))
        startActivity(app(second).addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
        until { !otherHalfVisible }
        delay(SETTLE)
        startActivity(app(second))
    }

    private suspend fun openFirst(first: String) {
        placed()
        startActivity(app(first).addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
        until { !visible }
        closePalette()
    }

    override fun onStart() { super.onStart(); if (!intent.hasExtra(SECOND)) otherHalfVisible = true }
    override fun onStop() { if (!intent.hasExtra(SECOND)) otherHalfVisible = false; super.onStop() }

    /**
     * Waits until this window has stayed in its half for a moment. While split screen opens, Android keeps the new
     * half beyond the edge of the screen, and an adjacent launch made then ends up in the wrong half.
     */
    private suspend fun placed(): Boolean {
        var since = SystemClock.elapsedRealtime()
        return until {
            val now = SystemClock.elapsedRealtime()
            if (!isInMultiWindowMode || !onScreen()) since = now
            now - since >= SETTLE
        }
    }
    private fun onScreen() = Build.VERSION.SDK_INT >= 30 && Rect.intersects(windowManager.maximumWindowMetrics.bounds, windowManager.currentWindowMetrics.bounds)

    private val visible get() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    private suspend fun until(condition: () -> Boolean) = withTimeoutOrNull(TIMEOUT) { while (!condition()) delay(50); true } ?: false
    private fun closePalette() {
        val palette = ComponentName(this, MainActivity::class.java)
        getSystemService(ActivityManager::class.java).appTasks.filter { it.taskInfo.baseIntent.component == palette }.forEach { it.finishAndRemoveTask() }
    }

    companion object {
        private const val FIRST = "first"
        private const val SECOND = "second"
        private const val SETTLE = 700L
        /** Long enough for an app that starts cold on a slow device. */
        private const val TIMEOUT = 15_000L
        private var otherHalfVisible = false

        private fun app(payload: String) = Intent.makeMainActivity(ComponentName.unflattenFromString(payload)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        private fun window(context: Context, first: String, second: String?) = Intent(context, AppPairActivity::class.java)
            .putExtra(FIRST, first).apply { if (second != null) putExtra(SECOND, second) }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        /** Opens [first] on the right or at the bottom, and [second] opposite. */
        fun intent(context: Context, first: String, second: String): Intent = window(context, first, second)
    }
}

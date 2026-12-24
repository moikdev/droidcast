package dev.tinycast.android

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Opens two apps in split screen, then closes itself and the palette.
 *
 * Android offers one tool for this: an adjacent launch, which opens a window opposite the one that asks. It leaves a
 * blank or broken split behind if a half empties meanwhile. So this window takes one half, opens a placeholder in the
 * other, and has each open an app opposite itself. Every step waits for what is on screen, because a busy device can
 * take several seconds for each. Neither half closes before its app was started.
 */
class AppPairActivity : ComponentActivity() {
    private var entered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.follow(this, R.style.SettingsTheme, R.style.SettingsTheme_Light, edgeToEdge = false)
        if (savedInstanceState != null) { finishAndRemoveTask(); return }
        // A plain view: composing here would hold up the palette's thread while Android waits for it.
        setContentView(TextView(this).apply { text = "Opening side by side…"; gravity = Gravity.CENTER; setTextColor(PaletteTheme.secondary.toArgb()) })
        val first = intent.getStringExtra(FIRST)
        val second = intent.getStringExtra(SECOND)
        if (first == null || second == null) { placeholder = this; return }
        placeholder = null
        lifecycleScope.launch {
            try { open(first, second) }
            catch (e: CancellationException) { throw e }
            catch (_: RuntimeException) { say("One of these apps could not be opened.") } // Removed a moment ago.
            close(MainActivity::class.java, AppPairActivity::class.java)
        }
    }

    private suspend fun open(first: String, second: String) {
        var firstStarted = false
        var secondStarted = false
        withTimeoutOrNull(LIMIT) {
            settle()
            if (!isInMultiWindowMode) return@withTimeoutOrNull
            startActivity(Intent(this@AppPairActivity, AppPairActivity::class.java).addFlags(WINDOW))
            until { placeholder != null }
            placeholder?.settle()
            placeholder?.startActivity(app(first).addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
            firstStarted = true
            steadily { !visible }
            if (placeholder?.visible == true) {
                startActivity(app(second).addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
                secondStarted = true
                steadily { placeholder?.visible != true }
            }
        }
        // Android ends split screen when an app refuses it, and can leave Home in front. An ordinary launch then brings
        // the app forward, and changes nothing for an app that did get its half.
        if (secondStarted) return startActivity(app(second))
        if (firstStarted && !visible && placeholder?.visible != true) return startActivity(app(first))
        if (!firstStarted) startActivity(app(first))
        startActivity(app(second))
        say("Split screen did not open, so each app opened on its own.")
        withTimeoutOrNull(COVER_LIMIT) { until { !visible && placeholder?.visible != true } }
    }

    override fun onEnterAnimationComplete() { super.onEnterAnimationComplete(); entered = true }
    override fun onDestroy() {
        if (placeholder === this) placeholder = null
        // Going back from one half gives up on both.
        if (isFinishing) close(AppPairActivity::class.java)
        super.onDestroy()
    }

    /**
     * Waits until this window rests in its place. While split screen opens, Android keeps the new half beyond the edge
     * of the screen, and an adjacent launch made then ends up in the wrong half.
     */
    private suspend fun settle() {
        var seen = 0
        // Without Android's word that the opening animation ended, watch the window for longer.
        while (seen < if (entered) STEADY else STEADY * 6) { seen = if (visible && onScreen()) seen + 1 else 0; delay(TICK) }
    }
    private fun onScreen() = Build.VERSION.SDK_INT >= 30 && Rect.intersects(windowManager.maximumWindowMetrics.bounds, windowManager.currentWindowMetrics.bounds)

    private val visible get() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    private suspend fun until(condition: () -> Boolean) { while (!condition()) delay(TICK) }
    /** Counts checks, not time: after a stall the clock has moved on, but Android's news has not arrived yet. */
    private suspend fun steadily(condition: () -> Boolean) {
        var seen = 0
        while (seen < STEADY) { seen = if (condition()) seen + 1 else 0; delay(TICK) }
    }

    private fun say(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
    private fun close(vararg windows: Class<out Activity>) = getSystemService(ActivityManager::class.java).appTasks
        .filter { task -> windows.any { task.taskInfo.baseIntent.component == ComponentName(this, it) } }.forEach { it.finishAndRemoveTask() }

    companion object {
        private const val FIRST = "first"
        private const val SECOND = "second"
        private const val WINDOW = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
        private const val TICK = 50L
        private const val STEADY = 14
        /** For all steps together. A quick device needs about four seconds. */
        private const val LIMIT = 60_000L
        private const val COVER_LIMIT = 10_000L
        private var placeholder: AppPairActivity? = null

        private fun app(payload: String) = Intent.makeMainActivity(ComponentName.unflattenFromString(payload)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        /** Opens [first] on the right or at the bottom, and [second] opposite. */
        fun intent(context: Context, first: String, second: String): Intent =
            Intent(context, AppPairActivity::class.java).putExtra(FIRST, first).putExtra(SECOND, second).addFlags(WINDOW)
    }
}

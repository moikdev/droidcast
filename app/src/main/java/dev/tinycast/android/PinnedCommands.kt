package dev.tinycast.android

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.SystemClock

/**
 * Home screen shortcuts. Android starts one as Droidcast itself, so it can open [PinnedCommandActivity], which no other
 * app may start. That activity passes the command on under a one-time token, because MainActivity is open to everyone.
 */
internal object PinnedCommands {
    const val ACTION = "dev.droidcast.RUN_PINNED"
    const val COMMAND = "dev.droidcast.command"
    private const val TOKEN = "dev.droidcast.pinned_token"
    private val taps = ShortcutInvocationQueue { SystemClock.elapsedRealtime() }

    fun open(context: Context, id: String) = context.startActivity(Intent(context, MainActivity::class.java).setAction(ACTION)
        .putExtra(TOKEN, taps.issue(id, KeyChord(0, 0))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    fun consume(intent: Intent): String? = taps.consume(runCatching { intent.getStringExtra(TOKEN) }.getOrNull())?.target

    fun supported(context: Context) = context.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true

    /** Android asks the user where to put it. False when the home screen app refused. */
    fun request(context: Context, command: Command): Boolean = runCatching {
        val label = CommandLinkPolicy.visible(command.title).take(64)
        context.getSystemService(ShortcutManager::class.java).requestPinShortcut(
            ShortcutInfo.Builder(context, command.id).setShortLabel(label).setIcon(icon(context, command))
                .setIntent(Intent(context, PinnedCommandActivity::class.java).setAction(ACTION).putExtra(COMMAND, command.id)).build(), null)
    }.getOrDefault(false)

    private fun icon(context: Context, command: Command): Icon {
        val app = if (command.kind != Kind.APP) null
            else runCatching { context.packageManager.getActivityIcon(ComponentName.unflattenFromString(command.payload)!!) }.getOrNull()
        if (app == null) return Icon.createWithResource(context, R.drawable.ic_launcher)
        val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        app.setBounds(0, 0, 192, 192); app.draw(Canvas(bitmap))
        return Icon.createWithBitmap(bitmap)
    }
}

class PinnedCommandActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(PinnedCommands.COMMAND)?.let { PinnedCommands.open(this, it) }
        finish()
    }
}

package dev.tinycast.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.awaitCancellation

/**
 * Android shows other apps' playback only to an app with notification access, and grants that access to a listener service.
 * Droidcast wants the access, not the notifications, so the service disconnects as soon as Android starts it.
 */
class MediaAccessService : NotificationListenerService() {
    override fun onListenerConnected() { requestUnbind() }

    companion object {
        fun component(context: Context) = ComponentName(context, MediaAccessService::class.java)
        fun granted(context: Context) = listenerAllowed(context, MediaAccessService::class.java)
        /** Android's screen for this one permission, or the full list on versions without it. */
        fun settings(context: Context) = listOfNotNull(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString()) else null,
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }
}

internal sealed interface Playback {
    data object Loading : Playback
    data object NoAccess : Playback
    data object Idle : Playback
    class Track(val title: String, val artist: String, val app: String, val playing: Boolean, val art: ImageBitmap?,
                private val actions: Long, private val controller: MediaController) : Playback {
        private fun can(vararg wanted: Long) = wanted.any { actions and it != 0L }
        val canToggle get() = can(PlaybackState.ACTION_PLAY_PAUSE, if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY)
        val canSkip get() = can(PlaybackState.ACTION_SKIP_TO_NEXT)
        val canReturn get() = can(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
        // The controller belongs to the session this card shows, so a command cannot reach another player.
        fun toggle() { if (playing) controller.transportControls.pause() else controller.transportControls.play() }
        fun skip() = controller.transportControls.skipToNext()
        fun previous() = controller.transportControls.skipToPrevious()
    }
}

/** Follows the current media session through Android's callbacks, without polling. */
internal class NowPlaying(private val context: Context) {
    var playback by mutableStateOf<Playback>(Playback.Loading); private set

    suspend fun follow() {
        if (!MediaAccessService.granted(context)) { playback = Playback.NoAccess; return }
        val manager = context.getSystemService(MediaSessionManager::class.java)
        var sessions = emptyList<MediaController>()
        val changes = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) { playback = read(sessions) }
            override fun onMetadataChanged(metadata: MediaMetadata?) { playback = read(sessions) }
        }
        fun watch(next: List<MediaController>?) {
            sessions.forEach { it.unregisterCallback(changes) }
            sessions = next.orEmpty().onEach { it.registerCallback(changes) }
            playback = read(sessions)
        }
        val listener = MediaSessionManager.OnActiveSessionsChangedListener(::watch)
        try {
            manager.addOnActiveSessionsChangedListener(listener, MediaAccessService.component(context))
            watch(manager.getActiveSessions(MediaAccessService.component(context)))
            awaitCancellation()
        } catch (_: SecurityException) { playback = Playback.NoAccess // Access was turned off a moment ago.
        } finally {
            manager.removeOnActiveSessionsChangedListener(listener)
            sessions.forEach { it.unregisterCallback(changes) }
        }
    }

    private fun read(sessions: List<MediaController>): Playback {
        val controller = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING && title(it) != null } ?: sessions.firstOrNull { title(it) != null } ?: return Playback.Idle
        val metadata = controller.metadata ?: return Playback.Idle
        val art = listOf(MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON).firstNotNullOfOrNull(metadata::getBitmap)
        return Playback.Track(title(controller) ?: return Playback.Idle,
            (metadata.getText(MediaMetadata.METADATA_KEY_ARTIST) ?: metadata.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))?.toString().orEmpty().take(200),
            controller.packageName, controller.playbackState?.state == PlaybackState.STATE_PLAYING,
            art?.let { runCatching { cover(it).asImageBitmap() }.getOrNull() },
            controller.playbackState?.actions ?: 0, controller)
    }
    private fun title(controller: MediaController) = controller.metadata?.let { it.getText(MediaMetadata.METADATA_KEY_TITLE) ?: it.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) }
        ?.toString()?.trim()?.take(200)?.ifEmpty { null }
}

/** The middle square, as the card shows it. The picture comes from another app, so its shape must not decide the size kept here. */
internal fun cover(art: Bitmap): Bitmap {
    val side = minOf(art.width, art.height)
    val scale = 120f / side
    return Bitmap.createBitmap(art, (art.width - side) / 2, (art.height - side) / 2, side, side, Matrix().apply { setScale(scale, scale) }, true)
}

@Composable
internal fun nowPlayingFace(scope: WidgetScope): WidgetFace {
    val context = LocalContext.current
    val source = remember { NowPlaying(context.applicationContext) }
    WhileShown { source.follow() }
    val settings = WidgetAction(tr(R.string.widgets_widget_settings), "settings") { scope.openSettings() }
    val track = when (val playback = source.playback) {
        Playback.Loading -> return WidgetFace(tr(R.string.widgets_loading), listOf(settings)) { WidgetStatus("music", tr(R.string.widgets_now_playing), tr(R.string.loading)) }
        Playback.NoAccess -> return WidgetFace(tr(R.string.widgets_needs_access), listOf(WidgetAction(tr(R.string.widgets_review_access), "settings") { scope.openSettings() })) { WidgetStatus("music", tr(R.string.widgets_now_playing), tr(R.string.widgets_needs_access_tap_to_review)) }
        Playback.Idle -> return WidgetFace(tr(R.string.widgets_nothing_is_playing), listOf(settings)) { WidgetStatus("music", tr(R.string.widgets_now_playing), tr(R.string.widgets_nothing_is_playing)) }
        is Playback.Track -> playback
    }
    val app = scope.store.apps.ofThisProfile().firstOrNull { it.keywords == track.app }
    val open = app?.let { WidgetAction(tr(R.string.widgets_open, it.title), "app") { scope.run(it) } }
    val toggle = WidgetAction(if (track.playing) tr(R.string.widgets_pause) else tr(R.string.widgets_play), "command") { track.toggle() }.takeIf { track.canToggle }
    val actions = listOfNotNull(toggle, WidgetAction(tr(R.string.widgets_next_track), "arrow") { track.skip() }.takeIf { track.canSkip },
        WidgetAction(tr(R.string.widgets_previous_track), "back") { track.previous() }.takeIf { track.canReturn }, open, settings)
    val by = listOfNotNull(track.artist.ifEmpty { null }, app?.title).joinToString(" · ")
    return WidgetFace(listOf(track.title, by, if (track.playing) tr(R.string.widgets_playing) else tr(R.string.widgets_paused)).filter { it.isNotEmpty() }.joinToString(". "), actions) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (track.art != null && scope.room >= 220.dp) Image(track.art, null, contentScale = ContentScale.Crop, modifier = Modifier.size(52.dp).clip(RoundedCornerShape(6.dp)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(track.title, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(by, fontSize = 12.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (toggle != null) WidgetGlyph(if (track.playing) "pause" else "play", PaletteTheme.ink, 22)
        }
    }
}

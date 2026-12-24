package dev.tinycast.android

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*

/** Opens the file only when the user presses Play, and lets go of it when the preview closes. */
internal class FilePlayer(private val context: Context, private val uri: Uri, private val scope: CoroutineScope) {
    var playing by mutableStateOf(false); private set
    var started by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    var position by mutableIntStateOf(0)
    private var player: MediaPlayer? = null
    private var prepared = false
    private var opening: Job? = null
    private var surface: Surface? = null
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(sound)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }.build()

    fun toggle() { if (playing) pause() else if (prepared) resume() else if (opening == null) open() }
    private fun open() {
        failed = false
        opening = scope.launch {
            val next = MediaPlayer()
            player = next
            try {
                next.setAudioAttributes(sound)
                next.setOnPreparedListener { prepared = true; next.setSurface(surface); if (position > 0) next.seekTo(position); resume() }
                next.setOnCompletionListener { position = 0; pause(); next.seekTo(0) }
                next.setOnErrorListener { _, _, _ -> fail(); true }
                withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openFileDescriptor(uri, "r")).use { next.setDataSource(it.fileDescriptor) } }
                next.prepareAsync()
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { fail() }
        }
    }
    private fun fail() { release(); failed = true }
    private fun resume() {
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        player?.start(); started = true; playing = true
    }
    fun pause() {
        // A file still being opened would otherwise start by itself after the user has left.
        if (!playing) { if (opening != null && !prepared) release(); return }
        playing = false
        player?.pause(); audio.abandonAudioFocusRequest(focus)
    }
    fun seek(to: Int) { position = to; if (prepared) player?.seekTo(to) }
    fun tick() { if (playing) player?.let { position = it.currentPosition } }
    fun show(next: Surface?) { surface = next; player?.setSurface(next) }
    fun release() {
        opening?.cancel(); opening = null
        prepared = false; playing = false; started = false
        audio.abandonAudioFocusRequest(focus)
        player?.release(); player = null
    }
}

private fun clock(milliseconds: Int) = android.text.format.DateUtils.formatElapsedTime(milliseconds / 1000L)

@Composable
internal fun FileMedia(command: Command, media: FileContent.Media, frame: Modifier, pictureHeight: Dp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember(command.payload) { FilePlayer(context.applicationContext, Uri.parse(command.payload), scope) }
    val lifecycle = (LocalActivity.current as? ComponentActivity)?.lifecycle
    DisposableEffect(player, lifecycle) {
        val leave = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) player.pause() }
        lifecycle?.addObserver(leave)
        onDispose { lifecycle?.removeObserver(leave); player.release() }
    }
    LaunchedEffect(player.playing) { while (player.playing) { player.tick(); delay(250) } }
    Column(frame.testTag("file-preview-media")) {
        Box(Modifier.fillMaxWidth().height(pictureHeight), contentAlignment = Alignment.Center) {
            val poster = remember(media) { media.poster?.asImageBitmap() }
            val ratio = poster?.let { it.width.toFloat() / it.height } ?: media.ratio
            if (media.video) AndroidView(factory = { TextureView(it).apply { isOpaque = false; surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                private var surface: Surface? = null
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) { surface = Surface(texture).also(player::show) }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { player.show(null); surface?.release(); return true }
            } } }, modifier = Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true))
            if (!player.started) {
                if (poster != null) Image(poster, tr(R.string.files_first_frame_of, command.title), Modifier.fillMaxSize())
                else Glyph(if (media.video) "play" else "sound", PaletteTheme.secondary, 48)
            } else if (!media.video) Glyph("sound", PaletteTheme.accent, 48)
        }
        if (player.failed) Text(tr(R.string.files_this_file_cant_be_played), fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 12.dp).testTag("file-media-problem"))
        Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = player::toggle, modifier = Modifier.size(48.dp).semantics { contentDescription = if (player.playing) tr(R.string.files_pause) else tr(R.string.files_play) }.testTag("file-media-play")) {
                Glyph(if (player.playing) "pause" else "play", PaletteTheme.ink, 20) }
            Slider(player.position.toFloat().coerceIn(0f, media.duration.coerceAtLeast(1).toFloat()), { player.seek(it.toInt()) }, valueRange = 0f..media.duration.coerceAtLeast(1).toFloat(),
                modifier = Modifier.weight(1f).semantics { contentDescription = tr(R.string.files_position) }.testTag("file-media-position"))
            Text("${clock(player.position)} / ${clock(media.duration)}", fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(start = 10.dp).testTag("file-media-time"))
        }
    }
}

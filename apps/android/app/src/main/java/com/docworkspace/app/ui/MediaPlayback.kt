package com.docworkspace.app.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.Locale
import kotlinx.coroutines.delay

private fun playbackTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

@Composable
private fun PlaybackControls(
    position: Long,
    duration: Long,
    playing: Boolean,
    enabled: Boolean,
    onPlayPause: () -> Unit,
    onSeekFraction: (Float) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(DocColors.Background)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        val fraction = if (duration > 0) (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
        Slider(
            value = fraction,
            onValueChange = onSeekFraction,
            enabled = enabled && duration > 0,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Playback position" },
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                playbackTime(position),
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Muted,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.width(52.dp),
            )
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(if (enabled) DocColors.Accent else DocColors.AccentSoft)
                    .clickable(enabled = enabled, onClick = onPlayPause)
                    .semantics {
                        contentDescription = if (playing) "Pause" else "Play"
                        role = Role.Button
                    },
                contentAlignment = Alignment.Center,
            ) {
                DocIcon(
                    if (playing) DocIconKind.MediaPause else DocIconKind.MediaPlay,
                    if (enabled) Color.White else DocColors.Muted,
                    size = 23.dp,
                    strokeWidth = 2f,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                playbackTime(duration),
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Muted,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.End,
                modifier = Modifier.width(52.dp),
            )
        }
    }
}

/**
 * What a playback surface plays. A verified local copy is authoritative bytes;
 * a host stream is presentation playback over the pinned, authenticated
 * connection — it is never stored and never masquerades as the original,
 * exactly like a PC preview. Nothing about the distinction is hidden: the
 * viewer's provenance line says which one is playing.
 */
sealed interface PlaybackSource {
    val key: String

    class VerifiedFile(val file: File) : PlaybackSource {
        override val key: String get() = file.absolutePath
    }

    class HostStream(val url: String, val client: okhttp3.OkHttpClient, val token: String?) : PlaybackSource {
        override val key: String get() = url
    }
}

/**
 * One ExoPlayer-backed implementation for audio and video. ExoPlayer owns the
 * codec, surface and seek state machine; seeking to a restored position is a
 * real playback position, not a label painted over a zero-offset player.
 */
@Composable
private fun ExoMediaPlayback(
    source: PlaybackSource,
    name: String,
    video: Boolean,
    startPosition: Int,
    onPosition: (Int) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    var prepared by remember(source.key) { mutableStateOf(false) }
    var position by remember(source.key) { mutableLongStateOf(startPosition.toLong()) }
    var duration by remember(source.key) { mutableLongStateOf(0L) }
    var playing by remember(source.key) { mutableStateOf(false) }
    var firstFrameRendered by remember(source.key) { mutableStateOf(false) }
    val latestPosition by rememberUpdatedState(position)
    val latestError by rememberUpdatedState(onError)

    val player = remember(source.key) {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(if (video) C.AUDIO_CONTENT_TYPE_MOVIE else C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val builder = ExoPlayer.Builder(context.applicationContext)
            .setAudioAttributes(audioAttributes, true)
        when (source) {
            is PlaybackSource.HostStream -> {
                // Streaming rides the same pinned TLS client as every host
                // call, with the bearer token as a default header; identity is
                // the pinned certificate, exactly as elsewhere.
                val factory = OkHttpDataSource.Factory(source.client)
                if (source.token != null) {
                    factory.setDefaultRequestProperties(mapOf("Authorization" to "Bearer ${source.token}"))
                }
                builder.setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(factory))
            }
            is PlaybackSource.VerifiedFile -> builder
        }
        builder.build()
    }

    DisposableEffect(player, source.key) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    prepared = true
                    val playerDuration = player.duration
                    if (playerDuration > 0) duration = playerDuration
                }
                if (playbackState == Player.STATE_ENDED) {
                    playing = false
                    if (duration > 0) position = duration
                    // A finished title resumes from the start next time, not
                    // from one frame before the end credits.
                    onPosition(0)
                }
            }

            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val kind = if (video) "video" else "audio"
                latestError("Android could not play this $kind (${error.errorCodeName}). The verified file is still intact; open it in a media app instead.")
            }
        }
        player.addListener(listener)
        val itemUri = when (source) {
            is PlaybackSource.VerifiedFile -> Uri.fromFile(source.file)
            is PlaybackSource.HostStream -> Uri.parse(source.url)
        }
        player.setMediaItem(
            MediaItem.fromUri(itemUri),
            startPosition.toLong().coerceAtLeast(0L),
        )
        player.playWhenReady = false
        player.prepare()
        onDispose {
            runCatching {
                // Leaving within the last moments counts as finished: resume
                // from the start next time rather than one frame before the end.
                val resume = if (duration > 0 && latestPosition >= duration - 2000) 0L else latestPosition
                onPosition(resume.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
            }
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(player) {
        while (true) {
            runCatching {
                if (player.isPlaying) {
                    position = player.currentPosition.coerceAtLeast(0L)
                }
                playing = player.isPlaying
                if (player.duration > 0) duration = player.duration
            }
            delay(250)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                runCatching {
                    position = player.currentPosition.coerceAtLeast(0L)
                    player.pause()
                }
                playing = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(if (video) Color.Black else DocColors.Background)
                .semantics {
                    contentDescription = if (video) "$name video player" else "$name audio player"
                },
        ) {
            if (video) {
                AndroidView(
                    factory = { viewContext ->
                        PlayerView(viewContext).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            this.player = player
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { it.player = null },
                )
                if (!firstFrameRendered) {
                    Box(
                        Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(DocRadii.lg))
                            .background(DocColors.Elevated.copy(alpha = 0.92f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = DocColors.Accent,
                            )
                            Spacer(Modifier.size(10.dp))
                            Text(
                                "Preparing the video…",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                        }
                    }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier
                            .size(92.dp)
                            .clip(CircleShape)
                            .background(DocColors.AccentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        DocIcon(DocIconKind.MediaAudio, DocColors.Accent, size = 44.dp, strokeWidth = 1.55f)
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        name,
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                        maxLines = 2,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (prepared) "Ready to play" else "Preparing the audio…",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                }
            }
        }

        Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            PlaybackControls(
                position = position,
                duration = duration,
                playing = playing,
                enabled = prepared,
                onPlayPause = {
                    runCatching {
                        if (player.isPlaying) {
                            position = player.currentPosition.coerceAtLeast(0L)
                            player.pause()
                        } else {
                            if (duration > 0 && position >= duration - 250) position = 0
                            player.seekTo(position)
                            player.play()
                        }
                    }
                },
                onSeekFraction = { fraction ->
                    if (duration > 0) {
                        val target = (fraction.toDouble() * duration.toDouble()).toLong().coerceIn(0L, duration)
                        position = target
                        player.seekTo(target)
                        onPosition(target.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    }
                },
            )
        }
    }
}

@Composable
fun VideoPlayback(
    source: PlaybackSource,
    name: String,
    startPosition: Int,
    onPosition: (Int) -> Unit,
    onError: (String) -> Unit,
) {
    ExoMediaPlayback(source, name, true, startPosition, onPosition, onError)
}

@Composable
fun AudioPlayback(
    source: PlaybackSource,
    name: String,
    startPosition: Int,
    onPosition: (Int) -> Unit,
    onError: (String) -> Unit,
) {
    ExoMediaPlayback(source, name, false, startPosition, onPosition, onError)
}

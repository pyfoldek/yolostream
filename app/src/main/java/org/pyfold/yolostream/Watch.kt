package org.pyfold.yolostream

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Immutable
data class Track(val name: String, val on: Boolean, val group: Int, val index: Int)

@Immutable
data class Film(
    val name: String = "",
    val line: String = "",
    val back: String? = null,
    val source: Source? = null,
    val sources: List<Source> = emptyList(),
    val playing: Boolean = false,
    val waiting: Boolean = true,
    val stage: String = "",
    val at: Long = 0,
    val long: Long = 0,
    val loaded: Long = 0,
    val speed: Float = 1f,
    val aspect: Float = 16f / 9f,
    val error: String? = null,
    val sounds: List<Track> = emptyList(),
    val inner: List<Track> = emptyList(),
    val outer: List<Sub> = emptyList(),
    val sub: String? = null,
    val delay: Long = 0,
    val words: String? = null,
    val picture: Bitmap? = null,
    val next: Episode? = null,
    val torrent: Torrents.State? = null,
    val sleep: Int = 0,
    val series: Boolean = false,
)

/** One evening before the screen: the player, its tracks, and what the core has to know about it. */
@OptIn(UnstableApi::class)
class Watch(private val context: Context, private val app: App, private val scope: CoroutineScope, private var play: Play) {
    private val mine = MutableStateFlow(Film())
    val film: StateFlow<Film> = mine
    private val settings get() = app.store.settings.value
    private val secret = settings.privacy.incognito

    private val player = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true))
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(20_000, 90_000, 900, 2_500).setPrioritizeTimeOverSizeThresholds(true).build())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build()
    private val session = MediaSession.Builder(context, player).setId("film").build()
    private var cues: List<Cue> = emptyList()
    private var opening: Job? = null
    private var tried = mutableSetOf<Source>()
    private var sleepAt = 0L
    private var subJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(on: Boolean) {
            mine.update { it.copy(playing = on) }
            if (!secret) app.engine.paused(!on)
        }

        override fun onPlaybackStateChanged(state: Int) {
            mine.update { it.copy(waiting = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE && it.error == null, stage = if (state == Player.STATE_READY) "" else it.stage) }
            if (state == Player.STATE_ENDED) {
                if (!secret) {
                    app.engine.time(player.duration, player.duration)
                    app.engine.ended()
                }
                if (settings.player.next && mine.value.next != null) next()
            }
        }

        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width > 0 && size.height > 0) mine.update { it.copy(aspect = size.width * size.pixelWidthHeightRatio / size.height) }
        }

        override fun onTracksChanged(tracks: Tracks) = readTracks(tracks)

        override fun onCues(group: CueGroup) {
            if (cues.isNotEmpty()) return
            mine.update { f ->
                f.copy(words = group.cues.mapNotNull { it.text?.toString() }.joinToString("\n").ifEmpty { null }, picture = group.cues.firstNotNullOfOrNull { it.bitmap })
            }
        }

        override fun onPlayerError(e: PlaybackException) = failed(reason(e))
    }

    init {
        player.addListener(listener)
        open(play)
        scope.launch {
            while (true) {
                tick()
                delay(250)
            }
        }
        scope.launch {
            // the core likes to hear of the time, though not at every frame
            while (true) {
                delay(8_000)
                report()
            }
        }
    }

    fun report() {
        if (!secret && player.duration > 0 && player.playbackState != Player.STATE_ENDED) app.engine.time(player.currentPosition, player.duration)
    }

    private fun tick() {
        val at = player.currentPosition
        val f = mine.value
        if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
            sleepAt = 0
            player.pause()
        }
        mine.value = f.copy(
            at = at, long = player.duration.coerceAtLeast(0), loaded = player.bufferedPosition,
            words = if (cues.isNotEmpty()) Subs.at(cues, at - f.delay) else f.words,
            torrent = if (f.source?.kind == Kind.TORRENT) app.torrents.state() else null,
            sleep = if (sleepAt > 0) ((sleepAt - System.currentTimeMillis()) / 60_000 + 1).toInt() else 0,
        )
    }

    private fun open(p: Play, from: Long = -1) {
        play = p
        opening?.cancel()
        player.stop()
        setCues(emptyList())
        val d = p.details
        val e = d.episodes.firstOrNull { it.id == d.videoId }
        val s = p.source
        mine.value = Film(
            d.title.name, e?.let { "${it.season}×${it.number} · ${it.name}" } ?: d.title.year.orEmpty(), e?.picture ?: d.title.back, s,
            Picker.sorted(d.sources.filter { it.kind == Kind.DIRECT || it.kind == Kind.TORRENT && settings.privacy.torrents }, settings.choice, settings.privacy.torrents),
            stage = if (s.kind == Kind.TORRENT) "Ищу раздающих" else "Подключаюсь", next = after(d, e), sleep = mine.value.sleep, series = e != null,
        )
        opening = scope.launch {
            try {
                val at = if (from >= 0) from else if (secret) 0 else app.engine.watch(s, d)
                val factory: DataSource.Factory
                val uri: Uri
                if (s.kind == Kind.TORRENT) {
                    withContext(Dispatchers.IO) { app.torrents.open(s) }
                    mine.update { it.copy(stage = "Набираю начало") }
                    uri = Uri.parse("torrent://film")
                    factory = DataSource.Factory { app.torrents.source() }
                } else {
                    val real = withContext(Dispatchers.IO) { app.lampac.resolve(s) }
                    if (real.subs.isNotEmpty()) mine.update { it.copy(outer = (real.subs + it.outer).distinctBy { x -> x.url }) }
                    uri = Uri.parse(real.url)
                    val http = withContext(Dispatchers.IO) { app.net.streams }
                    factory = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(http).setDefaultRequestProperties(real.headers))
                }
                val item = MediaItem.Builder().setUri(uri).setMimeType(mime(uri)).setMediaMetadata(
                    MediaMetadata.Builder().setTitle(if (secret) "YoloStream" else d.title.name).setSubtitle(if (secret) null else mine.value.line).build(),
                ).build()
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setPreferredAudioLanguage(settings.choice.language.ifEmpty { null })
                    .setPreferredTextLanguage(settings.player.subtitles)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !settings.player.subtitlesOn)
                    .clearOverrides().build()
                player.setMediaSource(DefaultMediaSourceFactory(factory).createMediaSource(item), at.coerceAtLeast(0))
                player.prepare()
                player.play()
            } catch (x: kotlinx.coroutines.CancellationException) {
                throw x
            } catch (x: Exception) {
                failed(x.message ?: "Источник не открылся")
            }
        }
        subJob?.cancel()
        subJob = scope.launch {
            val id = d.videoId ?: d.title.id
            val list = Subs.find(app.net, app.engine.addons.value, d.title.type, id)
            mine.update { it.copy(outer = (it.outer + list).distinctBy { x -> x.url }.sortedBy { x -> if (Subs.same(x.lang, settings.player.subtitles)) 0 else 1 }) }
            if (settings.player.subtitlesOn) {
                delay(1500)
                if (mine.value.inner.none { it.on }) list.firstOrNull { Subs.same(it.lang, settings.player.subtitles) }?.let(::choose)
            }
        }
    }

    private fun failed(text: String) {
        tried += play.source
        // a dead link is not the end of the evening: the next best one takes over
        val other = if (settings.choice.auto && tried.size < 4 && player.currentPosition < 5_000) {
            Picker.best(mine.value.sources.filter { it !in tried }, settings.choice, settings.privacy.torrents, play.source.group)
        } else {
            null
        }
        if (other != null) {
            app.engine.say("Источник не отвечает, беру другой")
            open(play.copy(source = other))
        } else {
            mine.update { it.copy(error = text, waiting = false, stage = "") }
        }
    }

    /** A server in between may hide the ending of the name, and with it the kind of the stream. */
    private fun mime(uri: Uri): String? = uri.toString().lowercase().let {
        when {
            ".m3u8" in it -> MimeTypes.APPLICATION_M3U8
            ".mpd" in it -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    private fun reason(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> (e.cause as? Blocked ?: e.cause?.cause as? Blocked)?.message ?: "Нет связи с источником"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Источник отказал"
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "Файла больше нет"
        in 4000..4999 -> "Телефон не умеет показывать этот формат"
        in 3000..3999 -> "Файл повреждён или это не видео"
        else -> "Не получилось: ${e.errorCodeName}"
    }

    private fun after(d: Details, e: Episode?): Episode? {
        if (e == null) return null
        return d.episodes.filter { it.season > 0 && !it.soon }.sortedWith(compareBy({ it.season }, { it.number }))
            .firstOrNull { it.season > e.season || it.season == e.season && it.number > e.number }
    }

    fun next() {
        val e = mine.value.next ?: return
        report()
        opening?.cancel()
        player.stop()
        val group = play.source.group
        mine.update { it.copy(stage = "Готовлю: ${e.name}", waiting = true, error = null, words = null, picture = null) }
        opening = scope.launch {
            app.engine.open(play.details.title, e.id)
            fun fits(d: Details?) = d != null && d.videoId == e.id && d.asked > 0
            // the same release, if it is there, is worth no more waiting
            val d = withTimeoutOrNull(12_000) {
                app.engine.details.first { fits(it) && (it!!.waiting == 0 || group != null && it.sources.any { s -> s.group == group }) }
            } ?: app.engine.details.value.takeIf(::fits)
            val s = d?.let { Picker.best(it.sources, settings.choice, settings.privacy.torrents, group) }
            if (d == null || s == null) mine.update { it.copy(error = "Для следующей серии нет источника", waiting = false, stage = "") }
            else {
                tried.clear()
                // this job ends here, and the new one must not be cancelled with it
                scope.launch { open(Play(d, s)) }
            }
        }
    }

    fun switch(s: Source) {
        tried.clear()
        open(play.copy(source = s), player.currentPosition.takeIf { it > 0 } ?: -1)
    }

    fun again() = switch(play.source)

    fun toggle() = if (player.playWhenReady) player.pause() else player.play()
    fun pause() = player.pause()

    fun seek(to: Long) {
        val end = player.duration
        val at = if (end > 0) to.coerceIn(0, end) else to.coerceAtLeast(0)
        player.seekTo(at)
        mine.update { it.copy(at = at) }
        if (!secret && end > 0) app.engine.seek(at, end)
    }

    fun speed(x: Float) {
        player.setPlaybackSpeed(x)
        mine.update { it.copy(speed = x) }
    }

    fun sleep(minutes: Int) {
        sleepAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0
        tick()
    }

    fun shift(ms: Long) = mine.update { it.copy(delay = if (ms == 0L) 0 else it.delay + ms) }

    fun show(on: SurfaceView) = player.setVideoSurfaceView(on)
    fun hide(on: SurfaceView) = player.clearVideoSurfaceView(on)

    private fun readTracks(all: Tracks) {
        fun of(type: Int): List<Track> = all.groups.withIndex().filter { it.value.type == type }.flatMap { (g, group) ->
            (0 until group.length).filter { group.isTrackSupported(it, true) }.map { Track(label(group.getTrackFormat(it)), group.isTrackSelected(it), g, it) }
        }
        mine.update { it.copy(sounds = of(C.TRACK_TYPE_AUDIO), inner = of(C.TRACK_TYPE_TEXT)) }
    }

    private fun label(f: Format): String = listOfNotNull(
        f.language?.let(Subs::name), f.label,
        when (f.channelCount) {
            2 -> "стерео"
            6 -> "5.1"
            8 -> "7.1"
            else -> null
        },
    ).distinct().joinToString(" · ").ifEmpty { "Дорожка" }

    fun choose(t: Track, type: Int) {
        val group = player.currentTracks.groups.getOrNull(t.group) ?: return
        if (type == C.TRACK_TYPE_TEXT) setCues(emptyList())
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, t.index)).build()
        if (type == C.TRACK_TYPE_TEXT) mine.update { it.copy(sub = null) }
    }

    fun choose(s: Sub) {
        scope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { Subs.parse(app.net.text(s.url)) }.getOrDefault(emptyList()) }
            if (list.isEmpty()) return@launch app.engine.say("Эти субтитры не открылись")
            silence()
            setCues(list)
            mine.update { it.copy(sub = s.url) }
        }
    }

    fun silence() {
        setCues(emptyList())
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    private fun setCues(list: List<Cue>) {
        cues = list
        mine.update { it.copy(words = null, picture = null, sub = null) }
    }

    fun close() {
        report()
        session.release()
        player.release()
        if (!secret) app.engine.leave()
        app.scope.launch(Dispatchers.IO) { app.torrents.close() }
    }
}

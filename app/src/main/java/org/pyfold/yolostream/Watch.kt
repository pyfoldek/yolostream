package org.pyfold.yolostream

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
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
    /** Where to jump to from here, when this part is known to be an opening or advertising. */
    val skip: Long? = null,
    val boost: Int = 0,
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
    /** The end of the episode is the time to sleep. */
    private var sleepAfter = false
    private var skips: List<Skip> = emptyList()
    private var jumped = mutableSetOf<Skip>()
    private var heard = false
    private var ahead = false
    private var loud: LoudnessEnhancer? = null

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
                if (sleepAfter) sleep(0) else if (settings.player.next && mine.value.next != null) next()
            }
        }

        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width > 0 && size.height > 0) mine.update { it.copy(aspect = size.width * size.pixelWidthHeightRatio / size.height) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            readTracks(tracks)
            native(tracks)
        }

        override fun onCues(group: CueGroup) {
            if (cues.isNotEmpty()) return
            mine.update { f ->
                f.copy(words = group.cues.mapNotNull { it.text?.toString() }.joinToString("\n").ifEmpty { null }, picture = group.cues.firstNotNullOfOrNull { it.bitmap })
            }
        }

        override fun onPlayerError(e: PlaybackException) = failed(reason(e))
    }

    init {
        player.audioSessionId = context.getSystemService(AudioManager::class.java).generateAudioSessionId()
        player.addListener(listener)
        if (settings.player.boost > 0) boost(settings.player.boost)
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
        val group = play.source.group
        val id = play.details.title.id
        if (!secret && mine.value.series && group != null && player.currentPosition > 60_000 && settings.voices[id] != group) app.store.change { it.copy(voices = it.voices.keep(id, group)) }
    }

    private val season: String? get() = play.details.let { d -> d.episodes.firstOrNull { it.id == d.videoId }?.let { "${d.title.id}:${it.season}" } }

    private fun tick() {
        val at = player.currentPosition
        val f = mine.value
        if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
            sleepAt = 0
            player.pause()
        }
        val here = skips.firstOrNull { at >= it.from && at < it.to - 1_500 }
        if (here != null && player.playWhenReady && (if (here.ad) settings.player.ads else settings.player.intro) && jumped.add(here)) player.seekTo(here.to)
        // the next episode looks for its sources while this one ends
        val end = player.duration
        if (!ahead && f.next != null && app.loads.done(f.next.id) == null && settings.player.next && end > 600_000 && end - at in 1..100_000) {
            ahead = true
            app.engine.open(play.details.title, f.next.id)
        }
        mine.value = f.copy(
            skip = here?.to,
            at = at, long = player.duration.coerceAtLeast(0), loaded = player.bufferedPosition,
            words = if (cues.isNotEmpty()) Subs.at(cues, at - f.delay) else f.words,
            torrent = if (f.source?.kind == Kind.TORRENT) app.torrents.state() else null,
            sleep = if (sleepAfter) -1 else if (sleepAt > 0) ((sleepAt - System.currentTimeMillis()) / 60_000 + 1).toInt() else 0,
        )
    }

    private fun open(p: Play, from: Long = -1) {
        play = p
        opening?.cancel()
        player.stop()
        setCues(emptyList())
        heard = false
        ahead = false
        jumped.clear()
        val d = p.details
        val e = d.episodes.firstOrNull { it.id == d.videoId }
        val s = p.source
        learn(s.skips)
        mine.value = Film(
            d.title.label, e?.let { "${it.season}×${it.number} · ${it.name}" } ?: d.title.year.orEmpty(), e?.picture ?: d.title.back, s,
            Picker.sorted(d.sources.filter { it.kind == Kind.DIRECT || it.kind == Kind.TORRENT && settings.privacy.torrents }, settings.choice, settings.privacy.torrents),
            stage = if (s.kind == Kind.TORRENT) "Ищу раздающих" else "Подключаюсь", next = after(d, e), sleep = mine.value.sleep, series = e != null, boost = mine.value.boost,
        )
        opening = scope.launch {
            try {
                val at = if (from >= 0) from else if (secret) 0 else app.engine.watch(s, d)
                val factory: DataSource.Factory
                val uri: Uri
                val kept = s.local?.let(app.loads::done)?.request()
                if (kept != null) {
                    uri = kept.uri
                    factory = withContext(Dispatchers.IO) { app.loads.reader() }
                } else if (s.kind == Kind.TORRENT) {
                    withContext(Dispatchers.IO) { app.torrents.open(s) }
                    mine.update { it.copy(stage = "Набираю начало") }
                    uri = Uri.parse("torrent://film")
                    factory = DataSource.Factory { app.torrents.source() }
                } else {
                    val real = withContext(Dispatchers.IO) { app.lampac.resolve(s) }
                    if (real.skips.isNotEmpty()) learn(real.skips)
                    if (real.subs.isNotEmpty()) mine.update { it.copy(outer = (real.subs + it.outer).distinctBy { x -> x.url }) }
                    uri = Uri.parse(real.url)
                    val http = withContext(Dispatchers.IO) { app.net.streams }
                    factory = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(http).setDefaultRequestProperties(real.headers))
                }
                val item = (kept?.toMediaItem()?.buildUpon() ?: MediaItem.Builder().setUri(uri).setMimeType(mime(uri))).setMediaMetadata(
                    MediaMetadata.Builder().setTitle(if (secret) "YoloStream" else d.title.label).setSubtitle(if (secret) null else mine.value.line).build(),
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

    /** What the source has marked, and the opening the user has jumped over before. */
    private fun learn(marked: List<Skip>) {
        val own = season?.let(settings.intros::get)?.takeIf { it.size == 2 }?.let { Skip((it[0] - 2_000).coerceAtLeast(0), it[1], false) }
        skips = marked + listOfNotNull(own.takeIf { marked.none { m -> !m.ad } })
    }

    private fun speaks(f: Format, language: String): Boolean {
        if (f.language?.let { Subs.same(it, language) } == true) return true
        val label = f.label ?: return false
        val named = Picker.read(label).languages
        return language in named || language == "ru" && named.isEmpty() && f.language.let { it == null || it == "und" } && label.lowercase().let { l -> l.any { it in 'а'..'я' } && "ориг" !in l }
    }

    /** Files often forget to say which voice is which, so it is looked for by name as well. Once for a film: then the user decides. */
    private fun native(tracks: Tracks) {
        val want = settings.choice.language
        val groups = tracks.groups.withIndex().filter { it.value.type == C.TRACK_TYPE_AUDIO }
        if (heard || want.isEmpty() || groups.isEmpty()) return
        heard = true
        val all = groups.flatMap { (g, x) -> (0 until x.length).filter { x.isTrackSupported(it, true) }.map { Triple(x.getTrackFormat(it), x.isTrackSelected(it), Track("", false, g, it)) } }
        val now = all.firstOrNull { it.second } ?: return
        if (speaks(now.first, want)) return
        val other = all.firstOrNull { speaks(it.first, want) && it.first.label.orEmpty().lowercase().let { l -> "коммент" !in l && "comment" !in l } }
        if (other != null) return choose(other.third, C.TRACK_TYPE_AUDIO)
        val foreign = now.first.language.let { it != null && it != "und" } || play.source.facts.languages.isNotEmpty()
        if (!foreign || want in play.source.facts.languages || !settings.player.rescue || settings.player.subtitlesOn) return
        val asked = play
        scope.launch {
            // subtitles come from the addons a little later than the film
            val s = withTimeoutOrNull(9_000) { film.first { f -> f.outer.any { Subs.same(it.lang, want) } } }?.outer?.firstOrNull { Subs.same(it.lang, want) } ?: return@launch
            if (asked === play && mine.value.sub == null) {
                choose(s)
                app.engine.say("Озвучки нет, включаю субтитры")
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
        app.loads.done(e.id)?.let {
            tried.clear()
            return open(Play(play.details.copy(videoId = e.id), it.source()))
        }
        opening?.cancel()
        player.stop()
        val group = play.source.group
        mine.update { it.copy(stage = "Готовлю: ${e.name}", waiting = true, error = null, words = null, picture = null) }
        opening = scope.launch {
            if (app.engine.details.value?.videoId != e.id) app.engine.open(play.details.title, e.id)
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
        val was = player.currentPosition
        // one long jump near the beginning of an episode is the opening
        val key = season
        if (!secret && key != null && was in 0..420_000 && at - was in 40_000..200_000 && skips.none { !it.ad && was in it.from..it.to }) {
            app.store.change { it.copy(intros = it.intros.keep(key, listOf(was, at))) }
        }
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
        sleepAfter = minutes < 0
        tick()
    }

    fun boost(db: Int) {
        // some phones have no such effect
        runCatching {
            val l = loud ?: LoudnessEnhancer(player.audioSessionId).also { loud = it }
            l.setTargetGain(db * 100)
            l.enabled = db > 0
            mine.update { it.copy(boost = db) }
        }.onFailure { app.engine.say("Телефон не умеет делать громче") }
        if (settings.player.boost != db) app.store.change { it.copy(player = it.player.copy(boost = db)) }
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
        runCatching { loud?.release() }
        session.release()
        player.release()
        if (!secret) app.engine.leave()
        app.scope.launch(Dispatchers.IO) { app.torrents.close() }
    }
}

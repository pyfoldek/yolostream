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
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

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
    /** A few words over the picture. */
    val note: String? = null,
    /** The beginning of advertising is marked, the end is awaited. */
    val marking: Boolean = false,
    val party: Party? = null,
)

/** One evening before the screen: the player, its tracks, and what the core has to know about it. */
@OptIn(UnstableApi::class)
class Watch(private val context: Context, private val app: App, private val scope: CoroutineScope, private var play: Play) {
    private val mine = MutableStateFlow(Film())
    val film: StateFlow<Film> = mine
    private val settings get() = app.store.settings.value
    /** A guest leaves no trace: the film is not theirs. */
    private val guest = play.join != null
    private val secret = settings.privacy.incognito || guest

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
    private var noteUntil = 0L
    private var adFrom = -1L
    /** The last place that was really seen, to go on from when a source dies. */
    private var last = 0L
    private var stalled = 0L
    private var retried = false
    private class Spare(val from: Source, val real: Source, val at: Long)
    private var spare: Spare? = null
    private var sparing: Job? = null
    /** The link that is playing now. */
    private var live: Source? = null
    private var room: Room? = null
    private var party: Job? = null
    private var seen = RoomState()
    private var heardId = -1
    private var sending = 0
    private var making = false

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(on: Boolean) {
            mine.update { it.copy(playing = on) }
            if (!secret) app.engine.paused(!on)
        }

        override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
            // headphones pulled out: the room must not start the film again on the speaker
            if (!ready && room != null && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)) {
                push(false, player.currentPosition)
            }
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
        open(play, if (guest) 0 else -1)
        play.join?.let { attach(Room(app.net.client, it)) }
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
        if (here != null && player.playWhenReady && (if (here.ad) settings.player.ads else settings.player.intro) && jumped.add(here)) {
            player.seekTo(here.to)
            if (room != null) push(seen.playing, here.to)
        }
        watchOver()
        if (noteUntil > 0 && System.currentTimeMillis() > noteUntil) {
            noteUntil = 0
            mine.update { it.copy(note = null) }
        }
        // the next episode looks for its sources while this one ends
        val end = player.duration
        if (!ahead && f.next != null && app.loads.done(f.next.id) == null && settings.player.next && end > 600_000 && end - at in 1..100_000) {
            ahead = true
            app.engine.open(play.details.title, f.next.id)
        }
        mine.value = mine.value.copy(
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
        adFrom = -1
        stalled = 0
        live = null
        sparing?.cancel()
        last = from.coerceAtLeast(0)
        val d = p.details
        val e = d.episodes.firstOrNull { it.id == d.videoId }
        val s = p.source
        learn(s.skips)
        mine.value = Film(
            d.title.label, e?.let { "${it.season}×${it.number} · ${it.name}" } ?: d.title.year ?: if (guest) s.text else "", e?.picture ?: d.title.back, s,
            Picker.sorted(d.sources.filter { it.kind == Kind.DIRECT || it.kind == Kind.TORRENT && settings.privacy.torrents }, settings.choice, settings.privacy.torrents),
            stage = if (s.kind == Kind.TORRENT) "Ищу раздающих" else "Подключаюсь", next = after(d, e), sleep = mine.value.sleep, series = e != null, boost = mine.value.boost, party = mine.value.party,
        )
        opening = scope.launch {
            try {
                val at = if (from >= 0) from else if (secret) 0 else app.engine.watch(s, d)
                last = at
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
                    val real = spare?.takeIf { it.from == s && System.currentTimeMillis() - it.at < 240_000 }?.real ?: withContext(Dispatchers.IO) { app.lampac.resolve(s) }
                    spare = null
                    live = real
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
                offer(at)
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
        val ads = settings.ads[adKey].orEmpty().chunked(2).filter { it.size == 2 }.map { Skip(it[0], it[1], true) }
        val own = season?.let(settings.intros::get)?.takeIf { it.size == 2 }?.let { Skip((it[0] - 2_000).coerceAtLeast(0), it[1], false) }
        skips = marked + ads + listOfNotNull(own.takeIf { marked.none { m -> !m.ad } })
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
        if (heard || groups.isEmpty()) return
        heard = true
        // what was chosen by hand last time comes before any guess
        settings.dubs[play.details.title.id]?.let { name ->
            groups.forEach { (g, x) -> (0 until x.length).firstOrNull { x.isTrackSupported(it, true) && label(x.getTrackFormat(it)) == name }?.let { return choose(Track(name, false, g, it), C.TRACK_TYPE_AUDIO) } }
        }
        if (want.isEmpty()) return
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
                tell("Озвучки нет, включаю субтитры")
            }
        }
    }

    private fun tell(text: String) {
        noteUntil = System.currentTimeMillis() + 3_500
        mine.update { it.copy(note = text) }
    }

    /** The next best, in the same voice when there is one. */
    private fun backup(): Source? {
        val rest = mine.value.sources.filter { it !in tried && it != play.source && it.kind == Kind.DIRECT }
        return Picker.best(rest.filter { it.text == play.source.text }, settings.choice, false, play.source.group) ?: Picker.best(rest, settings.choice, false, play.source.group)
    }

    /** A film that stands still is not waited for: the spare is got ready, then takes over. */
    private fun watchOver() {
        val state = player.playbackState
        if (state == Player.STATE_READY && player.isPlaying) last = player.currentPosition
        val s = play.source
        if (state != Player.STATE_BUFFERING || !player.playWhenReady || s.kind != Kind.DIRECT || s.local != null || guest || live == null || !settings.choice.auto) {
            stalled = 0
            return
        }
        val now = System.currentTimeMillis()
        if (stalled == 0L) stalled = now
        if (now - stalled > 5_000 && sparing?.isActive != true && spare == null) {
            val next = backup() ?: return
            sparing = scope.launch {
                try {
                    spare = Spare(next, withContext(Dispatchers.IO) { app.lampac.resolve(next) }, System.currentTimeMillis())
                } catch (x: java.io.IOException) {
                    tried += next
                }
            }
        }
        if (now - stalled > 15_000 && tried.size < 4 && backup() != null) {
            stalled = 0
            takeOver("Источник завис")
        }
    }

    private fun takeOver(why: String): Boolean {
        tried += play.source
        val other = spare?.from?.takeIf { it !in tried } ?: backup() ?: return false
        retried = false
        tell("$why, продолжаю из другого")
        open(play.copy(source = other), last.takeIf { it > 0 } ?: -1)
        return true
    }

    private fun failed(text: String) {
        val s = play.source
        // a link that has lived half a film has most likely only grown old
        if (!retried && last > 5_000 && s.kind == Kind.DIRECT && s.local == null) {
            retried = true
            return open(play, last)
        }
        if (settings.choice.auto && tried.size < 3 && !guest && takeOver("Источник не отвечает")) return
        mine.update { it.copy(error = text, waiting = false, stage = "") }
    }

    private val adKey: String get() = "${play.details.videoId ?: play.details.title.id}|${play.source.group ?: play.source.addon}"

    /** Pressed once where advertising begins, and again where it ends. */
    fun mark() {
        val now = player.currentPosition
        if (adFrom < 0) {
            adFrom = now
            mine.update { it.copy(marking = true) }
            return tell("Перемотай на конец рекламы и нажми ещё раз")
        }
        val from = adFrom
        adFrom = -1
        mine.update { it.copy(marking = false) }
        if (now - from !in 3_000L..300_000L) return tell("Не похоже на рекламу: от 3 секунд до 5 минут")
        val key = adKey
        app.store.change { it.copy(ads = it.ads.keep(key, it.ads[key].orEmpty() + listOf(from, now))) }
        val s = Skip(from, now, true)
        skips = skips + s
        jumped += s
        tell("Запомнил, дальше пропущу")
    }

    /** The voice chosen by hand stays for the film and the series. */
    fun pick(t: Track) {
        val id = play.details.title.id
        if (!secret) app.store.change { it.copy(dubs = it.dubs.keep(id, t.name)) }
        choose(t, C.TRACK_TYPE_AUDIO)
    }

    // watching together

    private fun media(): Media? {
        val real = live ?: return null
        val url = real.url?.takeIf { it.startsWith("http") } ?: return null
        return Media(url, real.headers, mine.value.name, mine.value.line, mine.value.back)
    }

    fun together() {
        if (room != null || making) return
        val m = media() ?: return tell("Вместе можно смотреть то, что идёт из Lampac, когда оно уже играет")
        making = true
        scope.launch {
            try {
                attach(Room.make(app.net.client, settings.lampac.token, m, player.currentPosition, player.playWhenReady))
                tell("Комната готова, отправь ссылку")
            } catch (x: java.io.IOException) {
                tell(x.message ?: "Комната не открылась")
            } finally {
                making = false
            }
        }
    }

    /** The maker has moved to another episode or source: the others follow. */
    private fun offer(at: Long) {
        val r = room?.takeIf { it.host } ?: return
        val m = media() ?: return tell("Это в комнату не передать")
        sending++
        scope.launch {
            try {
                r.send {
                    put("media", json.encodeToJsonElement(m))
                    put("at", at)
                    put("playing", true)
                }.let { sending--; follow(it) }
            } catch (x: java.io.IOException) {
                sending--
                tell("Комната не ответила")
            }
        }
    }

    private fun attach(r: Room) {
        room = r
        seen = RoomState()
        heardId = -1
        mine.update { it.copy(party = Party(host = r.host, link = r.link)) }
        party = scope.launch {
            // one question waits for news, the other says every two seconds how we are
            launch {
                while (true) {
                    try {
                        follow(r.look(seen.v))
                    } catch (x: RoomGone) {
                        return@launch leave("Комната закрыта")
                    } catch (x: java.io.IOException) {
                        delay(2_000)
                    }
                }
            }
            launch {
                while (true) {
                    delay(2_000)
                    try {
                        follow(r.send { put("loading", live != null && player.playbackState == Player.STATE_BUFFERING) })
                    } catch (x: java.io.IOException) {
                        // the other question will tell
                    }
                }
            }
        }
    }

    private fun follow(s: RoomState) {
        val r = room ?: return
        // answers may overtake one another, and an action of ours may still be on its way
        if (s.v < seen.v || sending > 0) return
        val before = seen
        seen = s
        val fresh = if (heardId < 0) emptyList() else s.said.filter { it.id > heardId && it.me != r.me }.map { it.text }
        heardId = s.said.lastOrNull()?.id ?: 0
        mine.update { f -> f.copy(party = f.party?.copy(people = s.people, waiting = s.waiting, said = (f.party.said + fresh).takeLast(4))) }
        if (fresh.isNotEmpty()) scope.launch {
            delay(6_000)
            mine.update { f -> f.copy(party = f.party?.copy(said = f.party.said.drop(fresh.size))) }
        }
        if (!r.host && s.media != null && before.n != 0 && s.n != before.n) return open(Play.room(r.code, s.media), s.position(r.serverNow()))
        val should = s.playing && !s.waiting
        if (player.playWhenReady != should) player.playWhenReady = should
        if (player.playbackState == Player.STATE_READY && player.duration > 0) {
            val at = s.position(r.serverNow()).coerceAtMost(player.duration)
            if (kotlin.math.abs(player.currentPosition - at) > if (should) 2_000 else 700) player.seekTo(at)
        }
    }

    private fun push(playing: Boolean, at: Long) {
        val r = room ?: return
        // shown at once, the server only confirms it
        seen = seen.copy(playing = playing, at = at, stamp = r.serverNow())
        sending++
        scope.launch {
            try {
                r.send {
                    put("playing", playing)
                    put("at", at)
                }.let { sending--; follow(it) }
            } catch (x: java.io.IOException) {
                sending--
                tell("Комната не ответила")
            }
        }
    }

    fun say(text: String) {
        val r = room ?: return
        mine.update { f -> f.copy(party = f.party?.copy(said = (f.party.said + text).takeLast(4))) }
        scope.launch {
            try {
                follow(r.send { put("say", text) })
                delay(6_000)
                mine.update { f -> f.copy(party = f.party?.copy(said = f.party.said.drop(1))) }
            } catch (x: java.io.IOException) {
                tell("Не отправилось")
            }
        }
    }

    fun leave(why: String = "Ты вышел из комнаты") {
        val r = room ?: return
        room = null
        party?.cancel()
        sending = 0
        mine.update { it.copy(party = null) }
        tell(why)
        if (r.host) app.scope.launch { runCatching { r.send { put("close", true) } } }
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
            retried = false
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
                retried = false
                // this job ends here, and the new one must not be cancelled with it
                scope.launch { open(Play(d, s)) }
            }
        }
    }

    fun switch(s: Source) {
        tried.clear()
        retried = false
        spare = null
        open(play.copy(source = s), player.currentPosition.takeIf { it > 0 } ?: -1)
    }

    fun again() = switch(play.source)

    fun toggle() {
        if (room == null) {
            if (player.playWhenReady) player.pause() else player.play()
            return
        }
        val on = !seen.playing
        player.playWhenReady = on && !seen.waiting
        push(on, player.currentPosition)
    }

    fun pause() {
        player.pause()
        if (room != null && seen.playing) push(false, player.currentPosition)
    }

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
        last = at
        mine.update { it.copy(at = at) }
        if (room != null) push(seen.playing, at)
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
        leave()
        runCatching { loud?.release() }
        session.release()
        player.release()
        if (!secret) app.engine.leave()
        app.scope.launch(Dispatchers.IO) { app.torrents.close() }
    }
}

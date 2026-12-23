package org.pyfold.yolostream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.AtomicFile
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import com.stremio.core.types.addon.ResourcePath
import com.stremio.core.types.addon.ResourceRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A server in between may hide the ending of the name, and with it the kind of the stream. */
fun mime(uri: Uri): String? = uri.toString().lowercase().let {
    when {
        ".m3u8" in it -> MimeTypes.APPLICATION_M3U8
        ".mpd" in it -> MimeTypes.APPLICATION_MPD
        else -> null
    }
}

/** A film or an episode on the phone, or on its way there. */
@Immutable
@Serializable
data class Load(
    /** The video, as the core calls it. */
    val id: String,
    val title: String,
    val type: String,
    val name: String,
    val ru: String? = null,
    val poster: String? = null,
    val back: String? = null,
    val year: Int = 0,
    val season: Int = 0,
    val episode: Int = 0,
    val episodeName: String = "",
    val picture: String? = null,
    /** The voice that was chosen, and the most lines of the picture. */
    val group: String? = null,
    val voice: String = "",
    val height: Int = 1080,
    val state: State = State.WAIT,
    val part: Float = 0f,
    val bytes: Long = 0,
    val error: String? = null,
    val url: String? = null,
    val mime: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val keys: List<List<Int>> = emptyList(),
    val skips: List<Skip> = emptyList(),
) {
    enum class State { WAIT, GOING, PAUSED, DONE, ERROR }

    val done: Boolean get() = state == State.DONE
    val series: Boolean get() = episode > 0
    val label: String get() = (if (Names.shown) ru else null) ?: name
    val line: String get() = if (series) "$season×$episode · $episodeName" else year.takeIf { it > 0 }?.toString().orEmpty()

    fun wanted() = Wanted(type, title, id, name, year, series, season, episode, ru)

    @OptIn(UnstableApi::class)
    fun request(): DownloadRequest? = url?.let {
        DownloadRequest.Builder(id, Uri.parse(it)).setMimeType(mime).setStreamKeys(keys.map { k -> StreamKey(k[0], k[1], k[2]) })
            // the address of a file changes with every question, the file does not
            .setCustomCacheKey(if (mime == null) "film:$id" else null).build()
    }

    /** What the player is given. */
    fun source() = Source(
        voice.ifEmpty { "На телефоне" }, voice.ifEmpty { label }, "На телефоне", Kind.DIRECT, url, group = group, facts = Facts(height, bytes),
        stream = Lampac.blank, request = Lampac.request(type, id), skips = skips, local = id,
    )

    companion object {
        fun of(d: Details, e: Episode?, s: Source?, height: Int) = Load(
            e?.id ?: d.title.id, d.title.id, d.title.type, d.title.name, Names.of(d.title.id), d.title.poster, d.title.back ?: Names.back(d.title.id),
            d.title.year?.take(4)?.toIntOrNull() ?: 0, e?.season ?: 0, e?.number ?: 0, e?.name.orEmpty(), e?.picture, s?.group, s?.text.orEmpty(), height,
        )

        /** Enough of the page of a film to play it without a connection. */
        fun details(x: Load, all: List<Load>): Details {
            val same = all.filter { it.title == x.title && it.done }.sortedWith(compareBy({ it.season }, { it.episode }))
            return Details(
                Title(x.title, x.type, x.name, x.poster, x.back, year = x.year.takeIf { it > 0 }?.toString()),
                episodes = if (x.series) same.map { Episode(it.id, it.episodeName, it.season, it.episode, it.picture, null, null, false, false, 0f) } else emptyList(),
                request = if (x.title.startsWith("tt")) ResourceRequest.newBuilder().setBase("https://v3-cinemeta.strem.io/manifest.json")
                    .setPath(ResourcePath.newBuilder().setResource("meta").setType(x.type).setId(x.title)).build() else null,
                videoId = x.id,
            )
        }
    }
}

/** Films kept on the phone: one after another, each in several streams. */
@OptIn(UnstableApi::class)
class Loads(private val app: App) {
    private val file = AtomicFile(File(app.filesDir, "loads.json"))
    private val dir = File(app.filesDir, "films")
    private val serializer = ListSerializer(Load.serializer())
    private val mine = MutableStateFlow(
        runCatching { json.decodeFromString(serializer, file.readFully().decodeToString()) }.getOrDefault(emptyList())
            .map { if (it.state == Load.State.GOING) it.copy(state = Load.State.WAIT) else it },
    )
    val list: StateFlow<List<Load>> = mine
    /** Why nothing moves, though it should. */
    val note = MutableStateFlow("")

    private val cache by lazy { SimpleCache(dir, NoOpCacheEvictor(), StandaloneDatabaseProvider(app)) }
    private val threads by lazy { Executors.newFixedThreadPool(4) }
    private val writer = Dispatchers.IO.limitedParallelism(1)
    /** Sources chosen by hand: their links are still fresh. */
    private val chosen = ConcurrentHashMap<String, Source>()
    @Volatile private var current: Pair<String, Job>? = null
    private val settings get() = app.store.settings.value

    fun done(id: String?): Load? = mine.value.firstOrNull { it.id == id && it.done }
    val space: Long get() = app.filesDir.usableSpace
    val busy: Boolean get() = mine.value.any { it.state == Load.State.WAIT }

    /** Reads from the phone only. */
    fun reader(): DataSource.Factory = CacheDataSource.Factory().setCache(cache).setCacheWriteDataSinkFactory(null)

    fun add(items: List<Load>, first: Source?) {
        val known = mine.value.filter { it.state != Load.State.ERROR }.map { it.id }.toSet()
        val fresh = items.filter { it.id !in known }
        if (fresh.isEmpty()) return
        first?.let { chosen[fresh.first().id] = it }
        val ids = fresh.map { it.id }.toSet()
        mine.update { all -> all.filter { it.id !in ids } + fresh }
        save()
        wake()
    }

    fun resume(ids: Set<String>) {
        change { if (it.id in ids && (it.state == Load.State.PAUSED || it.state == Load.State.ERROR)) it.copy(state = Load.State.WAIT, error = null) else it }
        save()
        wake()
    }

    fun pause(ids: Set<String>) {
        change { if (it.id in ids && (it.state == Load.State.WAIT || it.state == Load.State.GOING)) it.copy(state = Load.State.PAUSED) else it }
        save()
        current?.takeIf { it.first in ids }?.second?.cancel()
    }

    fun pauseAll() = pause(mine.value.map { it.id }.toSet())

    fun remove(ids: Set<String>) {
        val gone = mine.value.filter { it.id in ids }
        mine.update { all -> all.filter { it.id !in ids } }
        save()
        app.scope.launch(Dispatchers.IO) {
            current?.takeIf { it.first in ids }?.second?.cancelAndJoin()
            gone.forEach(::wipe)
        }
    }

    /** Goes on after a restart; only a screen may call it. */
    fun wake() {
        if (busy) runCatching { ContextCompat.startForegroundService(app, Intent(app, LoadService::class.java)) }
    }

    private fun wipe(x: Load) {
        x.request()?.let { r -> runCatching { DefaultDownloaderFactory(CacheDataSource.Factory().setCache(cache), threads).createDownloader(r).remove() } }
    }

    private fun change(f: (Load) -> Load) = mine.update { it.map(f) }
    private fun change(id: String, f: (Load) -> Load) = change { if (it.id == id) f(it) else it }
    private fun save() {
        app.scope.launch(writer) { runCatching { file.save(json.encodeToString(serializer, mine.value)) } }
    }

    private fun costly() = settings.wifiLoads && app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /** Until the queue is empty. */
    suspend fun work() = coroutineScope {
        while (true) {
            val x = mine.value.firstOrNull { it.state == Load.State.WAIT } ?: break
            if (costly()) {
                note.value = "Жду Wi-Fi"
                delay(10_000)
                continue
            }
            note.value = ""
            change(x.id) { it.copy(state = Load.State.GOING, error = null) }
            val job = launch {
                val error = try {
                    run(x)
                    null
                } catch (e: Halt) {
                    // back to the queue, and the check above says when to go on
                    change(x.id) { if (it.state == Load.State.GOING) it.copy(state = Load.State.WAIT) else it }
                    return@launch
                } catch (e: IOException) {
                    e.message ?: "Источник не отвечает"
                }
                change(x.id) { if (error == null) it.copy(state = Load.State.DONE, part = 1f) else it.copy(state = Load.State.ERROR, error = error) }
            }
            current = x.id to job
            job.join()
            current = null
            // stopped from outside, and not by the user
            change(x.id) { if (it.state == Load.State.GOING) it.copy(state = Load.State.WAIT) else it }
            save()
        }
        note.value = ""
    }

    private class Halt : Exception()

    private suspend fun run(x: Load) {
        room()
        // what has been begun goes on from the same place while the link lives
        if (x.url != null) {
            repeat(3) { i ->
                try {
                    return fetch(x)
                } catch (e: IOException) {
                    room()
                    delay(2_000L * (i + 1))
                }
            }
            withContext(Dispatchers.IO) { wipe(x) }
        }
        val source = chosen.remove(x.id) ?: find(x) ?: throw IOException("Источник не нашёлся")
        val real = app.lampac.resolve(source, x.height)
        val url = real.url ?: throw IOException("Источник не открылся")
        val found = x.copy(url = url, mime = mime(Uri.parse(url)), headers = real.headers, skips = real.skips, voice = source.text, group = source.group, keys = emptyList())
        val ready = if (found.mime == null) found else found.copy(keys = choose(found))
        change(x.id) { ready.copy(state = it.state, part = 0f, bytes = 0) }
        save()
        repeat(4) { i ->
            try {
                return fetch(ready)
            } catch (e: IOException) {
                if (i == 3) throw e
                room()
                delay(2_000L * (i + 1))
            }
        }
    }

    private fun room() {
        if (space < 400_000_000) throw IOException("На телефоне мало места")
    }

    /** The same voice for every episode of the season; another one only when it is not there. */
    private suspend fun find(x: Load): Source? = coroutineScope {
        val got = MutableStateFlow(emptyList<Source>() to 1)
        val job = launch { app.lampac.search(x.wanted()) { list, waiting -> got.value = list to waiting } }
        val wanted = settings.choice.copy(quality = x.height)
        withTimeoutOrNull(50_000) { got.first { (list, waiting) -> waiting == 0 || list.any { Picker.perfect(it, wanted, x.group) } } }
        val list = got.value.first
        job.cancel()
        Picker.best(list, wanted, false, x.group)
    }

    private fun upstream(x: Load) = OkHttpDataSource.Factory(app.net.streams).setDefaultRequestProperties(x.headers)

    /** One picture of the wanted size, and every voice of it. */
    private suspend fun choose(x: Load): List<List<Int>> = withContext(Dispatchers.Main) {
        val look = TrackSelectionParameters.Builder().setMaxVideoSize(Int.MAX_VALUE, x.height + 8).setForceHighestSupportedBitrate(true)
            .setPreferredAudioLanguage(settings.choice.language.ifEmpty { null }).build()
        val from = withContext(Dispatchers.IO) { upstream(x) }
        val helper = DownloadHelper.Factory().setDataSourceFactory(from).setRenderersFactory(DefaultRenderersFactory(app)).setTrackSelectionParameters(look)
            .create(MediaItem.Builder().setUri(x.url).setMimeType(x.mime).build())
        try {
            val known = suspendCancellableCoroutine { go ->
                helper.prepare(object : DownloadHelper.Callback {
                    override fun onPrepared(h: DownloadHelper, tracks: Boolean) = go.resume(tracks)
                    override fun onPrepareError(h: DownloadHelper, e: IOException) = go.resumeWithException(e)
                })
            }
            if (known) for (p in 0 until helper.periodCount) {
                helper.getTracks(p).groups.filter { it.type == C.TRACK_TYPE_AUDIO }.take(8).forEach { g ->
                    helper.addTrackSelection(p, look.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0)).build())
                }
            }
            helper.getDownloadRequest(x.id, null).streamKeys.map { listOf(it.periodIndex, it.groupIndex, it.streamIndex) }.distinct()
        } finally {
            helper.release()
        }
    }

    private suspend fun fetch(x: Load) = coroutineScope {
        val from = withContext(Dispatchers.IO) { CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream(x)) }
        val d = DefaultDownloaderFactory(from, threads).createDownloader(x.request()!!)
        var halt: Exception? = null
        var said = 0L
        var saved = System.currentTimeMillis()
        val work = async(Dispatchers.IO) {
            try {
                d.download { _, bytes, percent ->
                    val now = System.currentTimeMillis()
                    if (now - said < 500 && percent < 100) return@download
                    said = now
                    change(x.id) { it.copy(part = if (percent >= 0) (percent / 100).coerceIn(0f, 1f) else it.part, bytes = bytes) }
                    if (now - saved > 15_000) {
                        saved = now
                        save()
                        halt = if (costly()) Halt() else if (space < 300_000_000) IOException("На телефоне мало места") else null
                        if (halt != null) d.cancel()
                    }
                }
                null
            } catch (e: CancellationException) {
                halt ?: e
            } catch (e: InterruptedException) {
                IOException("Прервано")
            } catch (e: IOException) {
                e
            }
        }
        val end = try {
            work.await()
        } catch (e: CancellationException) {
            d.cancel()
            throw e
        }
        if (end != null) throw end
        // a page with an apology is not a film
        val size = mine.value.firstOrNull { it.id == x.id }?.bytes ?: 0
        if (x.mime == null && size in 1..200_000) throw IOException("Источник отдал не видео")
    }
}

/** Keeps the app awake while something is being downloaded. */
class LoadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val loads = app.loads
        val m = getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel("loads", "Загрузки", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, 7, note(loads.list.value), type)
        } catch (e: IllegalStateException) {
            // the system has had enough of us for today; the queue waits for the app to be opened
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == "stop") loads.pauseAll()
        if (job?.isActive == true) return START_NOT_STICKY
        job = scope.launch {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yolostream:loads").apply { acquire(6 * 3600_000L) }
            val screen = launch {
                while (true) {
                    m.notify(7, note(loads.list.value))
                    delay(1_000)
                }
            }
            do withContext(Dispatchers.Default) { loads.work() } while (loads.busy)
            screen.cancel()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun note(all: List<Load>): Notification {
        val x = all.firstOrNull { it.state == Load.State.GOING }
        val left = all.count { it.state == Load.State.WAIT }
        val secret = app.store.settings.value.privacy.let { it.incognito || it.lock }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, LoadService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "loads").setSmallIcon(org.pyfold.yolostream.design.R.drawable.ic_download)
            .setContentTitle(if (x == null) "Загрузки" else if (secret) "Скачиваю" else listOf(x.label, if (x.series) "${x.season}×${x.episode}" else "").joinToString(" ").trim())
            .setContentText(app.loads.note.value.ifEmpty { listOfNotNull(x?.let { "${(it.part * 100).toInt()}% · ${size(it.bytes)}" }, if (left > 0) "ещё $left" else null).joinToString(" · ") })
            .setProgress(100, ((x?.part ?: 0f) * 100).toInt(), x == null || x.bytes == 0L).setContentIntent(open).addAction(0, "Остановить", stop)
            .setOngoing(true).setOnlyAlertOnce(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    /** Android lets this kind of work go on for six hours a day. */
    override fun onTimeout(id: Int, type: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        runCatching { awake?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }
}

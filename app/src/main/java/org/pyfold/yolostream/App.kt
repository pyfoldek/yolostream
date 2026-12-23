package org.pyfold.yolostream

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/** Null until it is known what exactly to look for. */
fun Details.wanted(): Wanted? {
    val video = videoId ?: return null
    if (title.name.isBlank() || title.type == "tv" || title.type == "channel") return null
    val e = episodes.firstOrNull { it.id == video }
    // the page of the film has not come yet
    if (request == null || e == null && title.type == "series") return null
    val series = e != null && (e.number > 0) && title.type != "movie"
    return Wanted(title.type, title.id, video, title.name, title.year?.take(4)?.toIntOrNull() ?: 0, series, if (series) e.season else 0, if (series) e.number else 0, Names.of(title.id))
}

/** What was asked to be played. */
data class Play(val details: Details, val source: Source, val join: String? = null) {
    companion object {
        /** What the maker of a room is watching. */
        fun room(code: String, m: Media) = Play(
            Details(Title("room:$code", "movie", m.title, back = m.back), videoId = "room:$code"),
            Source(m.title, m.line, "Комната", Kind.DIRECT, m.url, headers = m.headers), code,
        )
    }
}

class App : Application(), SingletonImageLoader.Factory {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store by lazy { Store(this, scope) }
    val net by lazy { Net(cacheDir) { store.settings.value.privacy } }
    val engine by lazy { Engine(File(filesDir, "core"), net, scope) { Names.load(assets) } }
    val lampac by lazy { Lampac(net) { store.settings.value } }
    val loads by lazy { Loads(this) }
    val torrents by lazy { Torrents(cacheDir) { store.settings.value.privacy } }

    /** Only in memory: after a restart there is nothing to go on with. */
    @Volatile var play: Play? = null

    /** Descriptions in Russian that have already been asked for. */
    val about = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun about(id: String): String? = about[id] ?: kotlinx.coroutines.withContext(Dispatchers.IO) { Names.about(net, id) }?.also { about[id] = it }

    /** Unlocked until the app leaves the screen. */
    @Volatile var unlocked = false

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(Guard())
        engine.outside = { store.settings.value.lampac.ready }
        scope.launch { seekOutside() }
        scope.launch { store.settings.collect { Names.shown = it.home.russian } }
        engine.start(store.settings.value.privacy.syncOnStart)
    }

    /** Asks Lampac about whatever is open, also when the player goes on to the next episode. */
    private suspend fun seekOutside() {
        combine(engine.details, store.settings) { d, s -> if (s.lampac.ready) d?.wanted()?.let { it to s.lampac } else null }
            .distinctUntilChanged().collectLatest { now ->
                if (now == null) return@collectLatest engine.add(null)
                val w = now.first
                try {
                    lampac.search(w) { list, waiting -> engine.add(Engine.Extra(w.id, w.video, list, waiting)) }
                } catch (e: IOException) {
                    // a question that nobody needs any more is not an error
                    currentCoroutineContext().ensureActive()
                    engine.say("Lampac: ${e.message ?: "нет связи"}")
                }
            }
    }

    /** Locks when the last screen goes, whichever it was. */
    private inner class Guard : ActivityLifecycleCallbacks {
        private var shown = 0
        override fun onActivityStarted(a: Activity) {
            shown++
        }

        override fun onActivityStopped(a: Activity) {
            if (--shown == 0 && !a.isChangingConfigurations) unlocked = false
        }

        override fun onActivityCreated(a: Activity, state: Bundle?) = Unit
        override fun onActivityResumed(a: Activity) = Unit
        override fun onActivityPaused(a: Activity) = Unit
        override fun onActivitySaveInstanceState(a: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = Unit
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { okhttp3.Call.Factory { net.client.newCall(it) } })) }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.22).build() }
        .diskCache { DiskCache.Builder().directory(File(cacheDir, "pictures")).maxSizeBytes(200L * 1024 * 1024).build() }
        .crossfade(160)
        .build()
}

val Context.app get() = applicationContext as App

val icons = listOf("Violet" to 0xFF4F378B, "Black" to 0xFF000000, "Red" to 0xFF8C1D18, "Green" to 0xFF00513A)


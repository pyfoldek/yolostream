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
import java.io.File

/** What was asked to be played. */
data class Play(val details: Details, val source: Source)

class App : Application(), SingletonImageLoader.Factory {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store by lazy { Store(this, scope) }
    val net by lazy { Net(cacheDir) { store.settings.value.privacy } }
    val engine by lazy { Engine(File(filesDir, "core"), net, scope) }
    val torrents by lazy { Torrents(cacheDir) { store.settings.value.privacy } }

    /** Only in memory: after a restart there is nothing to go on with. */
    @Volatile var play: Play? = null

    /** Unlocked until the app leaves the screen. */
    @Volatile var unlocked = false

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(Guard())
        engine.start(store.settings.value.privacy.syncOnStart)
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


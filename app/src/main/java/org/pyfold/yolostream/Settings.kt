package org.pyfold.yolostream

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

val json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

@Serializable
data class Settings(
    val look: Look = Look(),
    val home: HomeLook = HomeLook(),
    val privacy: Privacy = Privacy(),
    val choice: Choice = Choice(),
    val player: PlayerLook = PlayerLook(),
    val lampac: LampacLook = LampacLook(),
)

@Serializable
data class Look(
    val theme: String = "system",
    val seed: Int = 0xFF6750A4.toInt(),
    val wallpaper: Boolean = false,
    val amoled: Boolean = false,
    val corners: Float = 1f,
    val density: Float = 0.9f,
)

@Serializable
data class HomeLook(
    val poster: Int = 128,
    val names: Boolean = false,
    val hero: Boolean = true,
    val start: String = "HOME",
    /** Shelves the user has put in an order of their own, by key. */
    val order: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
)

@Serializable
data class Privacy(
    val incognito: Boolean = false,
    val lock: Boolean = false,
    val secure: Boolean = false,
    val httpsOnly: Boolean = false,
    val dns: String = "system",
    /** socks5://host:port or http://host:port, empty for none. */
    val proxy: String = "",
    val blocked: Set<String> = emptySet(),
    /** Torrents show the address of the phone to strangers, so they are asked for. */
    val torrents: Boolean = false,
    val syncOnStart: Boolean = true,
)

/** The Lampac NextGen server of the user. */
@Serializable
data class LampacLook(val on: Boolean = false, val url: String = "", val token: String = "") {
    val ready: Boolean get() = on && url.isNotEmpty()
}

/** What "play" takes from the list of sources. */
@Serializable
data class Choice(
    val quality: Int = 1080,
    val maxGb: Int = 0,
    val language: String = "ru",
    val auto: Boolean = true,
)

@Serializable
data class PlayerLook(
    val gestures: Boolean = true,
    val holdSpeed: Float = 2f,
    val step: Int = 10,
    val skip: Int = 85,
    val next: Boolean = true,
    val pip: Boolean = true,
    val subtitles: String = "ru",
    val subtitlesOn: Boolean = false,
    val subtitleSize: Int = 22,
    val subtitleBack: Boolean = true,
)

/** Settings in one small file. */
class Store(context: Context, private val scope: CoroutineScope) {
    private val file = AtomicFile(File(context.filesDir, "settings.json"))
    private val mine = MutableStateFlow(
        runCatching { json.decodeFromString<Settings>(file.readFully().decodeToString()) }.getOrDefault(Settings()),
    )
    val settings: StateFlow<Settings> = mine
    private val writer = Dispatchers.IO.limitedParallelism(1)

    fun change(f: (Settings) -> Settings) {
        mine.update(f)
        scope.launch(writer) { file.save(json.encodeToString(Settings.serializer(), mine.value)) }
    }
}

fun AtomicFile.save(text: String) {
    val out = startWrite()
    try {
        out.write(text.toByteArray())
        finishWrite(out)
    } catch (e: Exception) {
        failWrite(out)
        throw e
    }
}

package org.pyfold.yolostream

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import coil3.ColorImage
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import com.stremio.core.types.addon.ResourceRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild
import java.io.File

/** Draws the screens to `build/screens`, to look at them without a phone. */
abstract class Shots {
    @get:Rule
    val rule = createComposeRule()
    protected val real = Build.FINGERPRINT

    @Before
    fun before() = ShadowBuild.setFingerprint("screens")

    @After
    fun after() = ShadowBuild.setFingerprint(real)

    protected val names = listOf("Северный ветер", "Дом у маяка", "Последний рейс", "Тихая вода", "Город без снов", "Орбита", "Хранители леса", "Полночный экспресс")
    protected fun title(i: Int, type: String = "movie") = Title(
        "$type$i", type, names[i % names.size], if (i % 5 == 4) null else "p$i", "b$i", null,
        "Смотритель маяка находит дневник, в котором описан завтрашний день. С каждой страницей записи становятся точнее, а выбор труднее.",
        "${2019 + i % 7}", 84 + i * 9, listOf("Drama", "Mystery", "Sci-Fi"), "${7 + i % 3}.${i % 10}", watched = i == 3, fresh = if (i == 1) 2 else 0,
    )
    protected val request = ResourceRequest.getDefaultInstance()
    protected val shelves = listOf("Популярное · фильмы", "Новинки · сериалы", "Избранное · фильмы").mapIndexed { k, n -> Shelf("s$k", n, "a", List(8) { title(it + k * 8).copy(id = "$k-$it") }, request = request) }
    protected val going = List(3) { title(it, "series").copy(progress = 0.25f + it * 0.2f, videoId = "tt1:2:${it + 3}", saved = true) }
    protected val sources = listOf(
        "2160p WEB-DL DV HEVC Atmos 18.4 GB 🇷🇺 👤 142" to Kind.TORRENT, "1080p WEB-DL H.264 5.1 6.2 GB rus" to Kind.DIRECT, "720p 1.4 GB eng" to Kind.DIRECT, "HDTS 1080p 2.1 GB rus" to Kind.TORRENT,
    ).map { (t, k) -> Source("Источник", "Severnyi.veter.S02 $t", "Мой сервер", k, "https://x", facts = Picker.read(t)) }
    protected val details = Details(
        title(0, "series").copy(saved = true, name = "Северный ветер"), listOf("Анна Лебедева", "Игорь Вальц", "Мария Штерн"), listOf("Павел Громов"),
        List(12) { Episode("e$it", listOf("Начало", "Письмо", "Туман", "Отлив", "Свет", "Гости")[it % 6], 1 + it / 6, 1 + it % 6, "e$it", null, "${it + 3} мар. 2025", it == 11, it < 7, if (it == 7) 0.4f else 0f) },
        "x", videoId = "e7", sources = sources, asked = 3,
    )
    protected val addons = listOf(
        Addon("https://v3-cinemeta.strem.io/manifest.json", "c", "Cinemeta", "Описания и каталоги фильмов и сериалов", "3.0", "l", listOf("catalog", "meta"), listOf("movie"), emptyList(), true, true, false, false, false, false),
        Addon("https://opensubtitles-v3.strem.io/manifest.json", "o", "OpenSubtitles v3", "Субтитры на многих языках", "1.0", "l2", listOf("subtitles"), listOf("movie"), emptyList(), true, false, false, false, false, false),
        Addon("http://192.168.1.20:7000/manifest.json", "h", "Домашний сервер", "Моя коллекция", "0.4", null, listOf("stream", "catalog"), listOf("movie"), emptyList(), true, false, true, false, false, false),
    )
    protected val discover = Discover(
        listOf(Pill("Фильмы", true, request), Pill("Сериалы", false, request), Pill("Каналы", false, request)), listOf(Pill("Популярное", true, request), Pill("Новинки", false, request)),
        listOf(Pill("Любой жанр", true, request), Pill("Боевик", false, request), Pill("Комедия", false, request), Pill("Драма", false, request)), List(18) { title(it) },
    )
    protected val film = Film(
        "Северный ветер", "2×2 · Письмо", source = sources[1], sources = sources, playing = true, waiting = false, at = 74_000, long = 3_120_000, loaded = 420_000,
        next = details.episodes[8], series = true, words = "Если ветер сменится,\nмы успеем до утра.",
    )
    protected val doors = object : Doors {
        override fun icon(name: String) = Unit
        override fun canLock() = true
        override fun login(mail: String, password: String) = Unit
        override fun logout() = Unit
        override fun sync() = Unit
        override fun forget() = Unit
        override fun web(url: String) = Unit
        override fun say(text: String) = Unit
    }
    protected val controls = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Controls::class.java)) { _, m, _ -> if (m.returnType == java.lang.Float.TYPE) 0f else null } as Controls

    protected fun shoot(name: String, look: Look = Look(), dark: Boolean = System.getenv("LIGHT") == null, tab: Tab? = null, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        val art = AsyncImagePreviewHandler { r -> ColorImage(android.graphics.Color.HSVToColor(floatArrayOf((r.data.hashCode() * 47 and 0xFFFF) % 360f, 0.45f, 0.62f))) }
        rule.setContent {
            CompositionLocalProvider(LocalInspectionMode provides true, LocalAsyncImagePreviewHandler provides art) {
                LookTheme(look, dark) {
                    Frame {
                        content()
                        if (tab != null) Box(Modifier.align(Alignment.BottomCenter)) { Dock(tab) {} }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(2500)
        val view = (rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(b)) }
        File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable
    protected fun Home(look: HomeLook = HomeLook()) = HomeScreen(shelves, going, look, false, {}, {}, {}, {}, {}, {}, {})

    @Composable
    protected fun Settings(at: String, account: String? = null, s: Settings = Settings()) =
        SettingsScreens(at, s, account, shelves, mapOf("v3-cinemeta.strem.io" to Visit("v3-cinemeta.strem.io", 24, 0, 1), "images.metahub.space" to Visit("images.metahub.space", 131, 0, 1), "track.example" to Visit("track.example", 0, 7, 1)), {}, doors, {}, {})

    @Composable
    protected fun Low(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow)) { content() }

    @Composable
    protected fun Show(f: Film, begin: Boolean = true) = PlayerScreen(f, PlayerLook(), Choice(), true, controls, begin = begin) { m -> Box(m.background(Brush.linearGradient(listOf(Color(0xFF35506B), Color(0xFFC98B5E))))) }

}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "ru-rRU-w411dp-h891dp-night-420dpi")
class ScreensTest : Shots() {
    @Test fun home() = shoot("01-home", tab = Tab.HOME) { Home() }
    @Test fun homeLight() = shoot("02-home-light", Look(seed = 0xFF00897B.toInt()), false, Tab.HOME) { Home(HomeLook(names = true, hero = false)) }
    @Test fun find() = shoot("03-find", tab = Tab.FIND) { FindScreen("", emptyList(), discover, HomeLook(), {}, {}, {}, {}, {}) }
    @Test fun mine() = shoot("04-mine", tab = Tab.MINE) { MineScreen(Library(listOf(null to true, "movie" to false, "series" to false), going + List(8) { title(it) }), HomeLook(), { _, _ -> }, {}, {}, {}) }
    @Test fun mineEmpty() = shoot("05-mine-empty", Look(seed = 0xFFD8572A.toInt(), amoled = true), tab = Tab.MINE) { MineScreen(Library(), HomeLook(), { _, _ -> }, {}, {}, {}) }
    @Test fun loads() = shoot("06-loads", tab = Tab.LOADS) {
        val a = Load("tt1", "tt1", "movie", "Интерстеллар", voice = "Дубляж", year = 2014, state = Load.State.GOING, part = 0.42f, bytes = 1_400_000_000)
        val e = List(5) { Load("tt2:1:${it + 1}", "tt2", "series", "Наруто", season = 1, episode = it + 1, episodeName = "Серия", state = if (it < 3) Load.State.DONE else Load.State.WAIT, part = if (it < 3) 1f else 0f, bytes = if (it < 3) 300_000_000 else 0) }
        LoadsScreen(e + a, "", 42_000_000_000, true, {}, {}, {}, {}, {})
    }
    @Test fun title() = shoot("07-title") { TitleScreen(details, null, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}) }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "ru-rRU-w411dp-h891dp-night-420dpi")
class PagesTest : Shots() {
    @Test fun sources() = shoot("08-sources") { Low { SheetBody("Источники") { SourcesBody(sources, 1, Choice(), true) {} } } }
    @Test fun wheel() = shoot("09-wheel") { WheelScreen(shelves.flatMap { it.titles }, {}, {}, 7) }
    @Test fun settings() = shoot("10-settings") { Settings("settings") }
    @Test fun look() = shoot("11-look") { Settings("look") }
    @Test fun privacy() = shoot("12-privacy") { Settings("privacy", s = Settings(privacy = Privacy(incognito = true, dns = "quad9"))) }
    @Test fun journal() = shoot("13-journal") { Settings("journal", s = Settings(privacy = Privacy(blocked = setOf("track.example")))) }
    @Test fun shelves() = shoot("14-shelves") { Settings("home") }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "ru-rRU-w411dp-h891dp-night-420dpi")
class PlayerTest : Shots() {
    @Test fun choice() = shoot("15-choice") { Settings("choice") }
    @Test fun playerSettings() = shoot("16-player-settings") { Settings("player") }
    @Test fun account() = shoot("17-account") { Settings("account") }
    @Test fun locked() = shoot("18-locked") { Locked {} }
    @Test @Config(qualifiers = "ru-rRU-w891dp-h411dp-land-night-420dpi")
    fun player() = shoot("20-player") { Show(film.copy(playing = false)) }
    @Test @Config(qualifiers = "ru-rRU-w891dp-h411dp-land-night-420dpi")
    fun playerNext() = shoot("21-player-next") { Show(film.copy(at = 3_100_000), false) }
    @Test @Config(qualifiers = "ru-rRU-w891dp-h411dp-land-night-420dpi")
    fun playerError() = shoot("22-player-error") { Show(film.copy(error = "Источник отказал", playing = false)) }
    @Test @Config(qualifiers = "ru-rRU-w891dp-h411dp-land-night-420dpi")
    fun playerWaiting() = shoot("23-player-waiting") { Show(film.copy(waiting = true, playing = false, stage = "Набираю начало", words = null, torrent = Torrents.State(38, 4_200_000, 0.01f)), false) }
}

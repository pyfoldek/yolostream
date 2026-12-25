package org.pyfold.yolostream

import org.pyfold.yolostream.design.slab
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.pyfold.yolostream.design.*
import org.pyfold.yolostream.design.R as D

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.luminance

@Composable
fun LookTheme(look: Look, dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val seed = remember(look.seed, look.wallpaper) {
        when {
            !look.wallpaper -> Color(look.seed)
            Build.VERSION.SDK_INT >= 31 -> Color(context.getColor(android.R.color.system_accent1_500))
            else -> Color(look.seed)
        }
    }
    YoloTheme(seed, dark, look.amoled, Form(look.corners, look.density), content)
}

private fun ComponentActivity.hide(on: Boolean) =
    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)

class MainActivity : FragmentActivity() {
    private var open by mutableStateOf(false)
    private var asking = false
    /** A room somebody has sent a link to; entered only after a yes. */
    var invited by mutableStateOf<String?>(null)

    override fun onCreate(state: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(state)
        val privacy = app.store.settings.value.privacy
        hide(privacy.secure || privacy.lock)
        if (state == null) invited = Room.code(intent?.dataString)
        setContent {
            val s by app.store.settings.collectAsStateWithLifecycle()
            val dark = when (s.look.theme) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
                enableEdgeToEdge(style, style)
            }
            LaunchedEffect(s.privacy.secure, s.privacy.lock) { hide(s.privacy.secure || s.privacy.lock) }
            LookTheme(s.look, dark) {
                if (open || !s.privacy.lock) Root(app, s, remember { Way() }) else Locked(::ask)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Room.code(intent.dataString)?.let { invited = it }
    }

    override fun onStart() {
        super.onStart()
        open = app.unlocked || !app.store.settings.value.privacy.lock
        if (!open) ask()
        app.loads.wake()
    }

    private fun ask() {
        if (asking) return
        asking = true
        val prompt = BiometricPrompt(this, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                asking = false
                app.unlocked = true
                open = true
            }

            override fun onAuthenticationError(code: Int, text: CharSequence) {
                asking = false
            }
        })
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("YoloStream").setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL).build())
    }

    private val asked = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}

    inner class Way : Doors {
        val invite: String? get() = invited
        fun answered() {
            invited = null
        }

        /** The progress in the shade; downloads go on without it as well. */
        fun notes() {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) asked.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }

        override fun icon(name: String) {
            for ((n, _) in icons) packageManager.setComponentEnabledSetting(
                ComponentName(packageName, "org.pyfold.yolostream.Icon$n"),
                if (n == name) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            say("Значок сменится через пару секунд")
        }

        override fun canLock(): Boolean {
            val can = BiometricManager.from(this@MainActivity).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
            if (can) {
                app.unlocked = true
                open = true
            }
            return can
        }

        override fun login(mail: String, password: String) = app.engine.login(mail, password)
        override fun logout() = app.engine.logout()
        override fun sync() {
            app.engine.sync()
            say("Синхронизирую")
        }

        override fun forget() {
            app.scope.launch { app.net.forget() }
        }

        override fun web(url: String) = go(Intent(Intent.ACTION_VIEW, url.toUri()))
        override fun say(text: String) = app.engine.say(text)
        override suspend fun lampac(url: String, token: String): String = try {
            val n = app.lampac.check(url, token)
            if (n > 0) "Сервер отвечает. Источников: $n" else "Сервер отвечает, но источников на нём нет"
        } catch (e: java.io.IOException) {
            "Не получилось: ${e.message ?: "нет связи"}. Адрес сохранён"
        }
        fun share(text: String) = go(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        fun play(p: Play) {
            app.play = p
            startActivity(Intent(this@MainActivity, PlayerActivity::class.java))
        }

        private fun go(i: Intent) {
            runCatching { startActivity(i) }.onFailure { say("Открыть нечем") }
        }
    }
}

@Composable
fun Locked(onAsk: () -> Unit) = Frame {
    Column(Modifier.align(Alignment.Center).padding(24.dp), Arrangement.spacedBy(22.dp), Alignment.CenterHorizontally) {
        Badge(D.drawable.ic_lock, size = 112.dp)
        Text("Закрыто", style = MaterialTheme.typography.headlineLarge)
        BigButton("Открыть", Modifier.widthIn(min = 220.dp), D.drawable.ic_fingerprint, onClick = onAsk)
    }
}

/** Four tabs and the pages over them. */
@Composable
fun Root(app: App, s: Settings, way: MainActivity.Way) {
    val engine = app.engine
    var tab by rememberSaveable { mutableStateOf(runCatching { Tab.valueOf(s.home.start) }.getOrDefault(Tab.HOME)) }
    val pages = rememberSaveable(saver = listSaver<androidx.compose.runtime.snapshots.SnapshotStateList<String>, String>({ it.toList() }, { it.toMutableStateList() })) { mutableStateListOf<String>() }
    val shelves by engine.home.collectAsStateWithLifecycle()
    val going by engine.going.collectAsStateWithLifecycle()
    val library by engine.library.collectAsStateWithLifecycle()
    val details by engine.details.collectAsStateWithLifecycle()
    val loads by app.loads.list.collectAsStateWithLifecycle()
    val here = remember(loads) { loads.associateBy { it.id } }
    var taking by remember { mutableStateOf<Pair<String, Episode?>?>(null) }
    val message by engine.message.collectAsStateWithLifecycle()
    var held by remember { mutableStateOf<Title?>(null) }
    var wanted by remember { mutableStateOf<String?>(null) }
    var sources by remember { mutableStateOf(false) }
    var torrent by remember { mutableStateOf<Source?>(null) }
    var text by rememberSaveable { mutableStateOf("") }

    fun push(p: String) { if (pages.lastOrNull() != p) pages.add(p) }
    fun pop() { if (pages.removeLastOrNull() == "title") { wanted = null; sources = false; engine.close() } }
    fun show(t: Title) { engine.open(t); push("title") }
    fun start(source: Source) {
        val d = engine.details.value ?: return
        when (source.kind) {
            Kind.TORRENT -> if (s.privacy.torrents) way.play(Play(d, source)) else torrent = source
            Kind.DIRECT -> way.play(Play(d, source))
            else -> source.url?.let(way::web) ?: engine.say("Этот источник здесь не открыть")
        }
    }
    /** An empty name means the film itself. */
    fun play(d: Details, e: Episode?) {
        val id = e?.id ?: d.title.id
        // what is on the phone needs no source
        here[id]?.takeIf { it.done }?.let { return way.play(Play(d.copy(videoId = id), it.source())) }
        if (!s.lampac.ready) {
            engine.say("Сначала подключи Lampac")
            return push("lampac")
        }
        if (e != null && d.videoId != e.id) engine.open(d.title, e.id) else if (d.videoId == null && d.asked == 0) engine.open(d.title, d.title.id)
        if (s.choice.auto) wanted = e?.id ?: "" else sources = true
    }

    LaunchedEffect(text) {
        // a letter is not a question yet
        if (text.isNotBlank()) delay(350)
        engine.search(text)
    }
    // "play" waits for the addons, but not for the slowest of them
    LaunchedEffect(wanted) {
        val id = wanted ?: return@LaunchedEffect
        val since = System.currentTimeMillis()
        while (true) {
            val d = engine.details.value ?: break
            val here = id.isEmpty() || d.videoId == id
            val best = if (here) Picker.best(d.sources, s.choice, s.privacy.torrents, s.voices[d.title.id]) else null
            val spent = System.currentTimeMillis() - since
            val done = here && d.asked > 0 && d.waiting == 0
            if (best != null && (done || spent > 3_500 || Picker.perfect(best, s.choice, s.voices[d.title.id]))) {
                start(best)
                break
            }
            if (done && spent > 600 || spent > 15_000) {
                sources = true
                break
            }
            delay(80)
        }
        wanted = null
    }
    LaunchedEffect(message) {
        if (message.isNotEmpty()) {
            delay(3200)
            engine.say("")
        }
    }
    LaunchedEffect(pages.toList(), details == null) { if (pages.lastOrNull() == "title" && details == null) pages.removeLastOrNull() }
    BackHandler(pages.isNotEmpty() || tab != Tab.HOME) { if (pages.isNotEmpty()) pop() else tab = Tab.HOME }

    val onShown by rememberUpdatedState { t: Title -> show(t) }
    val holder = rememberSaveableStateHolder()
    Frame {
        AnimatedContent(
            pages.lastOrNull() ?: tab.name,
            transitionSpec = { (fadeIn(Motion.fade()) + scaleIn(Motion.move(), 0.97f)) togetherWith fadeOut(Motion.fade()) },
            label = "screen",
        ) { at ->
            holder.SaveableStateProvider(at) {
                when (at) {
                    "HOME" -> HomeScreen(
                        shelves, going, s.home, s.privacy.incognito, onShown,
                        { t -> here[t.videoId ?: t.id]?.takeIf { it.done }?.let { way.play(Play(Load.details(it, loads), it.source())) } ?: run { show(t); if (t.videoId != null) { engine.open(t, t.videoId); if (s.choice.auto && s.lampac.ready) wanted = t.videoId } } }, { held = it },
                        { x -> x.request?.let { engine.browse(it); text = ""; tab = Tab.FIND } },
                        { app.store.change { it.copy(privacy = it.privacy.copy(incognito = !it.privacy.incognito)) }; engine.say(if (s.privacy.incognito) "Инкогнито выключено" else "Инкогнито: просмотр не запомнится") },
                        { push("wheel") }, { push("settings") },
                    )
                    "FIND" -> {
                        val found by engine.found.collectAsStateWithLifecycle()
                        val d by engine.discover.collectAsStateWithLifecycle()
                        LaunchedEffect(d.types, d.catalogs) { if (d.titles.isEmpty() && !d.loading && d.catalogs.isNotEmpty() && d.catalogs.none { it.on }) engine.browse(d.catalogs.first().request) }
                        val quick by produceState(emptyList<Title>(), text, s.home.russian) { value = if (s.home.russian) withContext(Dispatchers.Default) { Names.search(text) } else emptyList() }
                        FindScreen(text, if (quick.isEmpty()) found else listOf(Shelf("quick", "Сразу", "", quick)) + found, d, s.home, { text = it }, { engine.browse(it.request) }, engine::browseMore, { held = it }, onShown)
                    }
                    "MINE" -> MineScreen(library, s.home, engine::loadLibrary, engine::libraryMore, { held = it }, onShown)
                    "LOADS" -> {
                        val note by app.loads.note.collectAsStateWithLifecycle()
                        val space by produceState(0L, loads.size) { while (true) { value = withContext(Dispatchers.IO) { app.loads.space }; delay(5_000) } }
                        LoadsScreen(loads, note, space, s.wifiLoads, { v -> app.store.change { it.copy(wifiLoads = v) } }, { x -> way.play(Play(Load.details(x, loads), x.source())) }, app.loads::pause, app.loads::resume, app.loads::remove)
                    }
                    "wheel" -> WheelScreen(remember(shelves, library) { shelves.flatMap { it.titles } + library.titles }, ::pop, onShown)
                    "title" -> details?.let { d ->
                        val about by produceState(app.about[d.title.id], d.title.id, s.home.about) { value = if (s.home.about) app.about(d.title.id) else null }
                        LookTheme(tinted(s.look, d.title.back ?: d.title.poster), MaterialTheme.colorScheme.background.luminance() < 0.5f) {
                        TitleScreen(
                            d, if (wanted != null) "Выбираю источник…" else null, ::pop, { play(d, it) },
                            { e -> if (e != null && d.videoId != e.id) engine.open(d.title, e.id); sources = true },
                            { engine.save(d.title, it) }, engine::markWatched, { engine.markEpisode(it.id, !it.watched) }, engine::markSeason,
                            { way.web("https://www.youtube.com/watch?v=" + d.trailer) },
                            { way.share(d.title.label + if (d.title.id.startsWith("tt")) "\nhttps://www.imdb.com/title/${d.title.id}/" else "") }, about, here,
                            { e -> if (e != null && d.videoId != e.id) engine.open(d.title, e.id); taking = d.title.id to e },
                        )
                        }
                    }
                    else -> {
                        val account by engine.account.collectAsStateWithLifecycle()
                        val journal by app.net.journal.collectAsStateWithLifecycle()
                        SettingsScreens(at, s, account, shelves, journal, app.store::change, way, ::pop, ::push)
                    }
                }
            }
        }
        AnimatedVisibility(pages.isEmpty() && !WindowInsets.isImeVisible, Modifier.align(Alignment.BottomCenter), enter = slideInVertically(Motion.move()) { it }, exit = slideOutVertically(Motion.move()) { it }) {
            Dock(tab) { tab = it }
        }
        var said by remember { mutableStateOf("") }
        if (message.isNotEmpty()) said = message
        AnimatedVisibility(message.isNotEmpty(), Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(12.dp), enter = slideInVertically(Motion.move()) { -it * 2 } + fadeIn(), exit = scaleOut(Motion.move(), 0.9f) + fadeOut()) {
            Text(
                said, Modifier.slab(LocalForm.current.shape(24), MaterialTheme.colorScheme.inverseSurface).padding(horizontal = 22.dp, vertical = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.titleSmall,
            )
        }
    }
    if (sources) details?.let { d ->
        Sheet("Источники", { sources = false }) {
            SourcesBody(d.sources, d.waiting, s.choice, s.privacy.torrents, onLampac = if (s.lampac.ready) null else ({ sources = false; push("lampac") })) { sources = false; start(it) }
        }
    }
    taking?.let { (id, e) ->
        val d = details?.takeIf { it.title.id == id } ?: return@let
        Sheet(if (e == null) "Скачать" else "Скачать ${e.season}×${e.number}", { taking = null }) {
            val right = e == null || d.videoId == e.id
            LoadBody(if (right) d else d.copy(sources = emptyList(), waiting = 1), e, s.choice, here.filterValues { it.state != Load.State.ERROR }.keys, remember { app.loads.space }, if (s.lampac.ready) null else ({ taking = null; push("lampac") })) { list, source, height ->
                taking = null
                way.notes()
                app.loads.add(if (e == null) listOf(Load.of(d, null, source, height)) else list.map { Load.of(d, it, source, height) }, source)
                engine.say(if (list.size > 1) "Скачиваю серий: ${list.size}" else "Скачиваю")
            }
        }
    }
    way.invite?.let { code ->
        var trouble by remember(code) { mutableStateOf<String?>(null) }
        var going by remember(code) { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        Sheet("Смотреть вместе?", way::answered) {
            Text(
                trouble ?: "Тебя позвали в комнату $code. Сервер комнат и хранилище фильма увидят твой IP.",
                Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("Не надо", Modifier.weight(1f), quiet = true, onClick = way::answered)
                BigButton(if (going) "Вхожу…" else "Войти", Modifier.weight(1f), D.drawable.ic_play_arrow, enabled = !going) {
                    going = true
                    scope.launch {
                        try {
                            val m = Room(app.net.client, code).look(-1).media
                            if (m == null) trouble = "Комната пуста"
                            else {
                                way.answered()
                                way.play(Play.room(code, m))
                            }
                        } catch (e: java.io.IOException) {
                            trouble = e.message ?: "Нет связи"
                        }
                        going = false
                    }
                }
            }
        }
    }
    torrent?.let { x ->
        Sheet("Смотреть торрент?", { torrent = null }) {
            TorrentBody(s.privacy.proxy.startsWith("socks"), { torrent = null }) {
                app.store.change { it.copy(privacy = it.privacy.copy(torrents = true)) }
                torrent = null
                engine.details.value?.let { way.play(Play(it, x)) }
            }
        }
    }
    held?.let { t ->
        Sheet(t.label, { held = null }) {
            Group {
                Line("Открыть", icon = D.drawable.ic_info, onClick = { held = null; show(t) })
                Line(if (t.saved) "Убрать из «Моё»" else "Добавить в «Моё»", icon = if (t.saved) D.drawable.ic_bookmark else D.drawable.ic_bookmark_add, onClick = { engine.save(t, !t.saved); held = null })
                if (t.progress > 0) Line("Убрать из «Продолжить»", icon = D.drawable.ic_history, onClick = { engine.rewind(t.id); held = null })
            }
        }
    }
}

class PlayerActivity : ComponentActivity() {
    private var watch: Watch? = null
    private var small by mutableStateOf(false)
    private var volume = 0f
    private var light = -1f

    override fun onCreate(state: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(state)
        val p = app.play
        if (p == null) return finish()
        val s0 = app.store.settings.value
        hide(s0.privacy.secure || s0.privacy.lock)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val audio = getSystemService(AudioManager::class.java)
        volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toFloat()
        val w = Watch(this, app, lifecycleScope, p).also { watch = it }
        setContent {
            val s by app.store.settings.collectAsStateWithLifecycle()
            val f by w.film.collectAsStateWithLifecycle()
            LaunchedEffect(f.aspect, f.playing, s.player.pip) { setPip(f) }
            LookTheme(tinted(s.look, p.details.title.back ?: p.details.title.poster), true) {
                PlayerScreen(f, s.player, s.choice, s.privacy.torrents, remember { Hands(w, audio) }, small) { m ->
                    AndroidView({ SurfaceView(it).also(w::show) }, m, onRelease = w::hide)
                }
            }
        }
    }

    private fun params(f: Film) = PictureInPictureParams.Builder().setAspectRatio(Rational((f.aspect.coerceIn(0.42f, 2.38f) * 1000).toInt(), 1000)).apply {
        if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(f.playing && app.store.settings.value.player.pip)
    }.build()

    private fun setPip(f: Film) {
        runCatching { setPictureInPictureParams(params(f)) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val f = watch?.film?.value ?: return
        if (Build.VERSION.SDK_INT < 31 && f.playing && app.store.settings.value.player.pip) runCatching { enterPictureInPictureMode(params(f)) }
    }

    override fun onPictureInPictureModeChanged(on: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(on, config)
        small = on
    }

    override fun onStart() {
        super.onStart()
        // the lock is on the main screen
        if (app.store.settings.value.privacy.lock && !app.unlocked) finish()
    }

    override fun onStop() {
        super.onStop()
        // also when the little window is closed
        watch?.pause()
        watch?.report()
    }

    override fun onDestroy() {
        watch?.close()
        watch = null
        if (isFinishing) app.play = null
        super.onDestroy()
    }

    private inner class Hands(private val w: Watch, private val audio: AudioManager) : Controls {
        override fun toggle() = w.toggle()
        override fun seek(to: Long) = w.seek(to)
        override fun speed(x: Float) = w.speed(x)
        override fun next() = w.next()
        override fun again() = w.again()
        override fun switch(s: Source) = w.switch(s)
        override fun sound(t: Track) = w.pick(t)
        override fun mark() = w.mark()
        override fun together() = w.together()
        override fun invite(link: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Давай смотреть вместе: $link"), null))
        override fun say(text: String) = w.say(text)
        override fun leave() = w.leave()
        override fun inner(t: Track) = w.choose(t, C.TRACK_TYPE_TEXT)
        override fun outer(s: Sub) = w.choose(s)
        override fun silence() = w.silence()
        override fun shift(ms: Long) = w.shift(ms)
        override fun boost(db: Int) = w.boost(db)
        override fun sleep(minutes: Int) = w.sleep(minutes)
        override fun pip() {
            runCatching { enterPictureInPictureMode(params(w.film.value)) }.onFailure { app.engine.say("Телефон этого не разрешает") }
        }

        override fun close() = finish()
        override fun volume(by: Float): Float {
            volume = (volume + by).coerceIn(0f, 1f)
            runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(volume * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0) }
            return volume
        }

        override fun light(by: Float): Float {
            if (light < 0) light = window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
            light = (light + by).coerceIn(0.01f, 1f)
            window.attributes = window.attributes.apply { screenBrightness = light }
            return light
        }
    }
}

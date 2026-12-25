package org.pyfold.yolostream

import org.pyfold.yolostream.design.DesignGroup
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
import androidx.compose.foundation.selection.selectable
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

/** What the settings ask of the app. */
interface Doors {
    fun icon(name: String)
    fun canLock(): Boolean
    fun login(mail: String, password: String)
    fun logout()
    fun sync()
    fun forget()
    fun web(url: String)
    fun say(text: String)
    /** Asks the server whether it is there, and says it in words. */
    suspend fun lampac(url: String, token: String): String = ""
}

@Composable
fun SettingsScreens(at: String, s: Settings, account: String?, shelves: List<Shelf>, journal: Map<String, Visit>, change: ((Settings) -> Settings) -> Unit, doors: Doors, onBack: () -> Unit, onOpen: (String) -> Unit) {
    when (at) {
        "look" -> LookPage(s, change, doors, onBack)
        "home" -> ShelvesPage(s, shelves, change, onBack)
        "privacy" -> PrivacyPage(s, change, doors, onBack) { onOpen("journal") }
        "journal" -> JournalPage(s, journal, change, doors, onBack)
        "choice" -> ChoicePage(s, change, onBack)
        "player" -> PlayerPage(s, change, onBack)
        "lampac" -> LampacPage(s, change, doors, onBack)
        "account" -> AccountPage(s, account, change, doors, onBack)
        else -> SettingsPage(s, account, onBack, onOpen)
    }
}

@Composable
private fun SettingsPage(s: Settings, account: String?, onBack: () -> Unit, onOpen: (String) -> Unit) = Page("Настройки", onBack) {
    item {
        Group {
            Line("Вид", text = "Цвет, скругление, плотность", icon = D.drawable.ic_palette, onClick = { onOpen("look") })
            Line("Главная", text = "Полки, постеры, порядок", icon = D.drawable.ic_dashboard_customize, onClick = { onOpen("home") })
        }
    }
    item {
        Group {
            Line("Приватность", text = "Инкогнито, замок, DNS, прокси, журнал сети", icon = D.drawable.ic_shield, onClick = { onOpen("privacy") })
            Line("Аккаунт", text = account ?: "Без аккаунта, всё на телефоне", icon = D.drawable.ic_login, onClick = { onOpen("account") })
        }
    }
    item {
        Group {
            Line("Выбор источника", text = "Качество, размер, язык", icon = D.drawable.ic_high_quality, onClick = { onOpen("choice") })
            Line("Lampac NextGen", text = lampacLine(s.lampac), icon = D.drawable.ic_live_tv, onClick = { onOpen("lampac") })
            Line("Плеер", text = "Жесты, субтитры, следующая серия", icon = D.drawable.ic_play_arrow, onClick = { onOpen("player") })
        }
    }
    item {
        Text(
            "YoloStream ${BuildConfig.VERSION_NAME}\nНеофициальный форк на ядре Stremio (MIT). Без аналитики и отчётов.",
            Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun Slide(name: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, onChange: (Float) -> Unit) {
    var now by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(show(now), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
        }
        Slider(now, { now = it }, Modifier.semantics { contentDescription = name }, valueRange = range, onValueChangeFinished = { onChange(now) })
    }
}

@Composable
private fun Pick(name: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text(name, Modifier.padding(horizontal = 18.dp), style = MaterialTheme.typography.titleMedium)
        content()
    }
}

private val seeds = listOf(0xFF6750A4, 0xFF3F6FD9, 0xFF00897B, 0xFF3E8E41, 0xFFB58900, 0xFFD8572A, 0xFFC2185B, 0xFF808080)

@Composable
private fun LookPage(s: Settings, change: ((Settings) -> Settings) -> Unit, doors: Doors, onBack: () -> Unit) {
    fun look(f: (Look) -> Look) = change { it.copy(look = f(it.look)) }
    val l = s.look
    Page("Вид", onBack) {
        item { DesignGroup() }
        item {
            Group {
                Pick("Тема") { Chips(listOf("system" to "Как в системе", "dark" to "Тёмная", "light" to "Светлая"), { it.first == l.theme }, { it.second }, side = 14.dp) { v -> look { it.copy(theme = v.first) } } }
                Toggle("Цвет от фильма", l.tint, "Страница и плеер берут цвет с картинки") { v -> look { it.copy(tint = v) } }
                Toggle("Чёрный фон", l.amoled, "Для экранов OLED, в тёмной теме") { v -> look { it.copy(amoled = v) } }
            }
        }
        item {
            Group {
                Toggle("Цвет обоев", l.wallpaper, "Material You") { v -> look { it.copy(wallpaper = v) } }
                Pick("Свой цвет") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(seeds) { x ->
                            val on = !l.wallpaper && l.seed == x.toInt()
                            val corner by animateDpAsState(if (on) 18.dp else 28.dp, Motion.move(), label = "seed")
                            Box(
                                Modifier.size(56.dp).slab(RoundedCornerShape(corner), scheme(Color(x), dark = true, amoled = false).primary)
                                    .selectable(on, role = Role.RadioButton) { look { it.copy(seed = x.toInt(), wallpaper = false) } }.semantics { contentDescription = "Цвет " + (seeds.indexOf(x) + 1) },
                                Alignment.Center,
                            ) { if (on) Glyph(D.drawable.ic_check, tint = Color.Black) }
                        }
                    }
                }
            }
        }
        item {
            Group {
                Slide("Скругление", l.corners, 0.2f..1.4f, { "${(it * 100).toInt()}%" }) { v -> look { it.copy(corners = v) } }
                Slide("Воздух между строками", l.density, 0.7f..1.2f, { "${(it * 100).toInt()}%" }) { v -> look { it.copy(density = v) } }
            }
        }
        item {
            Group {
                Pick("Значок") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(icons) { (name, color) ->
                            Box(Modifier.size(64.dp).slab(LocalForm.current.shape(22), Color(color)).clickable(role = Role.Button) { doors.icon(name) }.semantics { contentDescription = "Значок $name" }, Alignment.Center) {
                                Glyph(D.drawable.ic_play_arrow, tint = Color.White, size = 40.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelvesPage(s: Settings, shelves: List<Shelf>, change: ((Settings) -> Settings) -> Unit, onBack: () -> Unit) {
    fun home(f: (HomeLook) -> HomeLook) = change { it.copy(home = f(it.home)) }
    val h = s.home
    val list = arrange(shelves, h.copy(hidden = emptySet()))
    fun move(key: String, by: Int) {
        val keys = list.map { it.key }.toMutableList()
        val i = keys.indexOf(key)
        val to = i + by
        if (i < 0 || to !in keys.indices) return
        keys.add(to, keys.removeAt(i))
        home { it.copy(order = keys) }
    }
    Page("Главная", onBack) {
        item {
            Group {
                Slide("Постеры", h.poster.toFloat(), 96f..190f, { "${it.toInt()}" }) { v -> home { it.copy(poster = v.toInt()) } }
                Toggle("Русские названия", h.russian, "Берутся из самого приложения, без сети") { v -> home { it.copy(russian = v) } }
                Toggle("Русские описания", h.about, "Из Википедии: она увидит, какую страницу ты открыл") { v -> home { it.copy(about = v) } }
                Toggle("Названия под постерами", h.names) { v -> home { it.copy(names = v) } }
                Toggle("Большие карточки сверху", h.hero) { v -> home { it.copy(hero = v) } }
                Pick("Открывать сначала") { Chips(Tab.entries, { it.name == h.start }, { it.title }, side = 14.dp) { v -> home { it.copy(start = v.name) } } }
            }
        }
        if (list.isNotEmpty()) {
            item {
                Group(title = "Полки") {
                    list.forEachIndexed { i, x ->
                        val on = x.key !in h.hidden
                        Line(x.name, text = if (on) null else "Скрыта", end = {
                            RoundButton(D.drawable.ic_arrow_upward, "Выше: ${x.name}", Modifier.alpha(if (i == 0) 0.3f else 1f)) { move(x.key, -1) }
                            RoundButton(if (on) D.drawable.ic_visibility else D.drawable.ic_visibility_off, if (on) "Скрыть ${x.name}" else "Показать ${x.name}") {
                                home { it.copy(hidden = if (on) it.hidden + x.key else it.hidden - x.key) }
                            }
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacyPage(s: Settings, change: ((Settings) -> Settings) -> Unit, doors: Doors, onBack: () -> Unit, onJournal: () -> Unit) {
    fun privacy(f: (Privacy) -> Privacy) = change { it.copy(privacy = f(it.privacy)) }
    val p = s.privacy
    var proxy by rememberSaveable { mutableStateOf(p.proxy) }
    Page("Приватность", onBack) {
        item {
            Group {
                Toggle("Инкогнито", p.incognito, "Просмотр не попадает в историю и аккаунт", D.drawable.ic_visibility_off) { v -> privacy { it.copy(incognito = v) } }
                Toggle("Замок", p.lock, "Отпечаток или код телефона при входе", D.drawable.ic_fingerprint) { v ->
                    if (v && !doors.canLock()) doors.say("Сначала включи блокировку экрана на телефоне") else privacy { it.copy(lock = v) }
                }
                Toggle("Скрывать экран", p.secure, "Без снимков и картинки в недавних", D.drawable.ic_lock) { v -> privacy { it.copy(secure = v) } }
            }
        }
        item {
            Group(title = "Сеть") {
                Pick("Шифрованный DNS") {
                    Chips(listOf("system" to "Системный") + Net.resolvers.map { it.key to it.value.name }, { it.first == p.dns }, { it.second }, side = 14.dp) { v -> privacy { it.copy(dns = v.first) } }
                }
                if (p.dns != "system") Hint("Если этот DNS недоступен, приложение останется без сети и не вернётся к системному.")
                Toggle("Только HTTPS", p.httpsOnly, "Кроме устройств в домашней сети", D.drawable.ic_lock) { v -> privacy { it.copy(httpsOnly = v) } }
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Field(proxy, "socks5://адрес:порт", icon = D.drawable.ic_public, keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)) { proxy = it }
                    if (proxy.trim() != p.proxy) {
                        BigButton(if (proxy.isBlank()) "Убрать прокси" else "Включить прокси", Modifier.fillMaxWidth()) {
                            if (proxy.isNotBlank() && Net.proxyOf(proxy) == null) doors.say("Нужен вид socks5://адрес:порт или http://адрес:порт")
                            else privacy { it.copy(proxy = proxy.trim()) }
                        }
                    }
                }
            }
        }
        item {
            Group {
                Line("Журнал сети", text = "Куда ходит приложение", icon = D.drawable.ic_history, onClick = onJournal)
            }
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, Modifier.padding(horizontal = 18.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun JournalPage(s: Settings, journal: Map<String, Visit>, change: ((Settings) -> Settings) -> Unit, doors: Doors, onBack: () -> Unit) {
    val hosts = remember(journal, s.privacy.blocked) {
        (journal.values + s.privacy.blocked.filter { it !in journal }.map { Visit(it, 0, 0, 0) }).sortedByDescending { it.count + it.stopped }
    }
    Page("Журнал сети", onBack, { RoundButton(D.drawable.ic_delete, "Стереть журнал и кэш", onClick = doors::forget) }) {
        item { Hint("Все адреса, к которым приложение обращалось с запуска. Список живёт только в памяти. Торренты сюда не входят.") }
        if (hosts.isEmpty()) item { Empty(D.drawable.ic_public_off, "Пока тихо", "Запросов ещё не было.") }
        else item {
            Group {
                hosts.forEach { v ->
                    val shut = v.host in s.privacy.blocked
                    Line(v.host, text = "Запросов: ${v.count}" + if (v.stopped > 0) ", остановлено: ${v.stopped}" else "", end = {
                        RoundButton(
                            D.drawable.ic_block, if (shut) "Разрешить ${v.host}" else "Запретить ${v.host}",
                            color = if (shut) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) { change { it.copy(privacy = it.privacy.copy(blocked = if (shut) it.privacy.blocked - v.host else it.privacy.blocked + v.host)) } }
                    })
                }
            }
        }
    }
}

@Composable
private fun ChoicePage(s: Settings, change: ((Settings) -> Settings) -> Unit, onBack: () -> Unit) {
    fun choice(f: (Choice) -> Choice) = change { it.copy(choice = f(it.choice)) }
    val c = s.choice
    Page("Выбор источника", onBack) {
        item {
            Group {
                Toggle("Запускать сразу", c.auto, "Кнопка «Смотреть» берёт лучший источник. Если он молчит, пробует следующий", D.drawable.ic_bolt) { v -> choice { it.copy(auto = v) } }
                Pick("Качество") { Chips(listOf(480, 720, 1080, 2160), { it == c.quality }, { if (it == 2160) "4K" else "${it}p" }, side = 14.dp) { v -> choice { it.copy(quality = v) } } }
                Pick("Размер файла") { Chips(listOf(0, 2, 5, 10, 20, 40), { it == c.maxGb }, { if (it == 0) "Любой" else "до $it ГБ" }, side = 14.dp) { v -> choice { it.copy(maxGb = v) } } }
                Pick("Язык озвучки") { Chips(Picker.languages.toList(), { it.first == c.language }, { it.second }, side = 14.dp) { v -> choice { it.copy(language = v.first) } } }
            }
        }
        item { Hint("Качество, размер и язык читаются из названия источника. Если источник их не пишет, выбор будет наугад.") }
    }
}

fun lampacLine(l: LampacLook): String = when {
    l.url.isEmpty() -> "Встроенный источник, нужен адрес сервера"
    !l.on -> "Выключен"
    else -> l.url.substringAfter("://")
}

@Composable
private fun LampacPage(s: Settings, change: ((Settings) -> Settings) -> Unit, doors: Doors, onBack: () -> Unit) {
    val l = s.lampac
    var url by rememberSaveable { mutableStateOf(l.url) }
    // not saveable: it opens the server to anybody
    var token by remember { mutableStateOf(l.token) }
    var answer by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Page("Lampac NextGen", onBack) {
        if (l.url.isNotEmpty()) item {
            Group { Toggle("Искать в Lampac", l.on, "Отсюда приходит всё видео, и аниме тоже", D.drawable.ic_live_tv) { v -> change { it.copy(lampac = it.lampac.copy(on = v)) } } }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(url, "192.168.1.5:9118", icon = D.drawable.ic_link, keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)) { url = it }
                Field(token, "Токен, если сервер его просит", icon = D.drawable.ic_key, keyboard = KeyboardOptions(keyboardType = KeyboardType.Password), look = PasswordVisualTransformation()) { token = it }
                BigButton(if (asking) "Проверяю…" else "Проверить и включить", Modifier.fillMaxWidth(), D.drawable.ic_check, enabled = !asking && url.isNotBlank()) {
                    val found = Lampac.address(url)
                    if (found == null) {
                        answer = "Адрес записан неверно"
                    } else {
                        url = found.first
                        if (found.second.isNotEmpty()) token = found.second
                        val look = LampacLook(true, url, token.trim())
                        asking = true
                        scope.launch {
                            answer = doors.lampac(look.url, look.token)
                            asking = false
                            // kept even when the server is silent: it may simply be switched off now
                            change { it.copy(lampac = look) }
                        }
                    }
                }
                if (l.url.isNotEmpty()) BigButton("Забыть сервер", Modifier.fillMaxWidth(), quiet = true) {
                    url = ""
                    token = ""
                    answer = ""
                    change { it.copy(lampac = LampacLook()) }
                }
            }
        }
        if (answer.isNotEmpty()) item { Hint(answer) }
        item { Hint("Подойдёт адрес сервера или ссылка плагина online.js. Сервер ставится у себя на компьютере, роутере или VPS, своего у YoloStream нет.") }
        item { Hint("Сервер видит, что ты открываешь, и твой IP. Он же решает, какие источники опрашивать.") }
    }
}

@Composable
private fun PlayerPage(s: Settings, change: ((Settings) -> Settings) -> Unit, onBack: () -> Unit) {
    fun player(f: (PlayerLook) -> PlayerLook) = change { it.copy(player = f(it.player)) }
    val p = s.player
    Page("Плеер", onBack) {
        item {
            Group {
                Toggle("Жесты", p.gestures, "Слева яркость, справа громкость, вбок перемотка", D.drawable.ic_swipe) { v -> player { it.copy(gestures = v) } }
                Pick("Двойное касание") { Chips(listOf(5, 10, 15, 30), { it == p.step }, { "$it с" }, side = 14.dp) { v -> player { it.copy(step = v) } } }
                Pick("Скорость при удержании") { Chips(listOf(1.5f, 2f, 3f), { it == p.holdSpeed }, { times(it) }, side = 14.dp) { v -> player { it.copy(holdSpeed = v) } } }
                Pick("Пропуск заставки") { Chips(listOf(0, 60, 85, 90), { it == p.skip }, { if (it == 0) "Нет" else "$it с" }, side = 14.dp) { v -> player { it.copy(skip = v) } } }
            }
        }
        item {
            Group {
                Toggle("Следующая серия сама", p.next, icon = D.drawable.ic_skip_next) { v -> player { it.copy(next = v) } }
                Toggle("Пропускать рекламу", p.ads, "Там, где источник её отметил") { v -> player { it.copy(ads = v) } }
                Toggle("Пропускать заставку самому", p.intro, "Перемотай её один раз, и приложение запомнит место для всего сезона") { v -> player { it.copy(intro = v) } }
                Toggle("Картинка в картинке", p.pip, "Когда уходишь из приложения", D.drawable.ic_picture_in_picture_alt) { v -> player { it.copy(pip = v) } }
            }
        }
        item {
            Group(title = "Субтитры") {
                Toggle("Включать сразу", p.subtitlesOn, icon = D.drawable.ic_subtitles) { v -> player { it.copy(subtitlesOn = v) } }
                Toggle("Если нет нужной озвучки", p.rescue, "Субтитры включатся сами") { v -> player { it.copy(rescue = v) } }
                Pick("Язык") { Chips(Picker.languages.toList().drop(1), { it.first == p.subtitles }, { it.second }, side = 14.dp) { v -> player { it.copy(subtitles = v.first) } } }
                Slide("Размер", p.subtitleSize.toFloat(), 14f..40f, { "${it.toInt()}" }) { v -> player { it.copy(subtitleSize = v.toInt()) } }
                Toggle("Подложка", p.subtitleBack) { v -> player { it.copy(subtitleBack = v) } }
            }
        }
    }
}

@Composable
private fun AccountPage(s: Settings, account: String?, change: ((Settings) -> Settings) -> Unit, doors: Doors, onBack: () -> Unit) {
    // not saveable: a password has no business in the saved state
    var mail by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Page("Аккаунт", onBack) {
        if (account != null) {
            item {
                Group {
                    Line(account, text = "Вход выполнен", icon = D.drawable.ic_verified_user)
                    Toggle("Синхронизация при запуске", s.privacy.syncOnStart, icon = D.drawable.ic_refresh) { v -> change { it.copy(privacy = it.privacy.copy(syncOnStart = v)) } }
                    Line("Синхронизировать сейчас", icon = D.drawable.ic_cloud_download, onClick = doors::sync)
                    Line("Выйти", text = "Библиотека на телефоне очистится", icon = D.drawable.ic_logout, onClick = doors::logout)
                }
            }
        } else {
            item {
                Tile(Modifier.fillMaxWidth()) {
                    Text("Аккаунт не нужен", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Всё работает и без него, библиотека хранится на телефоне. С аккаунтом Stremio его серверы узнают, что ты смотришь и какие дополнения стоят, зато это видно на других устройствах.",
                        Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(mail, "Почта", keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false)) { mail = it }
                    Field(password, "Пароль", keyboard = KeyboardOptions(keyboardType = KeyboardType.Password), look = PasswordVisualTransformation()) { password = it }
                    BigButton("Войти", Modifier.fillMaxWidth(), D.drawable.ic_login, enabled = mail.contains('@') && password.isNotEmpty()) { doors.login(mail, password); password = "" }
                    BigButton("Создать аккаунт на сайте", Modifier.fillMaxWidth(), quiet = true) { doors.web("https://www.stremio.com/register") }
                }
            }
        }
    }
}

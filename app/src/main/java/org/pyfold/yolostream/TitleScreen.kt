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

@Composable
fun TitleScreen(
    d: Details, searching: String?, onBack: () -> Unit, onPlay: (Episode?) -> Unit, onSources: (Episode?) -> Unit, onSave: (Boolean) -> Unit,
    onWatched: (Boolean) -> Unit, onEpisodeWatched: (Episode) -> Unit, onSeasonWatched: (Int, Boolean) -> Unit, onTrailer: () -> Unit, onShare: () -> Unit, about: String? = null,
    loads: Map<String, Load> = emptyMap(), onLoad: (Episode?) -> Unit = {},
) {
    val list = rememberLazyListState()
    val c = MaterialTheme.colorScheme
    val form = LocalForm.current
    val t = d.title
    val e = edges(24.dp)
    val seasons = remember(d.episodes) { d.episodes.map { it.season }.distinct().sortedBy { if (it == 0) Int.MAX_VALUE else it } }
    val current = remember(d.episodes) { nextUp(d) }
    var chosen by rememberSaveable(t.id) { mutableStateOf<Int?>(null) }
    val season = chosen ?: current?.season ?: seasons.firstOrNull()
    val episodes = remember(d.episodes, season) { d.episodes.filter { it.season == season }.sortedBy { it.number } }
    var whole by rememberSaveable(t.id) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = e.calculateBottomPadding()), verticalArrangement = Arrangement.spacedBy(form.space(10))) {
            item(key = "top", contentType = "top") {
                Box(Modifier.fillMaxWidth().height(440.dp).clipToBounds()) {
                    Picture(t.back ?: t.poster, null, Modifier.fillMaxSize().graphicsLayer { if (list.firstVisibleItemIndex == 0) translationY = list.firstVisibleItemScrollOffset * 0.45f })
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.35f), 0.3f to Color.Transparent, 0.55f to c.background.copy(alpha = 0.35f), 1f to c.background)))
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp)) {
                        Column {
                            Text(t.label, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (t.label != t.name) Text(t.name, color = c.onSurfaceVariant, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Facts(t)
                    }
                }
            }
            item(key = "play", contentType = "play") {
                Column(Modifier.padding(horizontal = 10.dp), Arrangement.spacedBy(8.dp)) {
                    val label = searching ?: when {
                        current != null -> (if (current.progress > 0.01f) "Продолжить " else "Смотреть ") + "${current.season}×${current.number}"
                        t.progress > 0.01f && !t.watched -> "Продолжить"
                        else -> "Смотреть"
                    }
                    BigButton(label, Modifier.fillMaxWidth(), D.drawable.ic_play_arrow, enabled = searching == null) { onPlay(current) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Act(if (t.saved) D.drawable.ic_bookmark_added else D.drawable.ic_bookmark_add, "Моё", t.saved) { onSave(!t.saved) }
                        Act(D.drawable.ic_done_all, if (t.watched) "Готово" else "Отметить", t.watched) { onWatched(!t.watched) }
                        Act(D.drawable.ic_sort, "Источники", false) { onSources(current) }
                        val x = loads[current?.id ?: t.id]
                        Act(
                            if (x?.done == true) D.drawable.ic_check else D.drawable.ic_download,
                            when {
                                x == null || x.state == Load.State.ERROR -> "Скачать"
                                x.done -> "Скачано"
                                x.state == Load.State.GOING -> "${(x.part * 100).toInt()}%"
                                else -> "В очереди"
                            }, x?.done == true,
                        ) { onLoad(current) }
                        if (d.trailer != null) Act(D.drawable.ic_movie, "Трейлер", false, onTrailer)
                    }
                }
            }
            val words = about ?: t.text
            if (words != null) {
                item(key = "text", contentType = "text") {
                    Tile(Modifier.padding(horizontal = 10.dp).fillMaxWidth().animateContentSize(Motion.move()), onClick = { whole = !whole }) {
                        Text(words, style = MaterialTheme.typography.bodyLarge, maxLines = if (whole) 40 else 4, overflow = TextOverflow.Ellipsis)
                        if (d.directors.isNotEmpty()) People("Режиссёр", d.directors)
                        if (d.cast.isNotEmpty()) People("В ролях", d.cast)
                    }
                }
            }
            if (seasons.size > 1) {
                item(key = "seasons", contentType = "seasons") { Chips(seasons, { it == season }, { if (it == 0) "Спецвыпуски" else "Сезон $it" }) { chosen = it } }
            }
            if (episodes.isNotEmpty()) {
                item(key = "season") {
                    val all = episodes.all { it.watched }
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${episodes.count { it.watched }} из ${episodes.size}", Modifier.weight(1f), color = c.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (all) "Снять отметки" else "Отметить сезон",
                            Modifier.clip(CircleShape).clickable(role = Role.Button) { season?.let { onSeasonWatched(it, !all) } }.padding(horizontal = 14.dp, vertical = 12.dp),
                            color = c.primary, style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }
            items(episodes, key = { it.id }, contentType = { "episode" }) { x -> EpisodeCard(x, x.id == current?.id, loads[x.id], { onLoad(x) }, { onPlay(x) }) { onEpisodeWatched(x) } }
        }
        Row(Modifier.fillMaxWidth().padding(top = e.calculateTopPadding(), start = 10.dp, end = 10.dp), Arrangement.SpaceBetween) {
            RoundButton(D.drawable.ic_arrow_back, "Назад", onClick = onBack)
            RoundButton(D.drawable.ic_share, "Поделиться", onClick = onShare)
        }
    }
}

/** The episode to go on with. */
fun nextUp(d: Details): Episode? {
    val list = d.episodes.filter { !it.soon && it.season > 0 }.sortedWith(compareBy({ it.season }, { it.number }))
    list.firstOrNull { it.progress > 0.01f && !it.watched }?.let { return it }
    val last = list.indexOfLast { it.watched }
    return list.getOrNull(last + 1) ?: list.firstOrNull() ?: d.episodes.firstOrNull { !it.soon }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Facts(t: Title) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        t.rating?.let { Mark("★ $it", color = MaterialTheme.colorScheme.primary, ink = MaterialTheme.colorScheme.onPrimary) }
        t.year?.let { Mark(it) }
        if (t.minutes > 0) Mark(long(t.minutes))
        t.genres.take(3).forEach { Mark(genreName(it)) }
    }
}

@Composable
private fun People(what: String, names: List<String>) {
    Text(what, Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
    Text(names.take(6).joinToString(), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun RowScope.Act(icon: Int, name: String, on: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val back by animateColorAsState(if (on) c.primaryContainer else c.surfaceContainer, Motion.fade(), label = "act")
    val ink = if (on) c.onPrimaryContainer else c.onSurface
    Column(
        Modifier.weight(1f).springy(source, 0.93f).slab(LocalForm.current.shape(24), back).toggleableOrClick(source, on, onClick).padding(vertical = 12.dp),
        Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally,
    ) {
        Glyph(icon, tint = ink, size = 26.dp)
        Text(name, color = ink, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

private fun Modifier.toggleableOrClick(source: MutableInteractionSource, on: Boolean, onClick: () -> Unit) =
    clickable(source, null, role = Role.Button, onClick = onClick).semantics { selected = on }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeCard(x: Episode, current: Boolean, load: Load?, onLoad: () -> Unit, onClick: () -> Unit, onMark: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.padding(horizontal = 10.dp).springy(source, 0.98f).fillMaxWidth().slab(LocalForm.current.shape(26), if (current) c.secondaryContainer else c.surfaceContainer)
            .combinedClickable(source, null, enabled = !x.soon, role = Role.Button, onLongClickLabel = "Отметить", onLongClick = onMark, onClick = onClick).padding(8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.width(132.dp).aspectRatio(16f / 9f).clip(LocalForm.current.shape(20))) {
            Picture(x.picture, x.number.toString(), Modifier.fillMaxSize())
            if (x.watched) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).slab(CircleShape, c.primary), Alignment.Center) { Glyph(D.drawable.ic_check, tint = c.onPrimary, size = 17.dp) }
            else if (x.progress > 0.01f) Bar(x.progress, Modifier.align(Alignment.BottomCenter).padding(7.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(if (x.number > 0) "${x.number}. ${x.name}" else x.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (x.soon) "Выйдет ${x.date.orEmpty()}" else x.date.orEmpty(), color = if (x.soon) c.tertiary else c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (!x.soon) when {
            load?.done == true -> Glyph(D.drawable.ic_check, Modifier.padding(horizontal = 14.dp), c.primary)
            load == null || load.state == Load.State.ERROR -> RoundButton(D.drawable.ic_download, "Скачать серию ${x.number}", color = Color.Transparent, onClick = onLoad)
            else -> Text(if (load.state == Load.State.GOING) "${(load.part * 100).toInt()}%" else "…", Modifier.width(52.dp), color = c.primary, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun ColumnScope.SourcesBody(all: List<Source>, waiting: Int, choice: Choice, torrents: Boolean, now: Source? = null, onLampac: (() -> Unit)? = null, onSource: (Source) -> Unit) {
    var height by rememberSaveable { mutableIntStateOf(0) }
    val sorted = remember(all, choice, torrents) { Picker.sorted(all, choice, torrents) }
    val heights = remember(all) { all.map { it.facts.height }.filter { it > 0 }.distinct().sortedDescending() }
    val best = remember(all, choice, torrents) { Picker.best(all, choice, torrents) }
    if (heights.size > 1) Chips(listOf(0) + heights, { it == height }, { if (it == 0) "Все" else if (it == 2160) "4K" else "${it}p" }, side = 0.dp) { height = it }
    if (waiting > 0) Text("Жду ответа ещё от $waiting", Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (all.isEmpty() && waiting == 0) {
        if (onLampac != null) Empty(D.drawable.ic_live_tv, "Lampac не подключён", "Видео приходит с сервера Lampac. Вставь его ссылку, и источники появятся.", button = "Подключить", onClick = onLampac)
        else Empty(D.drawable.ic_live_tv, "Источников нет", "Сервер ничего не нашёл. Новинки появляются не сразу, а иногда источник просто молчит: попробуй позже.")
    }
    sorted.filter { height == 0 || it.facts.height == height }.take(60).forEach { s -> SourceCard(s, s == best, s == now) { onSource(s) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceCard(s: Source, best: Boolean, now: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val f = s.facts
    Tile(Modifier.fillMaxWidth(), if (now) c.primaryContainer else c.surfaceContainerHigh, LocalForm.current.shape(24), PaddingValues(14.dp), onClick) {
                        val c = MaterialTheme.colorScheme
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (best) Mark("лучший", color = c.primary, ink = c.onPrimary)
            if (f.height > 0) Mark(if (f.height == 2160) "4K" else "${f.height}p")
            if (f.bytes > 0) Mark(size(f.bytes))
            f.hdr?.let { Mark(it) }
            f.codec?.let { Mark(it) }
            f.sound?.let { Mark(it) }
            f.languages.forEach { Mark(it.uppercase()) }
            if (s.kind == Kind.TORRENT) Mark(if (f.seeds >= 0) "торрент · ${f.seeds}" else "торрент", color = c.tertiaryContainer, ink = c.onTertiaryContainer)
            if (s.kind == Kind.OUTSIDE || s.kind == Kind.YOUTUBE) Mark("вне приложения")
            if (f.camera) Mark("экранка", color = c.errorContainer, ink = c.onErrorContainer)
        }
        Text(s.text.ifEmpty { s.name }.lineSequence().first(), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(s.addon, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

/** Said once, before the first torrent. */
@Composable
fun ColumnScope.TorrentBody(proxy: Boolean, onNo: () -> Unit, onYes: () -> Unit) {
    Text(
        "Торрент качается прямо от других людей. Каждый из них видит твой IP, а телефон раздаёт им то, что уже скачал." +
            if (proxy) " Сейчас всё пойдёт через твой прокси SOCKS5." else " Скрыть адрес можно через VPN или прокси SOCKS5 в настройках.",
        Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
    )
    Text("После просмотра файл удаляется с телефона.", Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BigButton("Не надо", Modifier.weight(1f), quiet = true, onClick = onNo)
        BigButton("Разрешить", Modifier.weight(1f), onClick = onYes)
    }
}

package org.pyfold.yolostream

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
fun HomeScreen(
    shelves: List<Shelf>, going: List<Title>, look: HomeLook, incognito: Boolean,
    onTitle: (Title) -> Unit, onResume: (Title) -> Unit, onHold: (Title) -> Unit, onShelf: (Shelf) -> Unit,
    onIncognito: () -> Unit, onWheel: () -> Unit, onSettings: () -> Unit,
) {
    val e = edges()
    val form = LocalForm.current
    val shown = remember(shelves, look.order, look.hidden) { arrange(shelves, look) }
    val heroes = remember(shown) { shown.firstOrNull { it.titles.any { t -> t.back != null } }?.titles.orEmpty().filter { it.back != null }.take(7) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = e, verticalArrangement = Arrangement.spacedBy(form.space(14))) {
        item(key = "head", contentType = "head") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text("YoloStream", Modifier.weight(1f).padding(start = 8.dp).semantics { heading() }, style = MaterialTheme.typography.headlineLarge, maxLines = 1)
                RoundButton(
                    D.drawable.ic_visibility_off, if (incognito) "Инкогнито включено" else "Включить инкогнито",
                    color = if (incognito) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, onClick = onIncognito,
                )
                RoundButton(D.drawable.ic_settings, "Настройки", onClick = onSettings)
            }
        }
        if (look.hero && heroes.isNotEmpty()) item(key = "hero", contentType = "hero") { Heroes(heroes, onTitle) }
        if (going.isNotEmpty()) {
            item(key = "going", contentType = "going") {
                Column(verticalArrangement = Arrangement.spacedBy(form.space(8))) {
                    ShelfName("Продолжить", null)
                    LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(going, key = { it.id }) { t -> Going(t, { onHold(t) }) { onResume(t) } }
                    }
                }
            }
        }
        item(key = "wheel", contentType = "wheel") { WheelCard(Modifier.padding(horizontal = 10.dp), onWheel) }
        if (shown.isEmpty()) {
            item(key = "empty") { Empty(D.drawable.ic_theaters, "Полок пока нет", "Каталоги приносят дополнения. Если интернет есть, а полок нет, проверь DNS и прокси в настройках.", Modifier.padding(horizontal = 10.dp)) }
        }
        items(shown, key = { it.key }, contentType = { "shelf" }) { s ->
            Column(verticalArrangement = Arrangement.spacedBy(form.space(8))) {
                ShelfName(s.name) { onShelf(s) }
                LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.loading) items(5) { Box(Modifier.width(look.poster.dp).aspectRatio(2f / 3f).clip(form.shape(22)).background(MaterialTheme.colorScheme.surfaceContainer)) }
                    items(s.titles.size.coerceAtMost(30), key = { s.titles[it].id }, contentType = { "poster" }) { i ->
                        val t = s.titles[i]
                        Poster(t, Modifier.width((look.poster * (t.ratio / (2f / 3f)).coerceAtMost(1.8f)).dp), look.names, { onHold(t) }) { onTitle(t) }
                    }
                }
            }
        }
    }
}

/** The shelves in the order of the user, new ones after them. */
fun arrange(all: List<Shelf>, look: HomeLook): List<Shelf> {
    val place = look.order.withIndex().associate { it.value to it.index }
    return all.filter { it.key !in look.hidden }.distinctBy { it.key }.sortedBy { place[it.key] ?: Int.MAX_VALUE }
}

@Composable
private fun ShelfName(name: String, onMore: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp).clip(LocalForm.current.shape(16)).then(if (onMore != null) Modifier.clickable(role = Role.Button, onClickLabel = "Показать всё", onClick = onMore) else Modifier)
            .heightIn(min = if (onMore != null) 44.dp else 34.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onMore != null) Glyph(D.drawable.ic_arrow_back, Modifier.rotate(180f), MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Heroes(titles: List<Title>, onTitle: (Title) -> Unit) {
    val pager = rememberPagerState { titles.size }
    HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 10.dp), pageSpacing = 8.dp, key = { titles[it].id }) { i ->
        val t = titles[i]
        val source = remember { MutableInteractionSource() }
        Box(
            Modifier.springy(source, 0.98f).fillMaxWidth().aspectRatio(1.28f).clip(LocalForm.current.shape(34)).clickable(source, null, role = Role.Button) { onTitle(t) }
                .semantics(mergeDescendants = true) {},
        ) {
            Picture(t.back, null, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f))))
            Column(Modifier.align(Alignment.BottomStart).padding(20.dp), Arrangement.spacedBy(10.dp)) {
                Text(t.name, color = Color.White, style = MaterialTheme.typography.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    t.rating?.let { Mark("★ $it", color = MaterialTheme.colorScheme.primary, ink = MaterialTheme.colorScheme.onPrimary) }
                    t.year?.let { Mark(it, color = Color.White.copy(alpha = 0.2f), ink = Color.White) }
                    t.genres.firstOrNull()?.let { Mark(genreName(it), color = Color.White.copy(alpha = 0.2f), ink = Color.White) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Going(t: Title, onLong: () -> Unit, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.springy(source).width(286.dp).height(118.dp).clip(LocalForm.current.shape(28)).background(c.surfaceContainer)
            .combinedClickable(source, null, role = Role.Button, onClickLabel = "Продолжить", onLongClick = onLong, onClick = onClick),
    ) {
        Picture(t.poster, null, Modifier.fillMaxHeight().width(82.dp))
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 14.dp), Arrangement.SpaceBetween) {
            Column {
                Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val ep = t.videoId?.split(':')?.takeIf { it.size >= 3 }?.let { "${it[it.size - 2]}×${it.last()}" }
                Text(listOfNotNull(ep, "${(t.progress * 100).toInt()}%").joinToString(" · "), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            Bar(t.progress)
        }
    }
}

@Composable
private fun WheelCard(modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Tile(modifier.fillMaxWidth(), c.primaryContainer, LocalForm.current.shape(30), PaddingValues(16.dp), onClick) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(D.drawable.ic_casino, color = c.primary, ink = c.onPrimary, size = 56.dp)
            Column(Modifier.weight(1f)) {
                Text("Что посмотреть?", color = c.onPrimaryContainer, style = MaterialTheme.typography.titleLarge)
                Text("Подберу по времени и жанру", color = c.onPrimaryContainer.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** An evening chosen by chance, though not blindly. Everything is reckoned on the phone. */
@Composable
fun WheelScreen(pool: List<Title>, onBack: () -> Unit, onTitle: (Title) -> Unit, first: Long? = null) {
    var type by rememberSaveable { mutableStateOf("movie") }
    var minutes by rememberSaveable { mutableIntStateOf(0) }
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var seen by remember { mutableStateOf(emptySet<String>()) }
    var turn by remember { mutableIntStateOf(0) }
    val genres = remember(pool, type) { pool.filter { it.type == type }.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(14).map { it.key } }
    val pick = remember(pool.size, type, minutes, genre, turn) {
        Picker.evening(pool, type, minutes, genre, seen, first?.let { kotlin.random.Random(it) } ?: kotlin.random.Random).firstOrNull()
    }
    Page("Что посмотреть", onBack) {
        item(key = "how") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Chips(listOf("movie", "series"), { it == type }, ::typeName, side = 0.dp) { type = it; genre = null }
                Chips(listOf(0, 90, 120, 150), { it == minutes }, { if (it == 0) "Любая длина" else "до " + long(it) }, side = 0.dp) { minutes = it }
                Chips(listOf<String?>(null) + genres, { it == genre }, { it?.let(::genreName) ?: "Любой жанр" }, side = 0.dp) { genre = it }
            }
        }
        item(key = "pick") {
            if (pick == null) {
                Empty(D.drawable.ic_casino, "Ничего не нашлось", if (seen.isEmpty()) "Каталоги не сообщают длину или жанр таких фильмов. Ослабь условия." else "Подходящие закончились.", button = "Сначала") {
                    seen = emptySet(); minutes = 0; genre = null; turn++
                }
            } else {
                AnimatedContent(pick, transitionSpec = { (fadeIn(Motion.fade()) + scaleIn(Motion.move(), 0.9f)) togetherWith (fadeOut(Motion.fade()) + scaleOut(Motion.fade(), 0.95f)) }, label = "pick") { t ->
                    Tile(Modifier.fillMaxWidth(), shape = LocalForm.current.shape(34), padding = PaddingValues(0.dp), onClick = { onTitle(t) }) {
                        Picture(t.back ?: t.poster, t.name, Modifier.fillMaxWidth().aspectRatio(1.4f))
                        Column(Modifier.padding(20.dp), Arrangement.spacedBy(10.dp)) {
                            Text(t.name, style = MaterialTheme.typography.headlineSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                t.rating?.let { Mark("★ $it") }
                                t.year?.let { Mark(it) }
                                if (t.minutes > 0) Mark(long(t.minutes))
                            }
                            t.text?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
        if (pick != null) {
            item(key = "go") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton("Другое", Modifier.weight(1f), D.drawable.ic_casino, quiet = true) { seen = seen + pick.id; turn++ }
                    BigButton("Смотреть", Modifier.weight(1f), D.drawable.ic_play_arrow) { onTitle(pick) }
                }
            }
        }
    }
}

@Composable
fun FindScreen(
    text: String, found: List<Shelf>, d: Discover, look: HomeLook,
    onText: (String) -> Unit, onPill: (Pill) -> Unit, onMore: () -> Unit, onHold: (Title) -> Unit, onTitle: (Title) -> Unit,
) {
    val e = edges()
    val form = LocalForm.current
    val grid = rememberLazyGridState()
    val near by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > grid.layoutInfo.totalItemsCount - 10 } }
    LaunchedEffect(near, d.titles.size, d.loading) { if (near && d.more && !d.loading && text.isBlank()) onMore() }
    LazyVerticalGrid(
        GridCells.Adaptive(look.poster.dp - 14.dp), Modifier.fillMaxSize().imePadding(), grid,
        PaddingValues(10.dp, e.calculateTopPadding(), 10.dp, e.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(form.space(8)), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val wide: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
        item("field", wide) { Field(text, "Фильмы, сериалы, люди", icon = D.drawable.ic_search, keyboard = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false), onChange = onText) }
        if (text.isBlank()) {
            item("pills", wide) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chips(d.types, { it.on }, { it.name }, side = 0.dp, onChoose = onPill)
                    if (d.catalogs.size > 1) Chips(d.catalogs, { it.on }, { it.name }, side = 0.dp, onChoose = onPill)
                    if (d.genres.isNotEmpty()) Chips(d.genres, { it.on }, { it.name }, side = 0.dp, onChoose = onPill)
                }
            }
            if (d.error != null && d.titles.isEmpty()) item("error", wide) { Empty(D.drawable.ic_wifi, "Каталог не открылся", d.error) }
            items(d.titles, key = { it.id }, contentType = { "poster" }) { t -> Poster(t, names = look.names, onLong = { onHold(t) }) { onTitle(t) } }
        } else {
            if (found.isEmpty()) item("none", wide) { Text("Ничего не нашлось", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium) }
            for (s in found) {
                item("name " + s.key, wide) { Text(s.name, Modifier.padding(start = 8.dp, top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge) }
                if (s.loading) items(3, contentType = { "wait" }) { Box(Modifier.aspectRatio(2f / 3f).clip(form.shape(22)).background(MaterialTheme.colorScheme.surfaceContainer)) }
                items(s.titles, key = { s.key + it.id }, contentType = { "poster" }) { t -> Poster(t, names = look.names, onLong = { onHold(t) }) { onTitle(t) } }
            }
        }
    }
}

private val sorts = listOf(
    com.stremio.core.models.LibraryWithFilters.Sort.LastWatched to "Недавние",
    com.stremio.core.models.LibraryWithFilters.Sort.NotWatched to "Не просмотрено",
    com.stremio.core.models.LibraryWithFilters.Sort.Watched to "Просмотрено",
    com.stremio.core.models.LibraryWithFilters.Sort.Name to "По алфавиту",
    com.stremio.core.models.LibraryWithFilters.Sort.TimesWatched to "Любимые",
)

@Composable
fun MineScreen(l: Library, look: HomeLook, onAsk: (String?, com.stremio.core.models.LibraryWithFilters.Sort) -> Unit, onMore: () -> Unit, onHold: (Title) -> Unit, onTitle: (Title) -> Unit) {
    val e = edges()
    val form = LocalForm.current
    var sort by rememberSaveable { mutableIntStateOf(0) }
    val type = l.types.firstOrNull { it.second }?.first
    val grid = rememberLazyGridState()
    val near by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > grid.layoutInfo.totalItemsCount - 10 } }
    LaunchedEffect(near, l.titles.size) { if (near && l.more) onMore() }
    LazyVerticalGrid(
        GridCells.Adaptive(look.poster.dp - 14.dp), Modifier.fillMaxSize(), grid,
        PaddingValues(10.dp, e.calculateTopPadding(), 10.dp, e.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(form.space(8)), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val wide: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
        item("title", wide) { Heading("Моё") }
        item("pills", wide) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (l.types.size > 2) Chips(l.types, { it.second }, { typeName(it.first) }, side = 0.dp) { onAsk(it.first, sorts[sort].first) }
                Chips(sorts.indices.toList(), { it == sort }, { sorts[it].second }, side = 0.dp) { sort = it; onAsk(type, sorts[it].first) }
            }
        }
        if (l.titles.isEmpty()) item("empty", wide) { Empty(D.drawable.ic_bookmark, "Здесь пусто", "Нажми закладку на странице фильма, и он останется здесь. Без аккаунта список хранится только на телефоне.") }
        items(l.titles, key = { it.id }, contentType = { "poster" }) { t -> Poster(t, names = look.names, onLong = { onHold(t) }) { onTitle(t) } }
    }
}

private val gives = mapOf("catalog" to "каталоги", "meta" to "описания", "stream" to "видео", "subtitles" to "субтитры", "addon_catalog" to "список дополнений")

@Composable
fun AddonsScreen(installed: List<Addon>, community: List<Addon>, onTab: (Boolean) -> Unit, onOffer: (String) -> Unit, onSetup: (Addon) -> Unit, onRemove: (Addon) -> Unit, begin: Boolean = false, lampac: String = "Встроенный источник, нужен адрес сервера", onLampac: () -> Unit = {}) {
    var all by rememberSaveable { mutableStateOf(begin) }
    var text by rememberSaveable { mutableStateOf("") }
    var ask by remember { mutableStateOf<Addon?>(null) }
    val link = text.contains("://") || text.contains("manifest.json")
    val list = (if (all) community else installed).filter { text.isBlank() || link || it.name.contains(text, true) || it.text.contains(text, true) }
    Page("Дополнения") {
        item(key = "field") {
            Field(text, "Найти или вставить ссылку", icon = if (link) D.drawable.ic_link else D.drawable.ic_search, keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)) { text = it }
        }
        if (link) item(key = "add") { BigButton("Открыть ссылку", Modifier.fillMaxWidth(), D.drawable.ic_add) { onOffer(text); text = "" } }
        item(key = "tabs") { Chips(listOf(false, true), { it == all }, { if (it) "От сообщества" else "Установленные" }, side = 0.dp) { all = it; onTab(it) } }
        if (!all && !link && text.isBlank()) item(key = "lampac") { Group { Line("Lampac NextGen", text = lampac, icon = D.drawable.ic_live_tv, onClick = onLampac) } }
        items(list, key = { it.url }) { a -> AddonCard(a, { onOffer(a.url) }, { onSetup(a) }) { ask = a } }
        item(key = "note") {
            Text(
                "Дополнение видит, что ты ищешь и открываешь, и твой IP. YoloStream не проверяет, что именно оно отдаёт.",
                Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    ask?.let { a ->
        Sheet("Удалить ${a.name}?", { ask = null }) {
            Text("Каталоги и видео из него пропадут. Библиотека останется.", Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("Отмена", Modifier.weight(1f), quiet = true) { ask = null }
                BigButton("Удалить", Modifier.weight(1f)) { onRemove(a); ask = null }
            }
        }
    }
}

@Composable
private fun AddonCard(a: Addon, onAdd: () -> Unit, onSetup: () -> Unit, onRemove: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Tile(Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Picture(a.logo, a.name.take(1), Modifier.size(56.dp).clip(LocalForm.current.shape(18)), ContentScale.Fit)
            Column(Modifier.weight(1f)) {
                Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(a.host, color = if (a.open) c.error else c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (a.setup) RoundButton(D.drawable.ic_tune, "Настроить ${a.name}", onClick = onSetup)
            when {
                !a.installed -> RoundButton(D.drawable.ic_add, "Установить ${a.name}", color = c.primaryContainer, onClick = onAdd)
                !a.locked -> RoundButton(D.drawable.ic_delete, "Удалить ${a.name}", onClick = onRemove)
            }
        }
        if (a.text.isNotEmpty()) Text(a.text, Modifier.padding(top = 10.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        AddonMarks(a, Modifier.padding(top = 10.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddonMarks(a: Addon, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    FlowRow(modifier, Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
        a.gives.forEach { Mark(gives[it] ?: it) }
        if (a.p2p) Mark("торренты", color = c.tertiaryContainer, ink = c.onTertiaryContainer)
        if (a.open) Mark("без шифрования", color = c.errorContainer, ink = c.onErrorContainer)
        if (a.adult) Mark("18+", color = c.errorContainer, ink = c.onErrorContainer)
    }
}

@Composable
fun ColumnScope.OfferBody(o: Engine.Offer, onInstall: (Addon) -> Unit, onSetup: (Addon) -> Unit, onClose: () -> Unit) {
    val a = o.addon
    val c = MaterialTheme.colorScheme
    when {
        o.error != null -> Text("Дополнение не ответило: ${o.error}", Modifier.padding(horizontal = 6.dp), color = c.error)
        a == null -> Text("Спрашиваю ${o.url.substringAfter("://").substringBefore('/')}…", Modifier.padding(horizontal = 6.dp), color = c.onSurfaceVariant)
        else -> {
            Tile(Modifier.fillMaxWidth(), c.surfaceContainerHigh) {
                Text(a.name, style = MaterialTheme.typography.titleLarge)
                Text("${a.host} · ${a.version}", color = if (a.open) c.error else c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (a.text.isNotEmpty()) Text(a.text, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 8, overflow = TextOverflow.Ellipsis)
                AddonMarks(a, Modifier.padding(top = 12.dp))
            }
            Text("Его владелец увидит твой IP и то, что ты открываешь.", Modifier.padding(horizontal = 6.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BigButton("Отмена", Modifier.weight(1f), quiet = true, onClick = onClose)
        if (a != null) {
            if (a.setupFirst) BigButton("Настроить", Modifier.weight(1f)) { onSetup(a) }
            else BigButton(if (a.installed) "Уже есть" else "Установить", Modifier.weight(1f), enabled = !a.installed) { onInstall(a) }
        }
    }
}

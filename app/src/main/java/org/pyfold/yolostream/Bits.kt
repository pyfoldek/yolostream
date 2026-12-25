package org.pyfold.yolostream

import org.pyfold.yolostream.design.Wall
import org.pyfold.yolostream.design.slab
import org.pyfold.yolostream.design.DockPaint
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

@Composable
fun Frame(content: @Composable BoxScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), content = content)
    }
}

enum class Tab(val title: String, val icon: Int) {
    HOME("Главная", D.drawable.ic_home),
    FIND("Поиск", D.drawable.ic_explore),
    MINE("Моё", D.drawable.ic_video_library),
    LOADS("Загрузки", D.drawable.ic_download),
}

/** The floating bar: the tab in use opens up to show its name. */
@Composable
fun Dock(tab: Tab, onTab: (Tab) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.navigationBarsPadding().padding(bottom = 10.dp).slab(CircleShape, DockPaint.back).padding(7.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        for (t in Tab.entries) {
            val on = t == tab
            val source = remember { MutableInteractionSource() }
            val back by animateColorAsState(if (on) DockPaint.chosen else DockPaint.rest, Motion.fade(), label = "back")
            val ink by animateColorAsState(DockPaint.ink(on), Motion.fade(), label = "ink")
            Row(
                Modifier.springy(source, 0.92f).slab(CircleShape, back)
                    .selectable(on, source, null, role = Role.Tab) { onTab(t) }
                    .semantics { contentDescription = t.title }
                    .height(58.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(t.icon, tint = ink, size = 27.dp)
                AnimatedVisibility(on, enter = expandHorizontally(Motion.move()) + fadeIn(), exit = shrinkHorizontally(Motion.move()) + fadeOut()) {
                    Text(t.title, Modifier.padding(start = 9.dp).clearAndSetSemantics {}, color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun edges(bottom: Dp = 100.dp): PaddingValues {
    val bars = WindowInsets.safeDrawing.asPaddingValues()
    return PaddingValues(0.dp, bars.calculateTopPadding() + 6.dp, 0.dp, bars.calculateBottomPadding() + bottom)
}

@Composable
fun Heading(title: String, back: (() -> Unit)? = null, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(bottom = 2.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        if (back != null) RoundButton(D.drawable.ic_arrow_back, "Назад", onClick = back)
        Text(
            title, Modifier.weight(1f).padding(start = if (back == null) 8.dp else 0.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

/** A list under a large title. */
@Composable
fun Page(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}, content: LazyListScope.() -> Unit) = Wall(title) {
    val e = edges()
    LazyColumn(
        Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(10.dp, e.calculateTopPadding(), 10.dp, e.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(LocalForm.current.space(10)),
    ) {
        item(key = "title", contentType = "title") { Heading(title, back, actions = actions) }
        content()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val top = LocalForm.current.corner(36)
    ModalBottomSheet(
        onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = top, topEnd = top),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) { SheetBody(title, content) }
}

@Composable
fun SheetBody(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 18.dp).imePadding().verticalScroll(rememberScrollState()),
        Arrangement.spacedBy(12.dp),
    ) {
        Text(title, Modifier.padding(start = 6.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        content()
    }
}

/** A picture, or the name where there is none. */
@Composable
fun Picture(url: String?, name: String?, modifier: Modifier = Modifier, fit: ContentScale = ContentScale.Crop) {
    var failed by remember(url) { mutableStateOf(url == null) }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
        if (failed) {
            if (name != null) Text(name, Modifier.padding(10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
        } else {
            coil3.compose.AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = fit, onError = { failed = true })
        }
    }
}

@Composable
fun Mark(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.secondaryContainer, ink: Color = MaterialTheme.colorScheme.onSecondaryContainer) {
    Text(text, modifier.slab(LocalForm.current.shape(11), color).padding(horizontal = 10.dp, vertical = 5.dp), color = ink, style = MaterialTheme.typography.labelMedium, maxLines = 1)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Poster(t: Title, modifier: Modifier = Modifier, names: Boolean = false, onLong: (() -> Unit)? = null, rank: Int = 0, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val c = MaterialTheme.colorScheme
    val label = t.label
    Column(
        modifier.springy(source).combinedClickable(source, null, role = Role.Button, onLongClick = onLong, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label + if (t.watched) ", просмотрено" else "" },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(t.ratio).clip(LocalForm.current.shape(22))) {
            Picture(t.poster, label, Modifier.fillMaxSize())
            if (rank > 0) {
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
                Text("$rank", Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 2.dp).clearAndSetSemantics {}, color = Color.White, style = MaterialTheme.typography.displaySmall.copy(fontSize = 54.sp, lineHeight = 58.sp, fontWeight = FontWeight.Black))
            }
            if (t.watched) {
                Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(26.dp).slab(CircleShape, c.primary), Alignment.Center) { Glyph(D.drawable.ic_check, tint = c.onPrimary, size = 18.dp) }
            } else if (t.fresh > 0) {
                Mark("+${t.fresh}", Modifier.align(Alignment.TopEnd).padding(7.dp), c.tertiary, c.onTertiary)
            }
            if (t.progress > 0.01f && !t.watched) Bar(t.progress, Modifier.align(Alignment.BottomCenter).padding(8.dp))
        }
        if (names) {
            Text(label, Modifier.padding(start = 6.dp, end = 4.dp, top = 6.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Bar(part: Float, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().height(6.dp).slab(CircleShape, Color.Black.copy(alpha = 0.55f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0.02f, 1f)).slab(CircleShape, c.primary))
    }
}

/** Chips in a row that runs off the edge. */
@Composable
fun <T> Chips(items: List<T>, chosen: (T) -> Boolean, name: (T) -> String, modifier: Modifier = Modifier, side: Dp = 10.dp, onChoose: (T) -> Unit) {
    LazyRow(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(items.size) { i -> Chip(name(items[i]), chosen(items[i])) { onChoose(items[i]) } }
    }
}

/** Nothing here yet, and what to do about it. */
@Composable
fun Empty(icon: Int, title: String, text: String, modifier: Modifier = Modifier, button: String? = null, onClick: () -> Unit = {}) {
    Tile(modifier.fillMaxWidth(), padding = PaddingValues(24.dp)) {
        Badge(icon, size = 64.dp)
        Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineSmall)
        Text(text, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        if (button != null) BigButton(button, Modifier.fillMaxWidth().padding(top = 18.dp), onClick = onClick)
    }
}

fun size(bytes: Long): String = when {
    bytes >= 1e9 -> "%.1f ГБ".format(bytes / 1e9)
    bytes >= 1e6 -> "%.0f МБ".format(bytes / 1e6)
    else -> "%.0f КБ".format(bytes / 1e3)
}

fun long(minutes: Int): String = if (minutes >= 60) "${minutes / 60} ч" + (if (minutes % 60 > 0) " ${minutes % 60} мин" else "") else "$minutes мин"

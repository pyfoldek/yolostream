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

/** What is on the phone, and what is on its way. */
@Composable
fun LoadsScreen(all: List<Load>, note: String, space: Long, wifi: Boolean, onWifi: (Boolean) -> Unit, onPlay: (Load) -> Unit, onPause: (Set<String>) -> Unit, onResume: (Set<String>) -> Unit, onRemove: (Set<String>) -> Unit) {
    val c = MaterialTheme.colorScheme
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<List<Load>>(emptyList()) }
    val films = remember(all) { all.groupBy { it.title }.values.sortedByDescending { l -> l.any { !it.done } } }
    Page("Загрузки") {
        item(key = "space") {
            val taken = all.sumOf { it.bytes }
            Tile(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Badge(D.drawable.ic_download, size = 56.dp)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                        Text(if (taken > 0) "Занято ${size(taken)}" else "Пока ничего нет", style = MaterialTheme.typography.titleLarge)
                        Text(note.ifEmpty { "Свободно ${size(space)}" }, color = if (note.isEmpty()) c.onSurfaceVariant else c.primary, style = MaterialTheme.typography.bodyMedium)
                        if (taken > 0) Bar(taken.toFloat() / (taken + space).coerceAtLeast(1))
                    }
                }
            }
        }
        item(key = "wifi") { Group { Toggle("Только по Wi-Fi", wifi, "Мобильный интернет не тратится", D.drawable.ic_wifi, onWifi) } }
        if (all.isEmpty()) item(key = "empty") { Empty(D.drawable.ic_cloud_download, "Возьми с собой", "Открой фильм или сериал и нажми «Скачать». Сезон можно забрать целиком, смотреть можно без интернета.") }
        items(films, key = { it.first().title }) { l ->
            val x = l.first()
            if (!x.series) Film(x, { if (x.done) onPlay(x) else if (x.state == Load.State.GOING || x.state == Load.State.WAIT) onPause(setOf(x.id)) else onResume(setOf(x.id)) }) { ask = l }
            else Series(l.sortedWith(compareBy({ it.season }, { it.episode })), open == x.title, { open = if (open == x.title) null else x.title }, onPlay, onPause, onResume) { ask = it }
        }
    }
    if (ask.isNotEmpty()) Sheet(if (ask.size == 1) "Удалить загрузку?" else "Удалить серии: ${ask.size}?", { ask = emptyList() }) {
        Text(ask.first().let { if (ask.size == 1 && it.series) "${it.label}, ${it.line}" else it.label } + ". Освободится ${size(ask.sumOf { it.bytes })}.", Modifier.padding(horizontal = 6.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("Оставить", Modifier.weight(1f), quiet = true) { ask = emptyList() }
            BigButton("Удалить", Modifier.weight(1f), D.drawable.ic_delete) { onRemove(ask.map { it.id }.toSet()); ask = emptyList() }
        }
    }
}

private fun word(x: Load): String = when (x.state) {
    Load.State.WAIT -> "В очереди"
    Load.State.GOING -> if (x.bytes == 0L) "Ищу источник" else "${(x.part * 100).toInt()}% · ${size(x.bytes)}"
    Load.State.PAUSED -> "На паузе · ${(x.part * 100).toInt()}%"
    Load.State.DONE -> size(x.bytes)
    Load.State.ERROR -> x.error ?: "Не получилось"
}

private fun icon(x: Load): Int = when (x.state) {
    Load.State.DONE -> D.drawable.ic_play_arrow
    Load.State.WAIT, Load.State.GOING -> D.drawable.ic_pause
    Load.State.PAUSED -> D.drawable.ic_download
    Load.State.ERROR -> D.drawable.ic_refresh
}

private fun verb(x: Load): String = when (x.state) {
    Load.State.DONE -> "Смотреть"
    Load.State.WAIT, Load.State.GOING -> "Пауза"
    else -> "Продолжить загрузку"
}

@Composable
private fun Film(x: Load, onClick: () -> Unit, onRemove: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Tile(Modifier.fillMaxWidth(), padding = PaddingValues(10.dp), onClick = onClick) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Picture(x.poster, null, Modifier.width(76.dp).aspectRatio(2f / 3f).clip(LocalForm.current.shape(20)))
            Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
                Text(x.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(word(x), color = if (x.state == Load.State.ERROR) c.error else c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                if (x.voice.isNotEmpty()) Text(x.voice, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!x.done) Bar(x.part)
            }
            RoundButton(D.drawable.ic_delete, "Удалить", onClick = onRemove)
            RoundButton(icon(x), verb(x), color = c.primaryContainer, onClick = onClick)
        }
    }
}

@Composable
private fun Series(l: List<Load>, open: Boolean, onOpen: () -> Unit, onPlay: (Load) -> Unit, onPause: (Set<String>) -> Unit, onResume: (Set<String>) -> Unit, onRemove: (List<Load>) -> Unit) {
    val c = MaterialTheme.colorScheme
    val x = l.first()
    val moving = l.filter { it.state == Load.State.GOING || it.state == Load.State.WAIT }
    val stuck = l.filter { it.state == Load.State.PAUSED || it.state == Load.State.ERROR }
    Tile(Modifier.fillMaxWidth().animateContentSize(Motion.move()), padding = PaddingValues(10.dp), onClick = onOpen) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Picture(x.poster, null, Modifier.width(76.dp).aspectRatio(2f / 3f).clip(LocalForm.current.shape(20)))
            Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
                Text(x.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("Готово ${l.count { it.done }} из ${l.size} · ${size(l.sumOf { it.bytes })}", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (l.any { !it.done }) Bar(l.sumOf { it.part.toDouble() }.toFloat() / l.size)
            }
            if (moving.isNotEmpty()) RoundButton(D.drawable.ic_pause, "Пауза") { onPause(moving.map { it.id }.toSet()) }
            else if (stuck.isNotEmpty()) RoundButton(D.drawable.ic_refresh, "Продолжить загрузку") { onResume(stuck.map { it.id }.toSet()) }
            Glyph(D.drawable.ic_expand_more, Modifier.rotate(if (open) 180f else 0f).padding(end = 4.dp), c.onSurfaceVariant)
        }
        if (open) Column(Modifier.padding(top = 10.dp), Arrangement.spacedBy(4.dp)) {
            l.forEach { e ->
                Row(Modifier.fillMaxWidth().slab(LocalForm.current.shape(20), c.surfaceContainerHigh).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                        Text(e.line, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(word(e), color = if (e.state == Load.State.ERROR) c.error else c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (e.state == Load.State.GOING) Bar(e.part)
                    }
                    RoundButton(D.drawable.ic_delete, "Удалить ${e.season}×${e.episode}", color = Color.Transparent) { onRemove(listOf(e)) }
                    RoundButton(icon(e), verb(e) + " ${e.season}×${e.episode}", color = c.primaryContainer) {
                        when (e.state) {
                            Load.State.DONE -> onPlay(e)
                            Load.State.WAIT, Load.State.GOING -> onPause(setOf(e.id))
                            else -> onResume(setOf(e.id))
                        }
                    }
                }
            }
            BigButton("Удалить всё", Modifier.fillMaxWidth().padding(top = 6.dp), D.drawable.ic_delete, quiet = true) { onRemove(l) }
        }
    }
}

/** What to take, in which quality and in whose voice. */
@Composable
fun ColumnScope.LoadBody(d: Details, episode: Episode?, choice: Choice, known: Set<String>, space: Long, onLampac: (() -> Unit)?, onTake: (List<Episode>, Source, Int) -> Unit) {
    val season = remember(d.episodes, episode) { if (episode == null) emptyList() else d.episodes.filter { it.season == episode.season && !it.soon }.sortedBy { it.number } }
    val rest = season.filter { it.id !in known }
    val after = rest.filter { it.number >= (episode?.number ?: 0) }
    var what by rememberSaveable { mutableIntStateOf(0) }
    var height by rememberSaveable { mutableIntStateOf(choice.quality) }
    if (episode != null) Chips(listOf(0, 1, 2).filter { it == 0 || it == 1 && after.size in 2 until rest.size || it == 2 && rest.size > 1 }, { it == what }, {
        when (it) {
            0 -> "Серия ${episode.season}×${episode.number}"
            1 -> "Отсюда до конца: ${after.size}"
            else -> "Весь сезон: ${rest.size}"
        }
    }, side = 0.dp) { what = it }
    Chips(listOf(480, 720, 1080, 2160), { it == height }, { if (it == 2160) "4K" else "до ${it}p" }, side = 0.dp) { height = it }
    Text("Свободно ${size(space)}. Выбери озвучку" + if (what > 0) ", остальные серии возьму в ней же" else "", Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    SourcesBody(d.sources.filter { it.kind == Kind.DIRECT && it.facts.height <= height }, d.waiting, choice.copy(quality = height), false, onLampac = onLampac) { s ->
        val list = when (what) {
            0 -> listOfNotNull(episode)
            // the chosen source belongs to this episode, so it goes first
            1 -> after
            else -> listOfNotNull(episode?.takeIf { it.id !in known }) + rest.filter { it.id != episode?.id }
        }
        onTake(list, s, if (s.later == null && s.facts.height > 0) s.facts.height else height)
    }
}

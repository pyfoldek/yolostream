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
import androidx.compose.ui.geometry.Offset
import org.pyfold.yolostream.design.*
import org.pyfold.yolostream.design.R as D

import androidx.media3.common.C
import kotlin.math.abs

/** What the player screen can ask for. */
interface Controls {
    fun toggle()
    fun seek(to: Long)
    fun speed(x: Float)
    fun next()
    fun again()
    fun switch(s: Source)
    fun sound(t: Track)
    fun inner(t: Track)
    fun outer(s: Sub)
    fun silence()
    fun shift(ms: Long)
    fun boost(db: Int)
    fun mark()
    fun together()
    fun invite(link: String)
    fun say(text: String)
    fun leave()
    fun sleep(minutes: Int)
    fun pip()
    fun close()
    fun volume(by: Float): Float
    fun light(by: Float): Float
}

fun times(x: Float): String = (if (x % 1f == 0f) x.toInt().toString() else x.toString().replace('.', ',')) + "×"

fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
fun PlayerScreen(f: Film, look: PlayerLook, choice: Choice, torrents: Boolean, c: Controls, small: Boolean = false, begin: Boolean = true, picture: @Composable (Modifier) -> Unit) {
    var shown by remember { mutableStateOf(begin) }
    var locked by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var fill by rememberSaveable { mutableIntStateOf(0) }
    var hint by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var fast by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf<Long?>(null) }
    val now by rememberUpdatedState(f)
    LaunchedEffect(shown, f.playing, sheet, drag) {
        if (shown && f.playing && sheet == null && drag == null) {
            delay(3500)
            shown = false
        }
    }
    LaunchedEffect(hint) {
        if (hint != null) {
            delay(700)
            hint = null
        }
    }
    BackHandler(!small) { if (locked) shown = true else c.close() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
        val screen = maxWidth / maxHeight
        val wide = f.aspect >= screen
        val part = when (fill) {
            1 -> if (wide) Modifier.requiredHeight(maxHeight).requiredWidth(maxHeight * f.aspect) else Modifier.requiredWidth(maxWidth).requiredHeight(maxWidth / f.aspect)
            2 -> Modifier.fillMaxSize()
            else -> if (wide) Modifier.fillMaxWidth().aspectRatio(f.aspect) else Modifier.fillMaxHeight().aspectRatio(f.aspect, true)
        }
        picture(part)
        f.picture?.let { Image(it.asImageBitmap(), null, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).fillMaxWidth(0.7f), contentScale = ContentScale.Fit) }
        val over = shown && !locked && !small
        // the panel takes the bottom, so the words move up and can still be read on a pause
        f.words?.takeIf { f.error == null }?.let { Words(it, look, if (over) Modifier.align(Alignment.TopCenter).padding(top = 74.dp) else Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp)) }
        if (small) return@BoxWithConstraints

        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        Box(
            Modifier.fillMaxSize()
                .pointerInput(look, locked) {
                    detectTapGestures(
                        onDoubleTap = { at ->
                            if (!locked) {
                                val third = at.x / width
                                when {
                                    third < 0.35f -> { c.seek(now.at - look.step * 1000L); hint = D.drawable.ic_replay to "−${look.step} с" }
                                    third > 0.65f -> { c.seek(now.at + look.step * 1000L); hint = D.drawable.ic_bolt to "+${look.step} с" }
                                    else -> c.toggle()
                                }
                            }
                        },
                        onPress = {
                            tryAwaitRelease()
                            if (fast) {
                                fast = false
                                c.speed(1f)
                            }
                        },
                        onLongPress = { if (!locked && look.gestures && now.playing) { fast = true; c.speed(look.holdSpeed) } },
                        onTap = { shown = !shown },
                    )
                }
                .pointerInput(look.gestures, locked) {
                    if (!look.gestures || locked) return@pointerInput
                    var way = 0
                    var left = false
                    var sum = Offset.Zero
                    var from = 0L
                    detectDragGestures(
                        onDragStart = { at ->
                            // the edges belong to the system
                            way = if (at.y < height * 0.08f || at.y > height * 0.94f) -1 else 0
                            left = at.x < width / 2
                            sum = Offset.Zero
                            from = now.at
                        },
                        onDragEnd = { drag?.let(c::seek); drag = null },
                        onDragCancel = { drag = null },
                    ) { change, by ->
                        change.consume()
                        sum += by
                        if (way == 0) way = if (abs(sum.x) > abs(sum.y)) 1 else 2
                        when (way) {
                            // the whole width is two minutes
                            1 -> if (now.long > 0) drag = (from + (sum.x / width * 120_000).toLong()).coerceIn(0, now.long)
                            2 -> hint = if (left) D.drawable.ic_brightness_6 to "${(c.light(-by.y / height * 1.4f) * 100).toInt()}%" else D.drawable.ic_volume_up to "${(c.volume(-by.y / height * 1.4f) * 100).toInt()}%"
                        }
                    }
                },
        )

        AnimatedVisibility(shown && !locked, Modifier.matchParentSize(), enter = fadeIn(Motion.fade()), exit = fadeOut(Motion.fade())) {
            Panel(f, look, fill, drag, c, { drag = it }, { fill = (fill + 1) % 3; hint = D.drawable.ic_aspect_ratio to listOf("Целиком", "Во весь экран", "Растянуть")[fill] }, { locked = true; shown = false }) { sheet = it }
        }
        AnimatedVisibility(shown && locked, Modifier.align(Alignment.CenterStart).safeDrawingPadding().padding(16.dp), enter = fadeIn(), exit = fadeOut()) {
            RoundButton(D.drawable.ic_lock_open, "Разблокировать") { locked = false }
        }
        if (f.waiting && f.error == null) Waiting(f) { sheet = "sources" }
        f.error?.let { Failure(it, f, c) { sheet = "sources" } }
        val said = drag?.let { D.drawable.ic_swipe to clock(it) + "  " + (if (it >= f.at) "+" else "−") + clock(abs(it - f.at)) } ?: if (fast) D.drawable.ic_speed to times(look.holdSpeed) else hint
        said?.let { (i, t) ->
            Row(Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 14.dp).clip(CircleShape).background(MaterialTheme.colorScheme.inverseSurface).padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Glyph(i, tint = MaterialTheme.colorScheme.inverseOnSurface)
                Text(t, color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.titleMedium)
            }
        }
        val left = f.long - f.at
        AnimatedVisibility(!shown && !locked && f.skip != null, Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(16.dp), enter = fadeIn(Motion.fade()) + slideInHorizontally(Motion.move()) { it / 2 }, exit = fadeOut(Motion.fade())) {
            BigButton("Пропустить", icon = D.drawable.ic_skip_next) { now.skip?.let(c::seek) }
        }
        if (!shown && !locked && f.next != null && f.long > 600_000 && left in 1..35_000) {
            BigButton("Дальше: ${f.next.season}×${f.next.number}", Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(16.dp), D.drawable.ic_skip_next, onClick = c::next)
        }
    }
    if (!small) Over(f, c)
    sheet?.let { s -> PlayerSheet(s, f, look, choice, torrents, c) { sheet = null } }
}

@Composable
private fun Words(text: String, look: PlayerLook, modifier: Modifier) {
    val size = look.subtitleSize.sp
    Text(
        text,
        modifier.padding(horizontal = 40.dp).then(if (look.subtitleBack) Modifier.clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 6.dp) else Modifier),
        color = Color.White, fontSize = size, lineHeight = size * 1.3f, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
        style = androidx.compose.ui.text.TextStyle(shadow = Shadow(Color.Black, Offset(0f, 2f), 8f)),
    )
}

@Composable
private fun BoxScope.Waiting(f: Film, onSources: () -> Unit) {
    var long by remember(f.source) { mutableStateOf(false) }
    LaunchedEffect(f.source) {
        delay(8_000)
        long = true
    }
    Column(Modifier.align(Alignment.Center), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        CircularProgressIndicator(Modifier.size(64.dp), MaterialTheme.colorScheme.primary, 7.dp, Color.White.copy(alpha = 0.15f), StrokeCap.Round)
        val t = f.torrent
        val text = listOfNotNull(f.stage.ifEmpty { null }, t?.let { "${it.peers} участников · ${size(it.speed.toLong())}/с" }).joinToString("\n")
        if (text.isNotEmpty()) Text(text, color = Color.White, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        if (long && f.sources.size > 1) BigButton("Другой источник", icon = D.drawable.ic_high_quality, quiet = true, onClick = onSources)
    }
}

@Composable
private fun BoxScope.Failure(text: String, f: Film, c: Controls, onSources: () -> Unit) {
    Tile(Modifier.align(Alignment.Center).widthIn(max = 460.dp).padding(16.dp), MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text("Видео не идёт", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.headlineSmall)
        Text(text, Modifier.padding(top = 4.dp, bottom = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("Ещё раз", Modifier.weight(1f), quiet = true, onClick = c::again)
            if (f.sources.size > 1) BigButton("Другой", Modifier.weight(1f), onClick = onSources) else BigButton("Закрыть", Modifier.weight(1f), onClick = c::close)
        }
    }
}

@Composable
private fun Panel(f: Film, look: PlayerLook, fill: Int, drag: Long?, c: Controls, onDrag: (Long?) -> Unit, onFill: () -> Unit, onLock: () -> Unit, onSheet: (String) -> Unit) {
    val glass = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f)
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.7f), 0.35f to Color.Black.copy(alpha = 0.2f), 0.6f to Color.Black.copy(alpha = 0.2f), 1f to Color.Black.copy(alpha = 0.8f))).safeDrawingPadding().padding(12.dp)) {
        Row(Modifier.align(Alignment.TopStart).fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            RoundButton(D.drawable.ic_arrow_back, "Назад", color = glass, onClick = c::close)
            Column(Modifier.weight(1f)) {
                Text(f.name, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (f.line.isNotEmpty()) Text(f.line, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            RoundButton(D.drawable.ic_block, if (f.marking) "Реклама кончилась" else "Здесь реклама", color = if (f.marking) colors.tertiaryContainer else glass, onClick = c::mark)
            RoundButton(D.drawable.ic_groups, "Смотреть вместе", color = if (f.party != null) colors.primaryContainer else glass) { onSheet("together") }
            RoundButton(D.drawable.ic_picture_in_picture_alt, "Картинка в картинке", color = glass, onClick = c::pip)
            RoundButton(D.drawable.ic_lock, "Заблокировать экран", color = glass, onClick = onLock)
        }
        if (!f.waiting && f.error == null) {
            Row(Modifier.align(Alignment.Center), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
                Big(D.drawable.ic_replay, "Назад на ${look.step} секунд", 64.dp, glass, colors.onSurface) { c.seek(f.at - look.step * 1000L) }
                val corner by animateDpAsState(if (f.playing) 30.dp else 44.dp, Motion.move(), label = "play")
                Big(if (f.playing) D.drawable.ic_pause else D.drawable.ic_play_arrow, if (f.playing) "Пауза" else "Играть", 88.dp, colors.primary, colors.onPrimary, RoundedCornerShape(corner), c::toggle)
                if (f.next != null) Big(D.drawable.ic_skip_next, "Следующая серия", 64.dp, glass, colors.onSurface, onClick = c::next)
                else Big(D.drawable.ic_replay, "Вперёд на ${look.step} секунд", 64.dp, glass, colors.onSurface, mirror = true) { c.seek(f.at + look.step * 1000L) }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
            if (f.skip != null || look.skip > 0 && f.series && f.at in 5_000..420_000) {
                Row(Modifier.align(Alignment.End).clip(LocalForm.current.shape(22)).background(colors.secondaryContainer).clickable(role = Role.Button) { c.seek(f.skip ?: (f.at + look.skip * 1000L)) }.padding(horizontal = 18.dp, vertical = 13.dp)) {
                    Text(if (f.skip != null) "Пропустить" else "Заставка +${look.skip} с", color = colors.onSecondaryContainer, style = MaterialTheme.typography.labelLarge)
                }
            }
            Track(f, drag, onDrag, c::seek)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text("${clock(drag ?: f.at)} / ${clock(f.long)}", Modifier.weight(1f).padding(start = 6.dp), color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                if (f.sleep != 0) Mark(if (f.sleep < 0) "до конца серии" else "${f.sleep} мин")
                if (f.speed != 1f) Mark(times(f.speed))
                RoundButton(D.drawable.ic_subtitles, "Субтитры", color = glass) { onSheet("subtitles") }
                RoundButton(D.drawable.ic_graphic_eq, "Звук", color = glass) { onSheet("sound") }
                RoundButton(D.drawable.ic_high_quality, "Источник", color = glass) { onSheet("sources") }
                RoundButton(D.drawable.ic_speed, "Скорость и сон", color = glass) { onSheet("speed") }
                RoundButton(D.drawable.ic_aspect_ratio, "Размер картинки", color = glass, onClick = onFill)
            }
        }
    }
}

@Composable
private fun Big(icon: Int, name: String, size: Dp, back: Color, ink: Color, shape: Shape = CircleShape, onClick: () -> Unit) = Big(icon, name, size, back, ink, shape, false, onClick)

@Composable
private fun Big(icon: Int, name: String, size: Dp, back: Color, ink: Color, shape: Shape = CircleShape, mirror: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(Modifier.springy(source, 0.88f).size(size).clip(shape).background(back).clickable(source, null, role = Role.Button, onClick = onClick).semantics { contentDescription = name }, Alignment.Center) {
        Glyph(icon, if (mirror) Modifier.scale(-1f, 1f) else Modifier, ink, size * 0.52f)
    }
}

/** The line of time: thick, and thicker under the finger. */
@Composable
private fun Track(f: Film, drag: Long?, onDrag: (Long?) -> Unit, onSeek: (Long) -> Unit) {
    val c = MaterialTheme.colorScheme
    val long by rememberUpdatedState(f.long)
    var width by remember { mutableIntStateOf(1) }
    val thick by animateDpAsState(if (drag != null) 18.dp else 10.dp, Motion.move(), label = "track")
    fun at(x: Float) = (x / width * long).toLong().coerceIn(0, long)
    Box(
        Modifier.fillMaxWidth().height(40.dp).onSizeChanged { width = it.width.coerceAtLeast(1) }
            .semantics {
                contentDescription = "Время"
                stateDescription = clock(f.at)
                progressBarRangeInfo = ProgressBarRangeInfo(f.at.toFloat(), 0f..f.long.toFloat().coerceAtLeast(1f))
                setProgress { onSeek(it.toLong()); true }
            }
            .pointerInput(Unit) { detectTapGestures { if (long > 0) onSeek(at(it.x)) } }
            .pointerInput(Unit) {
                var x = 0f
                detectHorizontalDragGestures(onDragStart = { x = it.x; onDrag(at(x)) }, onDragEnd = { if (long > 0) onSeek(at(x)); onDrag(null) }, onDragCancel = { onDrag(null) }) { change, by ->
                    change.consume()
                    x += by
                    onDrag(at(x))
                }
            },
        Alignment.CenterStart,
    ) {
        val whole = f.long.coerceAtLeast(1).toFloat()
        Box(Modifier.fillMaxWidth().height(thick).clip(CircleShape).background(Color.White.copy(alpha = 0.22f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth((f.loaded / whole).coerceIn(0f, 1f)).background(Color.White.copy(alpha = 0.25f)))
            Box(Modifier.fillMaxHeight().fillMaxWidth(((drag ?: f.at) / whole).coerceIn(0f, 1f)).clip(CircleShape).background(c.primary))
        }
    }
}

@Composable
private fun PlayerSheet(what: String, f: Film, look: PlayerLook, choice: Choice, torrents: Boolean, c: Controls, onClose: () -> Unit) {
    when (what) {
        "sources" -> Sheet("Источники", onClose) { SourcesBody(f.sources, 0, choice, torrents, f.source) { c.switch(it); onClose() } }
        "sound" -> Sheet("Звук", onClose) {
            if (f.sounds.isEmpty()) Text("Дорожек, которые телефон умеет играть, нет", Modifier.padding(6.dp))
            else Group { f.sounds.forEach { t -> Choose(t.name, null, t.on) { c.sound(t) } } }
            val voices = f.sources.filter { it.kind == Kind.DIRECT && it.text.isNotBlank() && it.text != f.source?.text }.distinctBy { it.text }.take(24)
            if (voices.isNotEmpty()) {
                Text("Другая озвучка, с этого же места", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleMedium)
                Group { voices.forEach { v -> Choose(v.text.lineSequence().first(), v.name, false) { c.switch(v); onClose() } } }
            }
            Text("Сделать громче", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleMedium)
            Chips(listOf(0, 6, 10, 15), { it == f.boost }, { if (it == 0) "Как есть" else "+$it дБ" }, side = 0.dp) { c.boost(it) }
        }
        "together" -> Sheet("Смотреть вместе", onClose) { TogetherBody(f, c, onClose) }
        "speed" -> Sheet("Скорость и сон", onClose) {
            Chips(listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f), { it == f.speed }, { times(it) }, side = 0.dp) { c.speed(it) }
            Text("Остановить через", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleMedium)
            Chips(listOf(0) + (if (f.series) listOf(-1) else emptyList()) + listOf(15, 30, 45, 60, 90), { it == f.sleep }, { if (it == 0) "Не надо" else if (it < 0) "До конца серии" else "$it мин" }, side = 0.dp) { c.sleep(it) }
        }
        else -> Sheet("Субтитры", onClose) {
            if (f.sub != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Сдвиг ${"%+.1f".format(f.delay / 1000f)} с", Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.titleMedium)
                    Chip("−0,5", false) { c.shift(-500) }
                    Chip("0", f.delay == 0L) { c.shift(0) }
                    Chip("+0,5", false) { c.shift(500) }
                }
            }
            Group {
                Choose("Выключить", null, f.sub == null && f.inner.none { it.on }, c::silence)
                f.inner.forEach { t -> Choose(t.name, "В файле", t.on && f.sub == null) { c.inner(t) } }
                // a language has dozens of them, and the first are as good as the rest
                f.outer.groupBy { it.lang }.values.flatMap { it.take(4).withIndex() }.take(60).forEach { (i, s) ->
                    Choose(Subs.name(s.lang) + if (i > 0) " ${i + 1}" else "", if (Subs.same(s.lang, look.subtitles)) "Твой язык" else null, f.sub == s.url) { c.outer(s) }
                }
            }
        }
    }
}

@Composable
private fun Choose(name: String, text: String?, on: Boolean, onClick: () -> Unit) {
    Line(name, Modifier.semantics { selected = on }, text, onClick = onClick, end = { if (on) Glyph(D.drawable.ic_check, tint = MaterialTheme.colorScheme.primary, size = 28.dp) })
}

/** What is said over the picture, and the end of advertising while it is awaited. */
@Composable
private fun Over(f: Film, c: Controls) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        val note = f.note ?: if (f.party?.waiting == true) "Ждём, пока у всех загрузится" else null
        note?.let { Text(it, Modifier.align(Alignment.TopCenter).padding(top = 64.dp).clip(CircleShape).background(colors.inverseSurface).padding(horizontal = 20.dp, vertical = 12.dp), color = colors.inverseOnSurface, style = MaterialTheme.typography.titleSmall) }
        if (f.marking) BigButton("Реклама кончилась", Modifier.align(Alignment.CenterEnd), D.drawable.ic_check, onClick = c::mark)
        Column(Modifier.align(Alignment.CenterStart), Arrangement.spacedBy(6.dp)) {
            f.party?.said?.forEach { Text(it, Modifier.widthIn(max = 280.dp).clip(LocalForm.current.shape(20)).background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 16.dp, vertical = 9.dp), color = Color.White, style = MaterialTheme.typography.titleMedium) }
        }
    }
}

@Composable
private fun ColumnScope.TogetherBody(f: Film, c: Controls, onClose: () -> Unit) {
    val p = f.party
    if (p == null) {
        Text(
            "Друг откроет ссылку, и фильм пойдёт у вас одновременно: пауза и перемотка общие. Ему нужен YoloStream, а твой сервер и токен он не получит, только ссылку на этот фильм.",
            Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
        )
        BigButton("Позвать друга", Modifier.fillMaxWidth(), D.drawable.ic_groups, onClick = c::together)
        return
    }
    Text("В комнате: ${p.people}", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.titleLarge)
    BigButton("Отправить ссылку", Modifier.fillMaxWidth(), D.drawable.ic_share) { c.invite(p.link) }
    Chips(listOf("😂", "😮", "😭", "❤️", "👍", "🔥"), { false }, { it }, side = 0.dp) { c.say(it); onClose() }
    var text by remember { mutableStateOf("") }
    Field(text, "Написать", icon = D.drawable.ic_edit) { text = it.take(120) }
    if (text.isNotBlank()) BigButton("Отправить", Modifier.fillMaxWidth()) { c.say(text.trim()); onClose() }
    BigButton(if (p.host) "Закрыть комнату" else "Выйти из комнаты", Modifier.fillMaxWidth(), quiet = true) { c.leave(); onClose() }
}

package org.pyfold.yolostream

import androidx.compose.runtime.Immutable
import com.stremio.core.types.addon.ResourceRequest
import com.stremio.core.types.resource.Stream

/** A film or a series wherever it is shown. */
@Immutable
data class Title(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val back: String? = null,
    val logo: String? = null,
    val text: String? = null,
    val year: String? = null,
    val minutes: Int = 0,
    val genres: List<String> = emptyList(),
    val rating: String? = null,
    /** Width by height of the poster. */
    val ratio: Float = 2f / 3f,
    val progress: Float = 0f,
    val watched: Boolean = false,
    val saved: Boolean = false,
    val videoId: String? = null,
    val fresh: Int = 0,
)

@Immutable
data class Shelf(val key: String, val name: String, val addon: String, val titles: List<Title>, val loading: Boolean = false, val request: ResourceRequest? = null)

@Immutable
data class Episode(
    val id: String,
    val name: String,
    val season: Int,
    val number: Int,
    val picture: String?,
    val text: String?,
    val date: String?,
    val soon: Boolean,
    val watched: Boolean,
    val progress: Float,
)

@Immutable
data class Details(
    val title: Title,
    val cast: List<String> = emptyList(),
    val directors: List<String> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val trailer: String? = null,
    val request: ResourceRequest? = null,
    /** The video the sources below are for. */
    val videoId: String? = null,
    val sources: List<Source> = emptyList(),
    val waiting: Int = 0,
    val asked: Int = 0,
)

enum class Kind { DIRECT, TORRENT, YOUTUBE, OUTSIDE }

@Immutable
data class Source(
    val name: String,
    val text: String,
    val addon: String,
    val kind: Kind,
    val url: String? = null,
    val hash: String? = null,
    val file: Int = -1,
    val trackers: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val group: String? = null,
    val facts: Facts = Facts(),
    val stream: Stream? = null,
    val request: ResourceRequest? = null,
    /** Subtitles that came with the source. */
    val subs: List<Sub> = emptyList(),
    /** Set when the link itself is still to be asked for. */
    val later: Later? = null,
    val skips: List<Skip> = emptyList(),
    /** The name of the download when the film is on the phone. */
    val local: String? = null,
)

/** A part of the film not worth watching, in milliseconds. */
@kotlinx.serialization.Serializable
data class Skip(val from: Long, val to: Long, val ad: Boolean)

@Immutable
data class Pill(val name: String, val on: Boolean, val request: ResourceRequest)

@Immutable
data class Discover(
    val types: List<Pill> = emptyList(),
    val catalogs: List<Pill> = emptyList(),
    val genres: List<Pill> = emptyList(),
    val titles: List<Title> = emptyList(),
    val loading: Boolean = false,
    val more: Boolean = false,
    val error: String? = null,
)

@Immutable
data class Library(val types: List<Pair<String?, Boolean>> = emptyList(), val titles: List<Title> = emptyList(), val more: Boolean = false)

@Immutable
data class Addon(
    val url: String,
    val id: String,
    val name: String,
    val text: String,
    val version: String,
    val logo: String?,
    val gives: List<String>,
    val types: List<String>,
    val prefixes: List<String>,
    val installed: Boolean,
    val locked: Boolean,
    val setup: Boolean,
    val setupFirst: Boolean,
    val p2p: Boolean,
    val adult: Boolean,
    val raw: com.stremio.core.types.addon.AddonDescriptor? = null,
) {
    val host: String get() = url.substringAfter("://").substringBefore('/').substringBefore(':')
    val open: Boolean get() = url.startsWith("http://")
}

fun typeName(type: String?): String = when (type) {
    null -> "Всё"
    "movie" -> "Фильмы"
    "series" -> "Сериалы"
    "channel" -> "Каналы"
    "tv" -> "ТВ"
    "anime" -> "Аниме"
    "other" -> "Другое"
    "all" -> "Все"
    else -> type.replaceFirstChar(Char::uppercase)
}

private val number = Regex("""\d+""")

/** "1h 52min", "112 min" and "112" are the same film. */
fun minutesOf(runtime: String?): Int {
    if (runtime == null) return 0
    val hours = Regex("""(\d+)\s*(h|ч)""").find(runtime)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val rest = if (hours > 0) runtime.substringAfter(if (runtime.contains('h')) 'h' else 'ч') else runtime
    return hours * 60 + (number.find(rest)?.value?.toIntOrNull() ?: 0)
}

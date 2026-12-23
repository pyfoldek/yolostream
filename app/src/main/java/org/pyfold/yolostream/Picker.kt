package org.pyfold.yolostream

import androidx.compose.runtime.Immutable

/** What the words of a source say about it. */
@Immutable
data class Facts(
    val height: Int = 0,
    val bytes: Long = 0,
    val seeds: Int = -1,
    val hdr: String? = null,
    val codec: String? = null,
    val sound: String? = null,
    val languages: Set<String> = emptySet(),
    /** Filmed in a cinema. */
    val camera: Boolean = false,
)

/** Reads the sources and takes the best, so that a film starts with one touch. */
object Picker {
    private val size = Regex("""(\d+(?:[.,]\d+)?)\s*(GB|GiB|ГБ|MB|MiB|МБ)(?![a-zа-я])""", RegexOption.IGNORE_CASE)
    private val seeds = Regex("""(?:👤|👥|🌱|seed(?:er)?s?:?)\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val camera = Regex("""(?<![a-z])(cam|camrip|hdcam|ts|telesync|hdts|telecine|экранка)(?![a-z])""")
    private val words = mapOf(
        "ru" to Regex("""🇷🇺|(?<![a-zа-я])(rus|russian|ru|рус\w*|дубляж|дублированный|lostfilm|hdrezka|кубик|newstudio)(?![a-zа-я])"""),
        "en" to Regex("""🇬🇧|🇺🇸|(?<![a-z])(eng|english)(?![a-z])"""),
        "uk" to Regex("""🇺🇦|(?<![a-zа-я])(ukr|ukrainian|укр\w*)(?![a-zа-я])"""),
        "de" to Regex("""🇩🇪|(?<![a-z])(ger|german|deutsch)(?![a-z])"""),
        "fr" to Regex("""🇫🇷|(?<![a-z])(french|vff|truefrench)(?![a-z])"""),
        "es" to Regex("""🇪🇸|🇲🇽|(?<![a-z])(spanish|latino|castellano)(?![a-z])"""),
    )
    val languages = linkedMapOf("" to "Любой", "ru" to "Русский", "en" to "Английский", "uk" to "Украинский", "de" to "Немецкий", "fr" to "Французский", "es" to "Испанский")

    fun read(text: String, exactBytes: Long = 0): Facts {
        val t = text.lowercase()
        fun has(word: String) = Regex("(?<![a-z0-9])$word(?![a-z0-9])").containsMatchIn(t)
        val height = when {
            has("2160p?") || has("4k") || has("uhd") -> 2160
            has("1440p?") || has("2k") -> 1440
            has("1080[pi]?") || has("fhd") -> 1080
            has("720p?") -> 720
            has("576p?") || has("480p?") || has("sd") || has("dvdrip") -> 480
            has("360p?") -> 360
            else -> 0
        }
        val bytes = if (exactBytes > 0) exactBytes else size.find(text)?.let { m ->
            val n = m.groupValues[1].replace(',', '.').toDouble()
            (n * if (m.groupValues[2][0].uppercaseChar() in "GГ") 1e9 else 1e6).toLong()
        } ?: 0
        return Facts(
            height, bytes,
            seeds.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: -1,
            when {
                has("dv") || has("dovi") || has("dolby[ .]?vision") -> "Dolby Vision"
                has("hdr10\\+") || t.contains("hdr10+") -> "HDR10+"
                has("hdr(10)?") -> "HDR"
                else -> null
            },
            when {
                has("av1") -> "AV1"
                has("hevc") || has("[hx][ .]?265") -> "HEVC"
                has("avc") || has("[hx][ .]?264") -> "H.264"
                else -> null
            },
            when {
                has("atmos") -> "Atmos"
                has("truehd") -> "TrueHD"
                has("dts(-?hd)?") -> "DTS"
                t.contains("7.1") -> "7.1"
                t.contains("5.1") -> "5.1"
                else -> null
            },
            words.filterValues { it.containsMatchIn(t) }.keys,
            camera.containsMatchIn(t),
        )
    }

    /** More is better. Null for what must not start by itself. */
    fun score(s: Source, c: Choice, torrents: Boolean, group: String? = null): Int? {
        if (s.kind == Kind.OUTSIDE || s.kind == Kind.YOUTUBE) return null
        if (s.kind == Kind.TORRENT && !torrents) return null
        val f = s.facts
        val gb = f.bytes / 1e9
        if (c.maxGb > 0 && gb > c.maxGb) return null
        var n = 0
        // nearest to the wanted quality, and rather a little lower than higher
        n += when {
            f.height == 0 -> 250
            f.height <= c.quality -> 600 * f.height / c.quality
            else -> 380 - (f.height - c.quality) / 10
        }
        if (c.language.isNotEmpty()) {
            // the voice is worth more than any quality
            if (c.language in f.languages) n += 1000 else if (f.languages.isNotEmpty()) n -= 600
        }
        if (group != null && s.group == group) n += 500
        if (s.kind == Kind.DIRECT) n += 160
        if (s.kind == Kind.TORRENT) n += when {
            f.seeds < 0 -> 0
            f.seeds == 0 -> -1500
            f.seeds < 5 -> -100
            else -> minOf(f.seeds, 100)
        }
        if (f.camera) n -= 1200
        if (f.hdr == "Dolby Vision") n -= 60
        return n
    }

    fun best(all: List<Source>, c: Choice, torrents: Boolean, group: String? = null): Source? =
        all.mapNotNull { s -> score(s, c, torrents, group)?.let { s to it } }.maxByOrNull { it.second }?.first

    /** So good that nothing better is worth waiting for. */
    fun perfect(s: Source, c: Choice, group: String?): Boolean =
        s.kind == Kind.DIRECT && !s.facts.camera && if (group != null) s.group == group else s.facts.height == c.quality && (c.language.isEmpty() || c.language in s.facts.languages)

    fun sorted(all: List<Source>, c: Choice, torrents: Boolean): List<Source> = all.sortedByDescending { score(it, c, torrents) ?: -10_000 }

    /** A film for the evening: of the wanted length and kind, better ones first by chance. */
    fun evening(all: List<Title>, type: String, minutes: Int, genre: String?, seen: Set<String>, random: kotlin.random.Random = kotlin.random.Random): List<Title> =
        all.asSequence().distinctBy { it.id }
            .filter { it.type == type && !it.watched && it.id !in seen }
            .filter { minutes == 0 || it.minutes in 1..minutes }
            .filter { genre == null || it.genres.any { g -> g.equals(genre, true) } }
            .map { it to random.nextDouble() * ((it.rating?.toDoubleOrNull() ?: 5.5) - 3).coerceAtLeast(0.5) }
            .sortedByDescending { it.second }.map { it.first }.toList()
}

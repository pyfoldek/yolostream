package org.pyfold.yolostream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable

data class Cue(val from: Long, val to: Long, val text: String)

@Serializable
data class Sub(val id: String = "", val url: String = "", val lang: String = "")

@Serializable
private data class SubAnswer(val subtitles: List<Sub> = emptyList())

/** Subtitles from the addons, read and drawn by the app itself. */
object Subs {
    private val time = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
    private val tags = Regex("""<[^>]*>|\{\\[^}]*\}""")

    private fun ms(g: List<String>, i: Int) =
        ((g[i].toLongOrNull() ?: 0) * 3600 + g[i + 1].toLong() * 60 + g[i + 2].toLong()) * 1000 + g[i + 3].padEnd(3, '0').toLong()

    fun parse(text: String): List<Cue> {
        val out = ArrayList<Cue>()
        for (block in text.replace("\r\n", "\n").replace('\r', '\n').split(Regex("\n[ \t]*\n"))) {
            val lines = block.lines()
            val at = lines.indexOfFirst { "-->" in it }
            if (at < 0) continue
            val m = time.find(lines[at]) ?: continue
            val words = lines.drop(at + 1).joinToString("\n") { it.replace(tags, "").trim() }.trim()
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
            if (words.isNotEmpty()) out += Cue(ms(m.groupValues, 1), ms(m.groupValues, 5), words)
        }
        return out.sortedBy { it.from }
    }

    fun at(cues: List<Cue>, now: Long): String? {
        var low = 0
        var high = cues.size - 1
        while (low <= high) {
            val mid = (low + high) / 2
            if (cues[mid].from <= now) low = mid + 1 else high = mid - 1
        }
        return (high downTo maxOf(0, high - 3)).filter { cues[it].to > now }.reversed().joinToString("\n") { cues[it].text }.ifEmpty { null }
    }

    /** Asks every addon that has subtitles for this video. */
    suspend fun find(net: Net, addons: List<Addon>, type: String, id: String): List<Sub> = coroutineScope {
        addons.filter { a -> "subtitles" in a.gives && (a.types.isEmpty() || type in a.types) && (a.prefixes.isEmpty() || a.prefixes.any(id::startsWith)) }
            .map { a ->
                async(Dispatchers.IO) {
                    val address = a.url.removeSuffix("/manifest.json") + "/subtitles/$type/" + java.net.URLEncoder.encode(id, "UTF-8") + ".json"
                    runCatching { json.decodeFromString<SubAnswer>(net.text(address)).subtitles }.getOrDefault(emptyList())
                }
            }.awaitAll().flatten().filter { it.url.isNotEmpty() }.distinctBy { it.url }
    }

    private val three = mapOf("ru" to "rus", "en" to "eng", "uk" to "ukr", "de" to "ger", "fr" to "fre", "es" to "spa", "deu" to "ger", "fra" to "fre")

    fun same(a: String, b: String): Boolean {
        fun norm(x: String) = x.lowercase().substringBefore('-').let { three[it] ?: it }
        return norm(a) == norm(b)
    }

    fun name(lang: String): String {
        val two = three.entries.firstOrNull { it.value == lang.lowercase() }?.key ?: lang
        return java.util.Locale.forLanguageTag(two).getDisplayLanguage(java.util.Locale.forLanguageTag("ru")).ifEmpty { lang }.replaceFirstChar(Char::uppercase)
    }
}

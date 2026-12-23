package org.pyfold.yolostream

import android.content.res.AssetManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.nio.ByteBuffer

/** Russian names of films, all of them in the app itself: nothing is asked for, and nothing waits. */
object Names {
    private class Table(val bytes: ByteBuffer, val count: Int, val starts: IntArray) {
        fun id(i: Int) = bytes.getInt(4 + i * SIZE)
        fun item(i: Int) = bytes.getInt(8 + i * SIZE)
        fun year(i: Int) = bytes.getShort(12 + i * SIZE).toInt()
        fun mark(i: Int) = bytes.get(14 + i * SIZE).toInt() and 255
        fun name(i: Int) = String(bytes.array(), starts[i], starts[i + 1] - starts[i])

        fun find(id: String): Int {
            val n = if (id.startsWith("tt")) id.drop(2).toIntOrNull() ?: return -1 else return -1
            var low = 0
            var high = count - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val x = id(mid)
                if (x == n) return mid
                if (x < n) low = mid + 1 else high = mid - 1
            }
            return -1
        }
    }

    private const val SIZE = 12
    @Volatile private var table: Table? = null

    /** Whether the screens show them. */
    var shown by mutableStateOf(true)

    fun load(assets: AssetManager) = load(assets.open("names.bin").use { it.readBytes() })

    fun load(raw: ByteArray) {
        val b = ByteBuffer.wrap(raw)
        val n = b.getInt(0)
        val starts = IntArray(n + 1)
        starts[0] = 4 + n * SIZE
        for (i in 0 until n) starts[i + 1] = starts[i] + (b.get(15 + i * SIZE).toInt() and 255)
        table = Table(b, n, starts)
    }

    fun of(id: String): String? = table?.let { t -> t.find(id).takeIf { it >= 0 }?.let(t::name) }

    private fun plain(s: String) = s.lowercase().replace('ё', 'е')

    /** Films by a part of the Russian name, the known ones first. */
    fun search(text: String, most: Int = 12): List<Title> {
        val t = table ?: return emptyList()
        val q = plain(text.trim())
        if (q.length < 2 || q.none { it in 'а'..'я' || it.isDigit() }) return emptyList()
        return (0 until t.count).mapNotNull { i ->
            val name = plain(t.name(i))
            val at = name.indexOf(q)
            if (at < 0 || at > 0 && name[at - 1].isLetterOrDigit()) return@mapNotNull null
            val known = t.mark(i) and 127
            i to known + if (name == q) 60 else if (at == 0) 15 else 0
        }.sortedByDescending { it.second }.take(most).map { (i, _) ->
            val id = "tt" + t.id(i).toString().padStart(7, '0')
            Title(id, if (t.mark(i) >= 128) "series" else "movie", t.name(i), poster(id), year = t.year(i).takeIf { it > 0 }?.toString())
        }
    }

    fun poster(id: String) = "https://images.metahub.space/poster/small/$id/img"
    fun back(id: String) = if (id.startsWith("tt")) "https://images.metahub.space/background/medium/$id/img" else null

    /** What the Russian Wikipedia says about a film, null when it has no such page. */
    fun about(net: Net, id: String): String? {
        val t = table ?: return null
        val q = t.find(id).takeIf { it >= 0 }?.let(t::item)?.takeIf { it > 0 } ?: return null
        fun ask(url: String): JsonObject = json.parseToJsonElement(net.text(url, "YoloStream/${BuildConfig.VERSION_NAME}")).jsonObject
        return try {
            val page = ask("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=Q$q&props=sitelinks&sitefilter=ruwiki&format=json&maxage=604800&smaxage=604800")
                .into("entities")?.into("Q$q")?.into("sitelinks")?.into("ruwiki")?.word("title") ?: return null
            val name = java.net.URLEncoder.encode(page.replace(' ', '_'), "UTF-8")
            // the marks of stress are for a dictionary
            ask("https://ru.wikipedia.org/api/rest_v1/page/summary/$name").word("extract")?.replace("\u0301", "")?.takeIf { it.length > 60 }
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun JsonObject.into(key: String) = this[key] as? JsonObject
    private fun JsonObject.word(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
}

/** The name for the screens; the core and the addons keep their own. */
val Title.label: String get() = (if (Names.shown) Names.of(id) else null) ?: name

package org.pyfold.yolostream

import com.stremio.core.types.addon.ResourcePath
import com.stremio.core.types.addon.ResourceRequest
import com.stremio.core.types.resource.Stream
import com.stremio.core.types.resource.StreamBehaviorHints
import com.stremio.core.types.resource.StreamDeepLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/** What Lampac has to know to find a film. */
data class Wanted(
    val type: String, val id: String, val video: String, val name: String, val year: Int = 0,
    val series: Boolean = false, val season: Int = 0, val episode: Int = 0,
    /** The Russian name, when it is known. */
    val ru: String? = null,
)

/** A link of Lampac that is asked for only when it is played: some of them live for minutes. */
data class Later(val url: String, val season: Int, val episode: Int, val series: Boolean)

/** Sources from a Lampac NextGen server of the user. */
class Lampac(private val net: Net, private val settings: () -> Settings) {
    private val gate = Mutex()
    private var last = 0L

    /** The server lets ten requests a second through, for everybody behind one address. */
    private suspend fun ask(url: HttpUrl): JsonElement {
        gate.withLock {
            val rest = last + 130 - System.currentTimeMillis()
            if (rest > 0) delay(rest)
            last = System.currentTimeMillis()
        }
        val text = runInterruptible(Dispatchers.IO) { net.text(url.toString()) }
        return runCatching { json.parseToJsonElement(text) }.getOrElse { throw IOException("Это не ответ Lampac") }
    }

    private fun server(): Server = settings().lampac.let { l -> l.url.toHttpUrlOrNull()?.let { Server(it, l.token) } } ?: throw IOException("Адрес Lampac не указан")

    /** How many sources the server knows, or an exception that says what is wrong. */
    suspend fun check(url: String, token: String): Int {
        val s = Server(url.toHttpUrlOrNull() ?: throw IOException("Адрес записан неверно"), token)
        // without an id the server only lists its sources and asks none of them
        val a = ask(s.at("lite/events") { addQueryParameter("title", "Interstellar").addQueryParameter("year", "2014").addQueryParameter("serial", "0") })
        refusal(a)?.let { throw IOException(it) }
        return (a as? JsonArray)?.size ?: throw IOException("Это не ответ Lampac")
    }

    /** Gives what is found as soon as it is found, together with the number of those still silent. */
    suspend fun search(w: Wanted, found: (List<Source>, Int) -> Unit) {
        val all = LinkedHashMap<String, List<Source>>()
        var waiting = 1
        var closed = false
        fun tell() = synchronized(all) { if (!closed) found(all.values.flatten(), waiting) }
        tell()
        try {
            withTimeoutOrNull(60_000) {
                val s = server()
                val ids = ids(s, w)
                fun HttpUrl.Builder.film() = apply { ids.forEach { (k, v) -> setQueryParameter(k, v) } }
                val permits = Semaphore(8)
                coroutineScope {
                    val known = HashSet<String>()
                    var asking = 0
                    var listing = 1
                    fun count(byAsking: Int, inList: Int = listing) = synchronized(all) {
                        asking += byAsking
                        listing = inList
                        waiting = asking + listing
                    }
                    fun take(items: List<JsonObject>) = items.forEach { item ->
                        val url = item.str("url")?.let(s::fix) ?: return@forEach
                        // "rch" needs the phone to fetch pages for the server, and this app does not do that
                        if (item.str("show") == "false" || item.str("rch") == "true" || !known.add(item.str("balanser") + item.str("name"))) return@forEach
                        val name = (item.str("name") ?: item.str("balanser") ?: "?").substringBefore(" - ").substringBefore(" ~ ").trim()
                        count(1)
                        launch {
                            val got = try {
                                permits.withPermit { withTimeoutOrNull(25_000) { follow(s, url.newBuilder().film().build(), w, name) } }
                            } catch (e: IOException) {
                                null
                            }
                            synchronized(all) { if (!got.isNullOrEmpty()) all[name] = all[name].orEmpty() + got }
                            count(-1)
                            tell()
                        }
                    }
                    val first = ask(s.at("lite/events") { film().addQueryParameter("life", "true") })
                    refusal(first)?.let { throw IOException(it) }
                    val key = (first as? JsonObject)?.str("memkey")
                    if (key == null) {
                        take(first.list())
                    } else {
                        var seen = 0
                        while (true) {
                            val a = ask(s.at("lifeevents") { film().addQueryParameter("memkey", key).addQueryParameter("seen", "$seen") }) as? JsonObject ?: break
                            val items = a["online"].list()
                            seen = items.size
                            take(items)
                            count(0, (a["pending"] as? JsonArray)?.size ?: 1)
                            tell()
                            // an answer without tasks: the server has forgotten the question
                            if (a.str("ready") == "true" || a.str("tasks") == "0") break
                            delay(400)
                        }
                    }
                    count(0, 0)
                    tell()
                }
            }
        } finally {
            synchronized(all) {
                waiting = 0
                tell()
                closed = true
            }
        }
    }

    /** The numbers of the film in other catalogues: many sources know nothing else. */
    private suspend fun ids(s: Server, w: Wanted): Map<String, String> {
        val serial = if (w.series) "1" else "0"
        val imdb = w.id.takeIf { it.startsWith("tt") }
        val out = linkedMapOf(
            "id" to w.id, "title" to (w.ru ?: w.name), "original_title" to w.name, "serial" to serial, "year" to "${w.year}", "source" to "tmdb",
        )
        if (imdb != null) {
            out["imdb_id"] = imdb
            // the catalogue has already been asked about this film, so the answer comes from the cache
            val meta = quiet { ask("https://v3-cinemeta.strem.io/meta/${w.type}/$imdb.json".toHttpUrlOrNull()!!).obj()?.get("meta").obj() }
            val tmdb = meta?.str("moviedb_id")
            if (meta != null && anime(meta)) {
                // the server asks its anime sources only when it is told so
                out["anime"] = "1"
                out["original_language"] = "ja"
            }
            if (tmdb != null) {
                out["id"] = tmdb
                out["tmdb_id"] = tmdb
            }
            val kp = quiet { ask(s.at("externalids") { addQueryParameter("id", out["id"]).addQueryParameter("imdb_id", imdb).addQueryParameter("serial", serial) }).obj()?.str("kinopoisk_id") }
            if (kp != null && kp != "0") out["kinopoisk_id"] = kp
        } else if (w.id.startsWith("tmdb:")) {
            out["id"] = w.id.removePrefix("tmdb:")
            out["tmdb_id"] = out["id"]!!
        } else if (listOf("kitsu:", "mal:", "anilist:", "anidb:").any(w.id::startsWith)) {
            out["anime"] = "1"
            out["original_language"] = "ja"
        }
        return out
    }

    private suspend fun <T> quiet(f: suspend () -> T?): T? = try {
        f()
    } catch (e: IOException) {
        null
    }

    /** From the first page of a source through seasons and namesakes to the links. */
    private suspend fun follow(s: Server, start: HttpUrl, w: Wanted, name: String): List<Source> {
        var url = start
        repeat(4) {
            val page = ask(s.ask(url)).obj() ?: return emptyList()
            when (val step = read(page, w)) {
                is Step.Go -> url = s.fix(step.url) ?: return emptyList()
                is Step.Links -> return step.links.map { source(s, it, w, name) }.distinct()
                Step.Nothing -> return emptyList()
            }
        }
        return emptyList()
    }

    private fun source(s: Server, l: Link, w: Wanted, name: String): Source {
        val group = "lampac|$name|${l.voice}"
        val facts = Picker.read("${l.quality} ${l.voice}").let { f ->
            if (f.languages.isEmpty()) f.copy(languages = setOf(voice(name, l.voice))) else f
        }
        val url = s.fix(l.url)?.toString() ?: l.url
        return Source(
            name, l.voice.ifEmpty { w.name }, "Lampac · $name", Kind.DIRECT, if (l.later) null else url, headers = l.headers, group = group, facts = facts,
            stream = blank, request = request(w.type, w.video),
            subs = l.subs, skips = l.skips, later = if (l.later) Later(url, w.season, w.episode, w.series) else null,
        )
    }

    /** The real link of a source, for the player. */
    suspend fun resolve(source: Source, lines: Int = settings().choice.quality): Source {
        val later = source.later ?: return source
        val s = server()
        val w = Wanted("", "", "", "", series = later.series, season = later.season, episode = later.episode)
        var url = later.url.toHttpUrlOrNull() ?: throw IOException("Источник не открылся")
        repeat(5) {
            val page = ask(s.ask(url)).obj() ?: throw IOException("Источник не открылся")
            refusal(page)?.let { throw IOException(it) }
            if (page.str("rch") == "true") throw IOException("Этот источник работает только в Lampa")
            val links = if (page["data"] == null) {
                links(page)
            } else when (val step = read(page, w)) {
                is Step.Go -> {
                    url = s.fix(step.url) ?: throw IOException("Источник не открылся")
                    return@repeat
                }
                // the other voices of this page are not what was asked for
                is Step.Links -> step.links.filter { !it.voiced }
                Step.Nothing -> emptyList()
            }
            fun Link.height() = Picker.read(quality).height
            val best = links.filter { it.height() <= lines }.maxByOrNull { it.height() } ?: links.minByOrNull { it.height() } ?: throw IOException("Серии в этой озвучке нет")
            if (!best.later) return source.copy(url = s.fix(best.url)?.toString() ?: best.url, headers = best.headers, subs = best.subs.ifEmpty { source.subs }, skips = best.skips.ifEmpty { source.skips })
            url = s.fix(best.url) ?: throw IOException("Источник не открылся")
        }
        throw IOException("Источник не открылся")
    }

    class Server(private val base: HttpUrl, private val token: String) {
        fun at(path: String, f: HttpUrl.Builder.() -> HttpUrl.Builder): HttpUrl = sign(base.newBuilder().addPathSegments(path).f().build())

        /** The page of a source, as data. */
        fun ask(url: HttpUrl): HttpUrl = sign(url.newBuilder().setQueryParameter("rjson", "true").build())

        /** The token is for this server only: a link may lead anywhere. */
        fun sign(url: HttpUrl): HttpUrl =
            if (token.isEmpty() || url.host != base.host || url.port != base.port || url.queryParameter("token") != null) url else url.newBuilder().addQueryParameter("token", token).build()

        /** Behind a proxy the server does not know that it is reached over https. */
        fun fix(link: String): HttpUrl? {
            val u = (if (link.startsWith("//")) "${base.scheme}:$link" else link).toHttpUrlOrNull() ?: return base.resolve(link)
            return if (base.isHttps && !u.isHttps && u.host == base.host) u.newBuilder().scheme("https").port(base.port).build() else u
        }
    }

    data class Link(
        val url: String, val voice: String = "", val quality: String = "", val later: Boolean = false,
        val headers: Map<String, String> = emptyMap(), val subs: List<Sub> = emptyList(), val voiced: Boolean = false,
        val skips: List<Skip> = emptyList(),
    )

    sealed interface Step {
        data class Go(val url: String) : Step
        data class Links(val links: List<Link>) : Step
        data object Nothing : Step
    }

    companion object {
        /** The core keeps the history by its own request, and has no need of the real link. */
        const val NOWHERE = "https://lampac.invalid"
        internal val blank: Stream by lazy {
            Stream.newBuilder().setUrl(Stream.Url.newBuilder().setUrl("$NOWHERE/film")).setName("Lampac")
                .setBehaviorHints(StreamBehaviorHints.newBuilder().setNotWebReady(true))
                .setDeepLinks(StreamDeepLinks.newBuilder().setPlayer("").setExternalPlayer(StreamDeepLinks.ExternalPlayerLink.getDefaultInstance())).build()
        }

        fun request(type: String, video: String): ResourceRequest = ResourceRequest.newBuilder().setBase("$NOWHERE/manifest.json")
            .setPath(ResourcePath.newBuilder().setResource("stream").setType(type).setId(video)).build()

        private fun JsonElement?.obj() = this as? JsonObject
        private fun JsonElement?.list(): List<JsonObject> = (this as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0

        private fun refusal(a: JsonElement): String? = a.obj()?.takeIf { it.str("accsdb") == "true" }
            ?.let { it.str("msg")?.replace(Regex("<[^>]*>"), " ")?.trim() ?: "Lampac не пускает: проверь токен" }

        /** An address as people have it: a bare host, or the link of the plugin with the token inside. */
        fun address(text: String): Pair<String, String>? {
            val t = text.trim()
            if (t.isEmpty()) return null
            val host = t.substringAfter("://").substringBefore('/')
            val near = Net.home(host.substringBefore(':')) || Regex("""[\d.]+(:\d+)?""").matches(host) || host.contains(':')
            val u = (if ("://" in t) t else (if (near) "http://" else "https://") + t).toHttpUrlOrNull() ?: return null
            val token = Regex("""/js/([^/]+)$""").find(u.encodedPath)?.let { u.pathSegments.last() } ?: u.queryParameter("token") ?: ""
            val path = u.encodedPath.replace(Regex("""/(online|lampainit|sisi|on)(\.js|/js/[^/]+|/js)?/?$"""), "").trimEnd('/')
            return u.newBuilder().encodedPath("$path/").query(null).fragment(null).build().toString().trimEnd('/') to token.removeSuffix(".js")
        }

        fun anime(meta: JsonObject): Boolean = meta.str("country").orEmpty().contains("Japan") &&
            (meta["genres"] ?: meta["genre"] as? JsonElement).let { it as? JsonArray }.orEmpty().any { (it as? JsonPrimitive)?.contentOrNull == "Animation" }

        private val ukrainian = Regex("ashdi|eneyida|uakino|kinoukr|uaflix|bamboo|animeon|mikai|uafilm|ua$", RegexOption.IGNORE_CASE)

        /** The sources of Lampac are Russian unless they say otherwise. */
        fun voice(source: String, voice: String): String = when {
            Regex("оригинал|original|субтитр", RegexOption.IGNORE_CASE).containsMatchIn(voice) -> "en"
            ukrainian.containsMatchIn(source.trim()) -> "uk"
            else -> "ru"
        }

        private fun plain(s: String) = s.lowercase().replace('ё', 'е').filter { it.isLetterOrDigit() }

        fun read(page: JsonObject, w: Wanted): Step {
            val data = page["data"].list()
            return when (page.str("type")) {
                "movie" -> if (w.series) Step.Nothing else Step.Links(data.flatMap(::links))
                "season" -> data.firstOrNull { it.int("id") == w.season }?.str("url")?.let(Step::Go) ?: Step.Nothing
                "similar" -> data.firstOrNull { x ->
                    val names = x.str("title").orEmpty().split('/', '|').map(::plain)
                    val year = x.int("year")
                    (plain(w.name) in names || w.ru != null && plain(w.ru) in names) && (year == 0 || w.year == 0 || kotlin.math.abs(year - w.year) <= 1)
                }?.str("url")?.let(Step::Go) ?: Step.Nothing
                "episode" -> {
                    val voices = page["voice"].list()
                    val now = voices.firstOrNull { it.str("active") == "true" }?.str("name").orEmpty()
                    val here = data.filter { it.int("e") == w.episode && (it.int("s") == 0 || it.int("s") == w.season) }
                        .flatMap(::links).map { l -> l.copy(voice = now.ifEmpty { l.voice }) }
                    // the episode is looked up in another voice only when that voice is chosen
                    val others = voices.filter { it.str("active") != "true" }.take(40)
                        .mapNotNull { v -> v.str("url")?.let { Link(it, v.str("name").orEmpty(), later = true, voiced = true) } }
                    if (here.isEmpty() && others.isEmpty()) Step.Nothing else Step.Links(here + others)
                }
                else -> Step.Nothing
            }
        }

        /** One film or episode: a link for each quality, or one that has to be asked for. */
        fun links(x: JsonObject): List<Link> {
            val url = x.str("url")?.substringBefore(" or ") ?: return emptyList()
            val quality = x.str("maxquality").orEmpty()
            val voice = (x.str("voice_name") ?: x.str("translate") ?: x.str("details") ?: "").replace(Regex("<[^>]*>"), " ").trim()
            if (x.str("method") == "call") return listOf(Link(url, voice, quality, later = true, skips = skips(x)))
            val headers = x["headers"].obj()?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()
            val subs = x["subtitles"].list().mapNotNull { s -> s.str("url")?.let { Sub(it, it, language(s.str("label").orEmpty())) } }
            val each = x["quality"].obj()?.mapNotNull { (q, v) -> (v as? JsonPrimitive)?.contentOrNull?.substringBefore(" or ")?.takeIf { it.isNotBlank() }?.let { q to it } }.orEmpty()
            return (if (each.isEmpty()) listOf(quality to url) else each).distinctBy { it.second }.map { (q, link) -> Link(link, voice, q, headers = headers, subs = subs, skips = skips(x)) }
        }

        private fun skips(x: JsonObject): List<Skip> = x["segments"].obj()?.flatMap { (what, list) ->
            list.list().map { Skip(it.int("start") * 1000L, it.int("end") * 1000L, what == "ad") }.filter { it.to > it.from }
        }.orEmpty()

        private fun language(label: String): String = Picker.read(label).languages.firstOrNull() ?: label.ifBlank { "?" }
    }
}

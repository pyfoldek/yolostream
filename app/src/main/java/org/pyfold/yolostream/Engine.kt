package org.pyfold.yolostream

import android.util.AtomicFile
import com.google.protobuf.Empty
import com.stremio.core.Core
import com.stremio.core.Field
import com.stremio.core.Storage
import com.stremio.core.models.AddonDetails
import com.stremio.core.models.AddonsWithFilters
import com.stremio.core.models.CatalogWithFilters
import com.stremio.core.models.CatalogsWithExtra
import com.stremio.core.models.ContinueWatchingPreview
import com.stremio.core.models.Ctx
import com.stremio.core.models.LibraryWithFilters
import com.stremio.core.models.LoadableAddonCatalog
import com.stremio.core.models.LoadableDescriptor
import com.stremio.core.models.LoadableMetaItem
import com.stremio.core.models.LoadablePage
import com.stremio.core.models.LoadableStreams
import com.stremio.core.models.MetaDetails
import com.stremio.core.models.Player
import com.stremio.core.runtime.RuntimeEvent
import com.stremio.core.runtime.msg.Action
import com.stremio.core.runtime.msg.ActionCatalogWithFilters
import com.stremio.core.runtime.msg.ActionCatalogsWithExtra
import com.stremio.core.runtime.msg.ActionCtx
import com.stremio.core.runtime.msg.ActionLibraryWithFilters
import com.stremio.core.runtime.msg.ActionLoad
import com.stremio.core.runtime.msg.ActionMetaDetails
import com.stremio.core.runtime.msg.ActionPlayer
import com.stremio.core.runtime.msg.Event
import com.stremio.core.runtime.msg.Range
import com.stremio.core.types.addon.AddonDescriptor
import com.stremio.core.types.addon.ExtraValue
import com.stremio.core.types.addon.ResourcePath
import com.stremio.core.types.addon.ResourceRequest
import com.stremio.core.types.api.AuthRequest
import com.stremio.core.types.library.LibraryItem
import com.stremio.core.types.resource.MetaItem
import com.stremio.core.types.resource.MetaItemPreview
import com.stremio.core.types.resource.PosterShape
import com.stremio.core.types.resource.Stream
import com.stremio.core.types.resource.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.EnumSet
import java.util.Locale

/** The buckets of the core, a file for each. */
class Files(private val dir: File) : Storage {
    init {
        dir.mkdirs()
    }

    private fun file(key: String) = AtomicFile(File(dir, key.filter { it.isLetterOrDigit() || it == '_' }))

    @Synchronized
    override fun get(key: String): Storage.Result<String?> = try {
        val f = file(key)
        Storage.Result.Ok(if (f.baseFile.exists()) f.readFully().decodeToString() else null)
    } catch (e: Exception) {
        Storage.Result.Err(e.message ?: "read")
    }

    @Synchronized
    override fun set(key: String, value: String?): Storage.Result<Unit> = try {
        if (value == null) file(key).delete() else file(key).save(value)
        Storage.Result.Ok(Unit)
    } catch (e: Exception) {
        Storage.Result.Err(e.message ?: "write")
    }
}

/** The core of Stremio as flows of simple things. */
class Engine(private val dir: File, private val net: Net, private val scope: CoroutineScope) {
    val home: StateFlow<List<Shelf>> field = MutableStateFlow(emptyList())
    val going: StateFlow<List<Title>> field = MutableStateFlow(emptyList())
    val found: StateFlow<List<Shelf>> field = MutableStateFlow(emptyList())
    val discover: StateFlow<Discover> field = MutableStateFlow(Discover())
    val library: StateFlow<Library> field = MutableStateFlow(Library())
    val details: StateFlow<Details?> field = MutableStateFlow(null)
    val addons: StateFlow<List<Addon>> field = MutableStateFlow(emptyList())
    val community: StateFlow<List<Addon>> field = MutableStateFlow(emptyList())
    val offered: StateFlow<Offer?> field = MutableStateFlow(null)
    /** The mail of the account, null without one. */
    val account: StateFlow<String?> field = MutableStateFlow(null)
    val message: StateFlow<String> field = MutableStateFlow("")
    private val resume = MutableStateFlow<Pair<String?, Long>?>(null)
    private val ready = MutableStateFlow(false)

    data class Offer(val url: String, val addon: Addon? = null, val error: String? = null)

    /** Sources that do not come from the core. */
    data class Extra(val title: String, val video: String, val sources: List<Source>, val waiting: Int)

    @Volatile private var extra: Extra? = null
    /** Whether sources from outside are to be expected at all. */
    @Volatile var outside: () -> Boolean = { false }

    fun add(x: Extra?) {
        extra = x
        touch(Field.MetaDetails)
    }

    private val dirty = EnumSet.noneOf(Field::class.java)
    private val bell = Channel<Unit>(Channel.CONFLATED)
    private val order = Dispatchers.Default.limitedParallelism(1)

    fun start(sync: Boolean) {
        scope.launch(Dispatchers.IO) {
            val error = Core.start(Files(dir), net, ::heard)
            if (error != null) {
                message.value = "Ядро не запустилось: ${error.message}"
                return@launch
            }
            ready.value = true
            touch(Field.Ctx, Field.ContinueWatchingPreview, Field.Discover)
            loadHome()
            loadLibrary(null, LibraryWithFilters.Sort.LastWatched)
            loadInstalled()
            if (sync) sync()
        }
        scope.launch(order) {
            for (ring in bell) {
                val now = synchronized(dirty) { EnumSet.copyOf(dirty).also { dirty.clear() } }
                for (f in now) runCatching { read(f) }.onFailure { android.util.Log.w("Engine", "$f: ${it.javaClass.simpleName}") }
                // many addons answer at once: one frame for all of them
                delay(24)
            }
        }
    }

    private fun touch(vararg fields: Field) {
        synchronized(dirty) { dirty.addAll(fields) }
        bell.trySend(Unit)
    }

    private fun heard(e: RuntimeEvent) {
        if (e.hasNewState()) return touch(*e.newState.fieldsList.toTypedArray())
        val c = e.coreEvent
        when (c.typeCase) {
            Event.TypeCase.USER_AUTHENTICATED -> say("Вход выполнен")
            Event.TypeCase.USER_LOGGED_OUT -> say("Выход выполнен")
            Event.TypeCase.ADDON_INSTALLED -> {
                say("Дополнение установлено")
                loadHome()
            }
            Event.TypeCase.ADDON_UNINSTALLED -> {
                say("Дополнение удалено")
                loadHome()
            }
            Event.TypeCase.ADDONS_PULLED_FROM_API -> loadHome()
            Event.TypeCase.ERROR -> when (c.error.source.typeCase) {
                Event.TypeCase.USER_AUTHENTICATED, Event.TypeCase.ADDON_INSTALLED, Event.TypeCase.ADDON_UNINSTALLED -> say(c.error.error)
                else -> Unit
            }
            else -> Unit
        }
    }

    fun say(text: String) {
        message.value = text
    }

    private fun send(field: Field?, build: Action.Builder.() -> Unit) {
        val action = Action.newBuilder().apply(build).build()
        scope.launch(order) {
            ready.first { it }
            Core.dispatch(action, field)
        }
    }

    private fun load(field: Field, build: ActionLoad.Builder.() -> Unit) = send(field) { setLoad(ActionLoad.newBuilder().apply(build)) }
    private fun ctx(build: ActionCtx.Builder.() -> Unit) = send(null) { setCtx(ActionCtx.newBuilder().apply(build)) }
    private val empty get() = Empty.getDefaultInstance()

    // what is asked of the core

    fun loadHome() {
        load(Field.Board) { setCatalogsWithExtra(CatalogsWithExtra.Selected.getDefaultInstance()) }
        range(Field.Board, 24)
    }

    private fun range(field: Field, end: Int) = send(field) {
        setCatalogsWithExtra(ActionCatalogsWithExtra.newBuilder().setLoadRange(Range.newBuilder().setStart(0).setEnd(end)))
    }

    fun search(text: String) {
        if (text.isBlank()) {
            found.value = emptyList()
            send(Field.Search) { setUnload(Action.ActionUnload.getDefaultInstance()) }
            return
        }
        load(Field.Search) { setSearch(CatalogsWithExtra.Selected.newBuilder().addExtra(ExtraValue.newBuilder().setName("search").setValue(text.trim()))) }
        range(Field.Search, 24)
    }

    fun browse(request: ResourceRequest) = load(Field.Discover) { setCatalogWithFilters(CatalogWithFilters.Selected.newBuilder().setRequest(request)) }
    fun browseMore() = send(Field.Discover) { setCatalogWithFilters(ActionCatalogWithFilters.newBuilder().setLoadNextPage(empty)) }

    fun loadLibrary(type: String?, sort: LibraryWithFilters.Sort) = load(Field.Library) {
        val r = LibraryWithFilters.LibraryRequest.newBuilder().setSort(sort).setPage(1)
        if (type != null) r.setType(type)
        setLibraryWithFilters(LibraryWithFilters.Selected.newBuilder().setRequest(r))
    }

    fun libraryMore() = send(Field.Library) { setLibraryWithFilters(ActionLibraryWithFilters.newBuilder().setLoadNextPage(empty)) }

    private fun path(resource: String, type: String, id: String) = ResourcePath.newBuilder().setResource(resource).setType(type).setId(id)

    fun open(title: Title, videoId: String? = null) {
        val old = details.value
        if (old?.title?.id != title.id) details.value = Details(title)
        load(Field.MetaDetails) {
            val s = MetaDetails.Selected.newBuilder().setMetaPath(path("meta", title.type, title.id)).setGuessStreamPath(videoId == null)
            if (videoId != null) s.setStreamPath(path("stream", title.type, videoId))
            setMetaDetails(s)
        }
    }

    fun close() {
        details.value = null
        send(Field.MetaDetails) { setUnload(Action.ActionUnload.getDefaultInstance()) }
    }

    fun markEpisode(id: String, watched: Boolean) {
        val v = videos[id] ?: return
        send(Field.MetaDetails) { setMetaDetails(ActionMetaDetails.newBuilder().setMarkVideoAsWatched(ActionMetaDetails.VideoState.newBuilder().setVideo(v).setIsWatched(watched))) }
    }

    fun markSeason(season: Int, watched: Boolean) = send(Field.MetaDetails) {
        setMetaDetails(ActionMetaDetails.newBuilder().setMarkSeasonAsWatched(ActionMetaDetails.MarkSeasonAsWatchedArgs.newBuilder().setSeason(season).setWatched(watched)))
    }

    fun markWatched(watched: Boolean) = send(Field.MetaDetails) { setMetaDetails(ActionMetaDetails.newBuilder().setMarkAsWatched(watched)) }

    fun save(title: Title, on: Boolean) = if (on) {
        ctx {
            val m = MetaItemPreview.newBuilder().setId(title.id).setType(title.type).setName(title.name)
                .setPosterShape(if (title.ratio > 1.1f) PosterShape.Landscape else if (title.ratio > 0.9f) PosterShape.Square else PosterShape.Poster)
                .setBehaviorHints(com.stremio.core.types.resource.MetaItemBehaviorHints.newBuilder().setHasScheduledVideos(false))
                .setDeepLinks(com.stremio.core.types.resource.MetaItemDeepLinks.getDefaultInstance())
                .setInLibrary(false).setWatched(false).setInCinema(false)
            title.poster?.let(m::setPoster)
            title.back?.let(m::setBackground)
            setAddToLibrary(m)
        }
    } else {
        ctx { setRemoveFromLibrary(title.id) }
    }

    /** Takes a title out of "continue" and leaves it in the library. */
    fun rewind(id: String) = ctx { setRewindLibraryItem(id) }

    fun loadInstalled() = load(Field.Addons) {
        // an empty base means the installed ones
        setAddonsWithFilters(AddonsWithFilters.Selected.newBuilder().setRequest(ResourceRequest.newBuilder().setBase("").setPath(path("", "", ""))))
    }

    fun loadCommunity() = load(Field.Addons) {
        setAddonsWithFilters(
            AddonsWithFilters.Selected.newBuilder().setRequest(
                ResourceRequest.newBuilder().setBase("https://v3-cinemeta.strem.io/manifest.json").setPath(path("addon_catalog", "all", "community")),
            ),
        )
    }

    fun offer(url: String) {
        val clean = address(url)
        offered.value = Offer(clean)
        load(Field.AddonDetails) { setAddonDetails(AddonDetails.Selected.newBuilder().setTransportUrl(clean)) }
    }

    fun refuse() {
        offered.value = null
        send(Field.AddonDetails) { setUnload(Action.ActionUnload.getDefaultInstance()) }
    }

    fun install(a: Addon) {
        val raw = a.raw ?: return
        ctx { setInstallAddon(raw) }
        refuse()
    }

    fun uninstall(a: Addon) {
        val raw = a.raw ?: return
        ctx { setUninstallAddon(raw) }
    }

    fun login(mail: String, password: String) = ctx {
        setAuthenticate(AuthRequest.newBuilder().setLogin(AuthRequest.Login.newBuilder().setEmail(mail.trim()).setPassword(password).setFacebook(false)))
    }

    fun logout() = ctx { setLogout(empty) }

    fun sync() {
        scope.launch(order) {
            ready.first { it }
            val c = Ctx.parseFrom(Core.state(Field.Ctx))
            if (c.profile.hasAuth()) {
                ctx { setPullAddonsFromApi(empty) }
                ctx { setSyncLibraryWithApi(empty) }
            }
            ctx { setPullNotifications(empty) }
        }
    }

    // watching

    /** Tells the core what is watched. Gives the place to go on from, in milliseconds. */
    suspend fun watch(source: Source, details: Details): Long {
        val stream = source.stream ?: return 0
        val video = details.videoId
        resume.value = null
        load(Field.Player) {
            val s = Player.Selected.newBuilder().setStream(stream)
            source.request?.let(s::setStreamRequest)
            details.request?.let(s::setMetaRequest)
            setPlayer(s)
        }
        val at = withTimeoutOrNull(1500) { resume.first { it != null && it.first == (video ?: it.first) } }
        return at?.second ?: 0
    }

    private fun item(at: Long, long: Long) = ActionPlayer.PlayerItemState.newBuilder().setTime(at.coerceAtLeast(0)).setDuration(long.coerceAtLeast(0)).setDevice("YoloStream")
    private fun player(build: ActionPlayer.Builder.() -> Unit) = send(Field.Player) { setPlayer(ActionPlayer.newBuilder().apply(build)) }
    fun time(at: Long, long: Long) = player { setTimeChanged(item(at, long)) }
    fun seek(at: Long, long: Long) = player { setSeekAction(item(at, long)) }
    fun paused(on: Boolean) = player { setPausedChanged(on) }
    fun ended() = player { setEnded(empty) }
    fun leave() = send(Field.Player) { setUnload(Action.ActionUnload.getDefaultInstance()) }

    // what the core answers

    @Volatile private var videos: Map<String, Video> = emptyMap()

    private fun read(field: Field) {
        when (field) {
            Field.Ctx -> account.value = Ctx.parseFrom(Core.state(field)).profile.let { if (it.hasAuth()) it.auth.user.email else null }
            Field.Board -> home.value = CatalogsWithExtra.parseFrom(Core.state(field)).shelves()
            Field.Search -> found.value = CatalogsWithExtra.parseFrom(Core.state(field)).shelves()
            Field.ContinueWatchingPreview -> going.value = ContinueWatchingPreview.parseFrom(Core.state(field)).libraryItemsList.map { it.title() }
            Field.Discover -> discover.value = CatalogWithFilters.parseFrom(Core.state(field)).view()
            Field.Library -> library.value = LibraryWithFilters.parseFrom(Core.state(field)).let { l ->
                Library(l.selectable.typesList.map { (if (it.hasType()) it.type else null) to it.selected }, l.catalogList.map { it.title() }, l.selectable.hasNextPage())
            }
            Field.MetaDetails -> MetaDetails.parseFrom(Core.state(field)).let(::show)
            Field.Addons -> AddonsWithFilters.parseFrom(Core.state(field)).let { a ->
                val c = a.catalog
                if (!a.hasCatalog() || c.contentCase != LoadableAddonCatalog.ContentCase.READY) return
                val list = c.ready.itemsList.map { it.addon() }
                if (a.selected.request.base.isEmpty()) addons.value = list else community.value = list
            }
            Field.AddonDetails -> AddonDetails.parseFrom(Core.state(field)).let { a ->
                val o = offered.value ?: return
                if (!a.hasSelected() || a.selected.transportUrl != o.url) return
                val r = a.remoteAddon
                offered.value = when {
                    r.contentCase == LoadableDescriptor.ContentCase.READY -> o.copy(addon = r.ready.addon(), error = null)
                    a.hasLocalAddon() -> o.copy(addon = a.localAddon.addon(), error = null)
                    r.contentCase == LoadableDescriptor.ContentCase.ERROR -> o.copy(error = r.error.message)
                    else -> o
                }
            }
            Field.Player -> Player.parseFrom(Core.state(field)).let { p ->
                if (p.hasLibraryItem()) resume.value = p.libraryItem.state.let { (if (it.hasVideoId()) it.videoId else null) to it.timeOffset }
            }
            else -> Unit
        }
    }

    private fun show(m: MetaDetails) {
        val old = details.value ?: return
        if (!m.hasSelected() || m.selected.metaPath.id != old.title.id) return
        val video = if (m.selected.hasStreamPath()) m.selected.streamPath.id else null
        val base = if (m.metaItem.contentCase == LoadableMetaItem.ContentCase.READY) {
            val i = m.metaItem.ready
            videos = i.videosList.associateBy { it.id }
            i.details().copy(request = m.metaItem.request)
        } else {
            old
        }
        val at = video ?: base.videoId
        val more = extra?.takeIf { it.title == old.title.id && it.video == at }
        val hoped = outside() && base.copy(videoId = at).wanted() != null
        details.value = base.copy(
            videoId = at,
            sources = more?.sources.orEmpty() + m.streamsList.filter { it.contentCase == LoadableStreams.ContentCase.READY }.flatMap { s -> s.ready.streamsList.map { it.source(s.title, s.request) } },
            waiting = m.streamsList.count { it.contentCase == LoadableStreams.ContentCase.LOADING } + if (hoped) more?.waiting ?: 1 else 0,
            asked = m.streamsCount + if (hoped) 1 else 0,
        )
    }

    private fun CatalogsWithExtra.shelves(): List<Shelf> = catalogsList.mapNotNull { c ->
        val p = c.pagesList.firstOrNull() ?: return@mapNotNull null
        val titles = if (p.contentCase == LoadablePage.ContentCase.READY) p.ready.metaItemsList.map { it.title() } else emptyList()
        val loading = p.contentCase == LoadablePage.ContentCase.LOADING || p.contentCase == LoadablePage.ContentCase.CONTENT_NOT_SET
        if (titles.isEmpty() && !loading) return@mapNotNull null
        val name = (if (p.hasCatalogName()) p.catalogName else p.title).let { names[it] ?: it }
        Shelf("${p.addonId}|${p.catalogType}|${p.catalogId}", "$name · ${typeName(p.catalogType).lowercase()}", p.addonId, titles, loading, p.request)
    }.distinctBy { it.key }

    private fun CatalogWithFilters.view(): Discover {
        val pages = catalog.pagesList
        return Discover(
            selectable.typesList.map { Pill(typeName(it.type), it.selected, it.request) },
            selectable.catalogsList.map { Pill(names[it.name] ?: it.name, it.selected, it.request) },
            selectable.extraList.firstOrNull { it.name == "genre" }?.optionsList.orEmpty().map { Pill(if (it.hasValue()) genreName(it.value) else "Любой жанр", it.selected, it.request) },
            pages.filter { it.contentCase == LoadablePage.ContentCase.READY }.flatMap { it.ready.metaItemsList }.map { it.title() }.distinctBy { it.id },
            pages.any { it.contentCase == LoadablePage.ContentCase.LOADING },
            selectable.hasNextPage(),
            pages.firstOrNull { it.contentCase == LoadablePage.ContentCase.ERROR }?.error?.message,
        )
    }

    companion object {
        private val names = mapOf("Popular" to "Популярное", "New" to "Новинки", "Featured" to "Избранное", "Last videos" to "Последние серии", "Calendar videos" to "Скоро")
        private val date = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.forLanguageTag("ru")).withZone(ZoneId.systemDefault())

        /** The address of a manifest out of whatever was pasted or opened. */
        fun address(text: String): String {
            val rest = text.trim().substringAfter("://")
            val scheme = text.trim().substringBefore("://", "stremio")
            // a machine at home rarely has a certificate
            val safe = if (scheme != "stremio") scheme else if (Net.home(rest.substringBefore('/').substringBefore(':'))) "http" else "https"
            val path = if (rest.substringBefore('?').endsWith("/manifest.json")) rest else rest.trimEnd('/') + "/manifest.json"
            return "$safe://$path"
        }

        fun ratio(s: PosterShape) = when (s) {
            PosterShape.Landscape -> 16f / 9f
            PosterShape.Square -> 1f
            else -> 2f / 3f
        }

        fun MetaItemPreview.title() = Title(
            id, type, name, poster.orNull(), background.orNull(), logo.orNull(), description.orNull(), releaseInfo.orNull(), minutesOf(runtime.orNull()),
            linksList.filter { it.category.equals("genres", true) || it.category.equals("genre", true) }.map { it.name },
            linksList.firstOrNull { it.category == "imdb" }?.name, ratio(posterShape), 0f, watched, inLibrary,
        )

        fun LibraryItem.title() = Title(
            id, type, name, poster.orNull(), ratio = ratio(posterShape), progress = (progress / 100).toFloat().coerceIn(0f, 1f), watched = watched, saved = true,
            videoId = if (state.hasVideoId()) state.videoId else null, fresh = notifications.toInt(),
        )

        fun MetaItem.details(): Details {
            val links = linksList.groupBy({ it.category.lowercase() }, { it.name })
            val t = Title(
                id, type, name, poster.orNull(), background.orNull(), logo.orNull(), description.orNull(), releaseInfo.orNull(), minutesOf(runtime.orNull()),
                links["genres"] ?: links["genre"] ?: emptyList(), links["imdb"]?.firstOrNull(), ratio(posterShape),
                if (hasProgress()) (progress / 100).toFloat() else 0f, watched, inLibrary,
            )
            return Details(
                t, links["cast"].orEmpty(), links["directors"].orEmpty(),
                videosList.map {
                    Episode(
                        it.id, it.title, if (it.hasSeriesInfo()) it.seriesInfo.season.toInt() else 0, if (it.hasSeriesInfo()) it.seriesInfo.episode.toInt() else 0,
                        it.thumbnail.orNull(), it.overview.orNull(), if (it.hasReleased()) date.format(Instant.ofEpochSecond(it.released.seconds)) else null,
                        it.upcoming, it.watched, if (it.hasProgress()) (it.progress / 100).toFloat() else 0f,
                    )
                },
                trailerStreamsList.firstOrNull { it.hasYouTube() }?.youTube?.ytId,
            )
        }

        fun Stream.source(addon: String, request: ResourceRequest): Source {
            val label = name.orNull() ?: addon
            val about = description.orNull().orEmpty()
            val hints = behaviorHints
            val kind = when (sourceCase) {
                Stream.SourceCase.URL -> if (url.url.startsWith("magnet:")) Kind.OUTSIDE else Kind.DIRECT
                Stream.SourceCase.TRAMVAI -> Kind.TORRENT
                Stream.SourceCase.YOU_TUBE -> Kind.YOUTUBE
                else -> Kind.OUTSIDE
            }
            return Source(
                label, about, addon, kind,
                when (sourceCase) {
                    Stream.SourceCase.URL -> url.url
                    Stream.SourceCase.YOU_TUBE -> "https://www.youtube.com/watch?v=" + youTube.ytId
                    Stream.SourceCase.EXTERNAL -> external.externalUrl.orNull()
                    Stream.SourceCase.PLAYER_FRAME -> playerFrame.playerFrameUrl
                    else -> null
                },
                if (hasTramvai()) tramvai.infoHash else null, if (hasTramvai() && tramvai.hasFileIdx()) tramvai.fileIdx else -1,
                if (hasTramvai()) tramvai.announceList else emptyList(),
                if (hints.hasProxyHeaders()) hints.proxyHeaders.requestMap else emptyMap(),
                hints.bingeGroup.orNull(),
                Picker.read("$label\n$about\n${hints.filename}", if (hints.hasVideoSize()) hints.videoSize else 0), this, request,
            )
        }

        fun AddonDescriptor.addon() = Addon(
            transportUrl, manifest.id, manifest.name, manifest.description.orNull().orEmpty(), manifest.version, manifest.logo.orNull(),
            manifest.resourcesList.map { it.name }.distinct(), manifest.typesList, manifest.idPrefixesList, installed, flags.protected,
            manifest.behaviorHints.configurable, manifest.behaviorHints.configurationRequired, manifest.behaviorHints.p2P, manifest.behaviorHints.adult, this,
        )

        private fun String?.orNull() = if (isNullOrBlank()) null else this
    }
}

private val genres = mapOf(
    "Action" to "Боевик", "Adventure" to "Приключения", "Animation" to "Мультфильм", "Biography" to "Биография", "Comedy" to "Комедия", "Crime" to "Криминал",
    "Documentary" to "Документальное", "Drama" to "Драма", "Family" to "Семейное", "Fantasy" to "Фэнтези", "History" to "История", "Horror" to "Ужасы",
    "Mystery" to "Детектив", "Romance" to "Мелодрама", "Sci-Fi" to "Фантастика", "Sport" to "Спорт", "Thriller" to "Триллер", "War" to "Война", "Western" to "Вестерн",
    "Reality-TV" to "Реалити", "Talk-Show" to "Ток-шоу", "Game-Show" to "Игра", "Music" to "Музыка",
)

fun genreName(g: String) = genres[g] ?: g

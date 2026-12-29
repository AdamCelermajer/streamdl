package dev.streamdl.app.core

import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.bridge.AddonOffer
import dev.streamdl.app.bridge.AddonOfferState
import dev.streamdl.app.bridge.AppLink
import dev.streamdl.app.bridge.BrowserLogin
import dev.streamdl.app.bridge.CalendarEpisode
import dev.streamdl.app.bridge.CatalogPage
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.DiscoverCatalog
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.DownloadBadge
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.HomeRow
import dev.streamdl.app.bridge.IptvLogin
import dev.streamdl.app.bridge.IptvState
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaLink
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.OfflineEpisode
import dev.streamdl.app.bridge.OfflineLibrary
import dev.streamdl.app.bridge.OfflineMovie
import dev.streamdl.app.bridge.OfflineSeason
import dev.streamdl.app.bridge.OfflineShow
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.bridge.Playing
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.bridge.Profile
import dev.streamdl.app.bridge.ProfileDraft
import dev.streamdl.app.bridge.ProgressReport
import dev.streamdl.app.bridge.StorageStats
import dev.streamdl.app.bridge.StreamGroup
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.bridge.TitleState
import dev.streamdl.app.bridge.TorrentOptions
import dev.streamdl.app.bridge.TorrentStatus
import dev.streamdl.app.bridge.Transfer
import dev.streamdl.app.bridge.User
import dev.streamdl.app.bridge.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory stand-in for the Rust core (built with `-PskipRust`): a small catalog of open
 * movies, a sample series, streams that load addon by addon, downloads that progress on a timer
 * and land in the offline library. Nothing touches the network or the disk; files "downloaded"
 * here do not exist (the sample direct stream URL is a real, freely licensed video).
 */
class FakeCore(private val sample: SampleFilms? = null) : StreamCore {

    override val isFake: Boolean = true

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<CoreEvent> = flow

    private val lock = Any()
    private var currentUser: User? = null
    private var torrents: TorrentOptions? = null
    private var torrentSince = 0L // when the last torrent was asked for
    private val installed = mutableListOf(
        Addon(
            id = "fake.catalog", name = "Sample Catalog", version = "1.0.0",
            description = "Open movies and a sample series", logo = null,
            transportUrl = "https://catalog.example/manifest.json",
            types = listOf("movie", "series"), resources = listOf("catalog", "meta"),
            official = true, `protected` = true, host = "catalog.example",
        ),
        Addon(
            id = "fake.direct", name = "Direct Links", version = "1.2.0",
            description = "Direct https streams", logo = null,
            transportUrl = "https://direct.example/manifest.json",
            types = listOf("movie", "series"), resources = listOf("stream"),
            official = false, `protected` = false, host = "direct.example",
            configureUrl = "https://direct.example/configure",
        ),
        Addon(
            id = "fake.torrents", name = "Torrents", version = "0.9.0",
            description = "Magnet streams", logo = null,
            transportUrl = "https://torrents.example/manifest.json",
            types = listOf("movie", "series"), resources = listOf("stream"),
            official = false, `protected` = false, host = "torrents.example",
        ),
    )
    /** A profile and what only it has. */
    private class Person(val profile: Profile, saved: Collection<String>) {
        val libraryIds = LinkedHashSet(saved)
        val positions = ConcurrentHashMap<String, Pair<Long, Long>>() // videoId -> (position, duration)
        val watched: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }

    private fun person(id: String, name: String, saved: List<String>, main: Boolean = false, needsPin: Boolean = false, managesAddons: Boolean = true) =
        Person(Profile(id, name, null, null, main = main, needsPin = needsPin, managesAddons = managesAddons, locked = false, `open` = false), saved)

    private val people = mutableListOf(
        person("fake-user", "Alex", sample?.saved ?: listOf("fake:show1", "fake:movie1"), main = true),
        person("fake-kids", "Kids", sample?.names("movie")?.take(2)?.map { it.first } ?: listOf("fake:movie3"), managesAddons = false),
        person("fake-sam", "Sam", sample?.names("series")?.take(2)?.map { it.first } ?: listOf("fake:show2", "fake:movie5"), needsPin = true),
    )
    @Volatile private var current = people.first()
    private val libraryIds get() = current.libraryIds
    private val positions get() = current.positions
    private val watched get() = current.watched
    private val lastStreams = ConcurrentHashMap<String, StreamItem>() // "metaId|videoId" -> stream
    private val streamJobs = ConcurrentHashMap<Long, Job>()
    private val searchJobs = ConcurrentHashMap<Long, Job>()

    private class Dl(val item: DownloadItem, val meta: MetaSnapshot)

    private val queue = LinkedHashMap<String, Dl>()
    private val finished = LinkedHashMap<String, Dl>()
    private var ticker: Job? = null

    init {
        sample?.let {
            positions.putAll(it.positions)
            watched.addAll(it.seen)
            it.loading.forEach { (item, meta) -> queue[item.id] = Dl(item, meta) }
            // (The film that is here is the third of its streams, and the one in progress was played with the first.)
            it.finished.forEach { (item, meta) ->
                val streams = it.streams(0, meta.kind, meta.metaId, meta.videoId).filterIsInstance<CoreEvent.StreamsLoaded>().first().group.streams
                finished[item.id] = Dl(item.copy(streamKey = streamKey(streams[2])), meta)
                if (meta.videoId in it.positions) lastStreams["${meta.metaId}|${meta.videoId}"] = streams[0]
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Sample data
    // ------------------------------------------------------------------------------------

    private fun poster(seed: String) = "https://picsum.photos/seed/$seed/300/450"
    private fun wide(seed: String) = "https://picsum.photos/seed/$seed/800/450"

    private val movies = sample?.names("movie") ?: listOf(
        Triple("fake:movie1", "Big Buck Bunny", 2008),
        Triple("fake:movie2", "Sintel", 2010),
        Triple("fake:movie3", "Tears of Steel", 2012),
        Triple("fake:movie4", "Elephants Dream", 2006),
        Triple("fake:movie5", "Cosmos Laundromat", 2015),
        Triple("fake:movie6", "Spring", 2019),
    )
    private val shows = sample?.names("series") ?: listOf(
        Triple("fake:show1", "The Sample Show", 2021),
        Triple("fake:show2", "Night Signals", 2023),
        Triple("fake:show3", "Paper Planets", 2019),
    )

    private fun preview(id: String, name: String, year: Int, kind: String) = sample?.preview(id) ?: MetaPreview(
        id = id, kind = kind, name = name, poster = poster(id), posterShape = PosterShape.POSTER,
        background = wide(id), logo = null,
        description = "$name is sample content of the fake core, for building the UI without the Rust library.",
        releaseInfo = year.toString(), year = year, imdbRating = "7.${(id.hashCode() and 0x7fffffff) % 10}",
        genres = if (kind == "movie") listOf("Animation", "Short") else listOf("Drama", "Sci-Fi"),
    )

    private fun part(videoId: String) = positions[videoId]?.let { if (it.second > 0) it.first.toFloat() / it.second else 0f } ?: 0f

    private fun allPreviews(): List<MetaPreview> =
        movies.map { preview(it.first, it.second, it.third, "movie") } + shows.map { preview(it.first, it.second, it.third, "series") }

    private fun episodes(showId: String): List<Video> = sample?.episodes(showId)?.map { it.copy(watched = it.id in watched, progress = part(it.id)) } ?: (1..2).flatMap { season ->
        (1..6).map { ep ->
            val id = "$showId:$season:$ep"
            val pos = positions[id]
            Video(
                id = id, title = "Episode $ep", season = season, episode = ep,
                released = "202${season}-0${ep}-01T00:00:00Z",
                overview = "Something happens in episode $ep of season $season.",
                thumbnail = wide(id), watched = id in watched,
                progress = pos?.let { if (it.second > 0) it.first.toFloat() / it.second else 0f } ?: 0f,
            )
        }
    }

    // ------------------------------------------------------------------------------------
    // Init, account, addons
    // ------------------------------------------------------------------------------------

    override suspend fun hello(name: String): String {
        delay(50)
        flow.tryEmit(CoreEvent.Hello("event for $name from the fake core"))
        return "Hello, $name, from FakeCore"
    }

    override suspend fun login(email: String, password: String): User {
        delay(600)
        if (!email.contains('@') || password.isEmpty()) throw CoreException.Auth("Wrong email or password")
        current = people.first()
        val user = User(id = current.profile.id, email = email, avatar = null)
        currentUser = user
        flow.tryEmit(CoreEvent.AccountChanged(user))
        flow.tryEmit(CoreEvent.ProfilesChanged)
        flow.tryEmit(CoreEvent.LibraryChanged)
        return user
    }

    /** What Stremio's page does: returns when the user is done there. For tests to change. */
    var browserLogin: suspend () -> Unit = { delay(6_000) }

    override suspend fun startBrowserLogin(): BrowserLogin {
        delay(400)
        return BrowserLogin("AB12", "https://stremio.example/login?code=AB12", "https://stremio.example/register?code=AB12")
    }

    override suspend fun finishBrowserLogin(code: String): User {
        browserLogin()
        return login("film.fan@example.org", "sample")
    }

    override suspend fun logout() {
        currentUser = null
        current = people.first()
        pinAsked = false
        flow.tryEmit(CoreEvent.AccountChanged(null))
        flow.tryEmit(CoreEvent.ProfilesChanged)
    }

    override fun profiles(): List<Profile> = if (currentUser == null) emptyList() else people.map { it.profile.copy(`open` = it === current) }

    override suspend fun refreshProfiles(): List<Profile> {
        delay(300)
        return profiles()
    }

    override fun profileLimit(): UInt = 6u

    private fun mayChangeProfiles() {
        if (!current.profile.main) throw CoreException.Unsupported("Open the main profile to change profiles")
    }

    override suspend fun saveProfile(id: String?, draft: ProfileDraft) {
        mayChangeProfiles()
        delay(600)
        if (draft.name.isBlank()) throw CoreException.InvalidInput("A profile needs a name")
        val at = people.indexOfFirst { it.profile.id == id }
        val before = people.getOrNull(at)?.profile
        val needsPin = draft.pin?.isNotEmpty() ?: (before?.needsPin == true)
        val profile = Profile(
            before?.id ?: "fake:profile${people.size}", draft.name.trim(), null, draft.avatar ?: before?.avatar, main = before?.main == true, needsPin = needsPin,
            managesAddons = draft.managesAddons, locked = false, `open` = false,
        )
        if (at < 0) people += Person(profile, emptyList()) else people[at] = Person(profile, people[at].libraryIds).also { if (people[at] === current) current = it }
        flow.tryEmit(CoreEvent.ProfilesChanged)
    }

    override suspend fun deleteProfile(id: String) {
        mayChangeProfiles()
        delay(600)
        people.removeAll { it.profile.id == id && !it.profile.main }
        flow.tryEmit(CoreEvent.ProfilesChanged)
    }

    private var pinAsked = false

    override fun pinNeeded(): Profile? = if (pinAsked) profiles().firstOrNull { it.`open` } else null

    /** As a start in Sam's profile, whose PIN was not entered yet. */
    fun startWithPin() {
        current = people.first { it.profile.needsPin }
        currentUser = User(id = current.profile.id, email = "film.fan@example.org", avatar = null)
        pinAsked = true
    }

    /** Sam's PIN is 1234. */
    override suspend fun switchProfile(id: String, pin: String?) {
        val user = currentUser ?: throw CoreException.Auth("You are not logged in")
        val next = people.firstOrNull { it.profile.id == id } ?: throw CoreException.NotFound("This profile is not there any more")
        if (next === current && !pinAsked) return
        delay(600)
        if (next.profile.needsPin && pin.isNullOrEmpty()) throw CoreException.WrongPin("This profile needs its PIN")
        if (next.profile.needsPin && pin != "1234") throw CoreException.WrongPin("Wrong PIN")
        current = next
        pinAsked = false
        currentUser = user.copy(id = id)
        flow.tryEmit(CoreEvent.AccountChanged(currentUser))
        flow.tryEmit(CoreEvent.ProfilesChanged)
        flow.tryEmit(CoreEvent.AddonsChanged)
        flow.tryEmit(CoreEvent.LibraryChanged)
    }

    private fun mayManageAddons() {
        if (!current.profile.managesAddons) throw CoreException.Unsupported("This profile may not change its addons")
    }

    override fun user(): User? = currentUser

    override suspend fun sync() {
        delay(300)
    }

    override fun addons(): List<Addon> = synchronized(lock) {
        if (current.profile.managesAddons) installed.toList() else installed.map { it.copy(`protected` = true, configureUrl = null) }
    }

    override suspend fun installAddon(url: String): Addon {
        mayManageAddons()
        delay(500)
        val addon = addonAt(url)
        synchronized(lock) {
            val place = installed.indexOfFirst { it.transportUrl == addon.transportUrl }
            if (place >= 0) installed[place] = addon else installed.add(addon)
        }
        flow.tryEmit(CoreEvent.AddonsChanged)
        return addon
    }

    /**
     * The sample addon at an address. The host says what it is: one of the sample list, or a new
     * one; "must..." must be configured first. A path before "manifest.json" is its settings.
     */
    private fun addonAt(url: String): Addon {
        if (!url.startsWith("http") && !url.startsWith("stremio://")) throw CoreException.InvalidInput("This is not an addon address")
        val address = "https://" + url.substringAfter("://").removeSuffix("/configure").removeSuffix("/manifest.json") + "/manifest.json"
        val host = address.substringAfter("//").substringBefore('/')
        if (host.startsWith("nothing")) throw CoreException.InvalidInput("There is no Stremio addon at this address ($host).")
        if (host.startsWith("down")) throw CoreException.Network("Cannot load the addon from $host: cannot connect to the server")
        val known = (synchronized(lock) { installed.toList() } + publicAddons).firstOrNull { it.host == host }
        if (known != null) return known.copy(transportUrl = address, configureUrl = known.configureUrl?.let { address.replace("manifest.json", "configure") }, configurationRequired = known.configurationRequired && address == "https://$host/manifest.json")
        return Addon(
            id = "fake.user.$host", name = host, version = "1.0.0",
            description = "A sample addon", logo = null, transportUrl = address,
            types = listOf("movie", "series"), resources = listOf("stream"), official = false, `protected` = false,
            host = host, configureUrl = address.replace("manifest.json", "configure"),
            configurationRequired = host.startsWith("must") && address == "https://$host/manifest.json",
        )
    }

    override suspend fun checkAddon(url: String): AddonOffer {
        delay(400)
        val addon = addonAt(url)
        val now = addons()
        return AddonOffer(
            addon = addon,
            state = if (now.any { it.transportUrl == addon.transportUrl }) AddonOfferState.INSTALLED else AddonOfferState.NEW,
            copies = now.filter { it.id == addon.id && it.transportUrl != addon.transportUrl && !it.`protected` },
        )
    }

    override suspend fun replaceAddon(url: String, oldTransportUrl: String): Addon {
        mayManageAddons()
        delay(500)
        val addon = addonAt(url)
        synchronized(lock) {
            val place = installed.indexOfFirst { it.transportUrl == oldTransportUrl }
            if (place < 0) throw CoreException.NotFound("The addon to replace is not installed any more")
            installed[place] = addon
        }
        flow.tryEmit(CoreEvent.AddonsChanged)
        return addon
    }

    /** The sample subscription. The password "wrong" is wrong; the lists take a moment. */
    override suspend fun configureIptv(login: IptvLogin, replaces: String?): Addon {
        mayManageAddons()
        delay(700)
        if (login.password == "wrong") throw CoreException.Auth("The username or the password is not correct.")
        val addon = iptvAddon.copy(
            transportUrl = "${iptvAddon.transportUrl.removeSuffix("manifest.json")}${login.hashCode()}/manifest.json", host = login.server.substringAfter("://").substringBefore('/'),
            configurationRequired = false, official = false,
        )
        synchronized(lock) {
            iptvLogin = login
            val place = installed.indexOfFirst { it.iptv }
            if (place >= 0) installed[place] = addon else installed.add(addon)
        }
        flow.tryEmit(CoreEvent.AddonsChanged)
        refreshIptv(addon.transportUrl)
        return addon
    }

    override fun iptvLogin(transportUrl: String): IptvLogin? = iptvLogin

    override suspend fun iptvState(transportUrl: String): IptvState? = iptvLogin?.let {
        val part = iptvPart
        IptvState(
            host = it.server.substringAfter("://").substringBefore('/'), user = it.user, channels = (4180 * part / 100).toUInt(), movies = (21930 * part / 100).toUInt(), series = (5210 * part / 100).toUInt(),
            loading = part < 100, updatedMs = System.currentTimeMillis().takeIf { part == 100 }, endsMs = null, problem = null,
        )
    }

    override suspend fun refreshIptv(transportUrl: String) {
        iptvPart = 0
        scope.launch {
            while (iptvPart < 100) {
                delay(500)
                iptvPart += 20
                flow.tryEmit(CoreEvent.IptvChanged)
            }
        }
    }

    private var iptvLogin: IptvLogin? = null
    @Volatile private var iptvPart = 100

    private val iptvAddon = Addon(
        id = "tv.iptv.player.addon", name = "IPTV", version = "3.0.0", description = "The channels, movies and series of your IPTV subscription.", logo = null,
        transportUrl = "https://iptv.streamdl.invalid/manifest.json", types = listOf("tv", "movie", "series"), resources = listOf("catalog", "meta", "stream"), official = true, `protected` = false,
        host = "This app", configureUrl = "https://iptv.streamdl.invalid/configure", configurationRequired = true, iptv = true,
    )

    private val publicAddons: List<Addon> by lazy {
        fun sample(host: String, name: String, description: String?, types: List<String>, resources: List<String>, official: Boolean = false, page: Boolean = false, must: Boolean = false) = Addon(
            id = "fake.$host", name = name, version = "1.4.2", description = description, logo = null,
            transportUrl = "https://$host/manifest.json", types = types, resources = resources, official = official, `protected` = false,
            host = host, configureUrl = if (page) "https://$host/configure" else null, configurationRequired = must,
        )
        listOf(
            iptvAddon,
            synchronized(lock) { installed.first() },
            sample("subs.example", "Sample Subtitles", "Subtitles in many languages.", listOf("movie", "series"), listOf("subtitles"), official = true),
            sample("direct.example", "Direct Links", "Direct https streams", listOf("movie", "series"), listOf("stream"), page = true),
            sample("anime.example", "Anime Shelf", "Anime catalogs by season, with ratings.\n\nMade for the tests of the list.", listOf("anime", "series"), listOf("catalog", "meta", "stream"), page = true),
            sample("must.example", "Needs Your Key", "Streams from your own account. Set it up on its page first.", listOf("movie", "series"), listOf("stream", "catalog"), page = true, must = true),
            sample("radio.example", "World Radio", null, listOf("radio", "tv"), listOf("catalog", "stream")),
        )
    }

    override suspend fun addonCollection(refresh: Boolean): List<Addon> {
        delay(600)
        return publicAddons
    }

    /** The real rules are in the Rust core (`stremio/addons.rs`); this knows the common links. */
    override fun parseLink(link: String): AppLink {
        val rest = link.substringAfter("stremio://", "")
        if (rest.isEmpty()) return AppLink.Unsupported("This link is not a Stremio link.")
        if (!rest.startsWith("/")) return AppLink.Addon(link, rest.substringBefore('/'))
        val parts = rest.drop(1).substringBefore('?').split('/')
        return when (parts[0]) {
            "" , "board" -> AppLink.Home
            "detail" -> AppLink.Title(parts.getOrElse(1) { "movie" }, parts.getOrElse(2) { "" }, parts.getOrNull(3))
            "search" -> AppLink.Search(rest.substringAfter("search=", "").substringBefore('&').replace("%20", " "))
            "discover" -> AppLink.Discover(null, null, null, null)
            "library" -> AppLink.Library
            "addons" -> AppLink.Addons
            "settings" -> AppLink.Settings
            else -> AppLink.Unsupported("StreamDL has no page for this link.")
        }
    }

    override suspend fun arrangeAddons(transportUrls: List<String>) {
        mayManageAddons()
        delay(300)
        synchronized(lock) {
            val named = transportUrls.mapNotNull { url -> installed.firstOrNull { it.transportUrl == url } }
            val places = installed.indices.filter { installed[it] in named }
            places.zip(named).forEach { (place, addon) -> installed[place] = addon }
        }
        flow.tryEmit(CoreEvent.AddonsChanged)
    }

    override suspend fun removeAddon(transportUrl: String) {
        mayManageAddons()
        synchronized(lock) {
            val addon = installed.firstOrNull { it.transportUrl == transportUrl } ?: throw CoreException.NotFound("No such addon")
            if (addon.`protected`) throw CoreException.InvalidInput("${addon.name} cannot be removed")
            installed.remove(addon)
        }
        flow.tryEmit(CoreEvent.AddonsChanged)
    }

    // ------------------------------------------------------------------------------------
    // Catalogs, meta
    // ------------------------------------------------------------------------------------

    private val catalogUrl = "https://catalog.example/manifest.json"

    private fun homeRows(): List<CatalogRow> {
        val m = movies.map { preview(it.first, it.second, it.third, "movie") }
        val s = shows.map { preview(it.first, it.second, it.third, "series") }
        return listOf(
            CatalogRow("top-movie", "Popular Movies", "Sample Catalog", "movie", m, DiscoverQuery(catalogUrl, "top", "movie", null, 0)),
            CatalogRow("top-series", "Popular Series", "Sample Catalog", "series", s, DiscoverQuery(catalogUrl, "top", "series", null, 0)),
            CatalogRow("new-movie", "New Movies", "Sample Catalog", "movie", m.reversed(), DiscoverQuery(catalogUrl, "new", "movie", null, 0)),
        )
    }

    private var homeJob: Job? = null

    /** Rows come one by one, the second before the first. */
    override fun requestHome(requestId: Long) {
        homeJob?.cancel()
        homeJob = scope.launch {
            try {
                val rows = homeRows()
                for (index in listOf(1, 0, 2)) {
                    delay(350)
                    flow.emit(CoreEvent.HomeRowLoaded(requestId, index, rows[index]))
                }
            } finally {
                flow.tryEmit(CoreEvent.HomeFinished(requestId, emptyList(), null))
            }
        }
    }

    /** As at a first start: nothing is saved. */
    override suspend fun savedHome(): List<HomeRow> = emptyList()
    override suspend fun lookAhead(kind: String, id: String): MetaDetail = meta(kind, id)
    override suspend fun savedMeta(kind: String, id: String): MetaDetail? = null

    override fun discoverCatalogs(): List<DiscoverCatalog> = listOf(
        DiscoverCatalog(catalogUrl, "Sample Catalog", "top", "movie", "Popular", listOf("Animation", "Short"), false),
        DiscoverCatalog(catalogUrl, "Sample Catalog", "new", "movie", "New", emptyList(), false),
        DiscoverCatalog(catalogUrl, "Sample Catalog", "top", "series", "Popular", listOf("Drama", "Sci-Fi"), false),
    )

    override suspend fun discover(query: DiscoverQuery): CatalogPage {
        delay(350)
        val base = allPreviews().filter { it.kind == query.kind && (query.genre == null || query.genre in it.genres) }
        // Three pages of the same titles under different ids, to exercise paging.
        val page = query.skip / 20
        val items = if (page >= 3) emptyList() else (0 until 20).map { i ->
            val p = base[i % base.size]
            if (page == 0 && i < base.size) p else p.copy(id = "${p.id}#${query.skip + i}", name = "${p.name} ${query.skip + i}")
        }
        return CatalogPage(items = items, hasMore = page < 2, nextSkip = query.skip + items.size)
    }

    /** Rows come one by one, the series row (index 1) before the movie row (index 0). */
    override fun requestSearch(requestId: Long, query: String) {
        searchJobs[requestId] = scope.launch {
            try {
                val hits = allPreviews().filter { it.name.contains(query.trim(), ignoreCase = true) }.groupBy { it.kind }
                for ((index, kind) in listOf(1 to "series", 0 to "movie")) {
                    delay(if (index == 1) 150 else 600)
                    val items = hits[kind] ?: continue
                    val row = CatalogRow("search-$kind", if (kind == "movie") "Movies" else "Series", "Sample Catalog", kind, items, null)
                    flow.emit(CoreEvent.SearchRowLoaded(requestId, index, row))
                }
            } finally {
                searchJobs.remove(requestId)
                flow.tryEmit(CoreEvent.SearchFinished(requestId, null))
            }
        }
    }

    override fun cancelSearch(requestId: Long) {
        searchJobs[requestId]?.cancel()
    }

    private val searches = ArrayDeque<String>()
    override fun recentSearches(): List<String> = synchronized(searches) { searches.toList() }
    override fun rememberSearch(query: String) = synchronized(searches) {
        searches.removeAll { it.equals(query, ignoreCase = true) }
        searches.addFirst(query)
    }
    override fun forgetSearch(query: String?): Unit = synchronized(searches) { if (query == null) searches.clear() else searches.remove(query) }

    override suspend fun meta(kind: String, id: String): MetaDetail {
        delay(300)
        val baseId = id.substringBefore('#')
        val p = allPreviews().firstOrNull { it.id == baseId } ?: throw CoreException.NotFound("No details for $id")
        val videos = if (p.kind == "series") episodes(baseId) else emptyList()
        val resume = videos.firstOrNull { (positions[it.id]?.first ?: 0) > 0 && it.id !in watched }
        return MetaDetail(
            id = baseId, kind = p.kind, name = p.name, poster = p.poster, background = p.background, logo = p.logo,
            description = p.description, releaseInfo = p.releaseInfo, year = p.releaseInfo?.toIntOrNull(),
            runtime = sample?.runtime(baseId) ?: if (p.kind == "movie") "12 min" else "45 min", imdbRating = p.imdbRating, genres = p.genres,
            cast = sample?.cast(baseId) ?: listOf("Ada Example", "Sam Placeholder", "Robin Test"), directors = sample?.directors(baseId) ?: listOf("Dana Sample"),
            videos = videos, defaultVideoId = if (p.kind == "movie") baseId else null,
            inLibrary = synchronized(lock) { baseId in libraryIds },
            watched = baseId in watched || videos.any { it.watched },
            resumeVideoId = resume?.id ?: if (p.kind == "movie" && positions.containsKey(baseId)) baseId else null,
            resumePositionMs = positions[resume?.id ?: baseId]?.first ?: 0,
            trailerUrl = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
            links = sample?.links(baseId) ?: p.genres.map { MetaLink("genres", it, "stremio:///discover") } +
                listOf("Ada Example", "Sam Placeholder").map { MetaLink("cast", it, "stremio:///search?search=" + it.replace(" ", "%20")) },
            imdbUrl = "https://www.imdb.com/title/tt1254207/", shareUrl = "https://www.imdb.com/title/tt1254207/",
        )
    }

    // ------------------------------------------------------------------------------------
    // Streams
    // ------------------------------------------------------------------------------------

    private val sampleVideo = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"

    override fun forgetAnswers() = Unit

    override fun requestStreams(requestId: Long, kind: String, metaId: String, videoId: String) = askForStreams(requestId, kind, metaId, videoId, null)

    override fun requestStreamsOf(requestId: Long, kind: String, metaId: String, videoId: String, addonUrls: List<String>) = askForStreams(requestId, kind, metaId, videoId, addonUrls)

    private fun askForStreams(requestId: Long, kind: String, metaId: String, videoId: String, only: List<String>?) {
        /** What comes from an addon that was asked. */
        suspend fun tell(event: CoreEvent) = when (event) {
            is CoreEvent.StreamsStarted -> flow.emit(event.addonNames.zip(event.addonUrls).filter { only == null || it.second in only }.let { some -> CoreEvent.StreamsStarted(requestId, some.map { it.first }, some.map { it.second }) })
            is CoreEvent.StreamsLoaded -> if (only == null || event.group.addonUrl in only) flow.emit(event) else Unit
            else -> flow.emit(event)
        }
        val hasKey = torrentsUsable
        fun item(i: Int, addonName: String, addonUrl: String, name: String, desc: String, source: StreamSource, size: Long, ok: Boolean) = StreamItem(
            id = "$requestId:$addonName:$i", name = name, description = desc, source = source,
            filename = "$videoId.$i.mp4".replace(':', '.'), sizeBytes = size, headers = emptyMap(), bingeGroup = "$addonName-$i",
            addonUrl = addonUrl, addonName = addonName, kind = kind, metaId = metaId, videoId = videoId,
            playable = ok, downloadable = ok,
        )
        streamJobs[requestId] = scope.launch {
            if (sample != null) {
                sample.streams(requestId, kind, metaId, videoId).forEach { tell(it) }
                return@launch
            }
            tell(CoreEvent.StreamsStarted(requestId, listOf("Direct Links", "Torrents", "Slow Addon"), listOf("direct", "torrents", "slow").map { "https://$it.example/manifest.json" }))
            try {
                delay(500)
                tell(
                    CoreEvent.StreamsLoaded(
                        requestId,
                        StreamGroup(
                            "Direct Links", "https://direct.example/manifest.json",
                            listOf(
                                item(0, "Direct Links", "https://direct.example/manifest.json", "Direct\n1080p", "Sample.1080p.WEB.x264.mp4\n158 MB", StreamSource.Url(sampleVideo), 158_008_374, true),
                                item(1, "Direct Links", "https://direct.example/manifest.json", "Direct\n720p", "Sample.720p.WEB.x264.mp4\n64 MB", StreamSource.Url(sampleVideo), 64_657_027, true),
                                item(2, "Direct Links", "https://direct.example/manifest.json", "Web page", "Opens in the browser", StreamSource.External("https://example.org/watch"), 0, false),
                                item(3, "Direct Links", "https://direct.example/manifest.json", "Making of", "On YouTube", StreamSource.External("https://www.youtube.com/watch?v=aqz-KE-bpKQ"), 0, false),
                            ),
                            null,
                        ),
                    ),
                )
                delay(900)
                tell(
                    CoreEvent.StreamsLoaded(
                        requestId,
                        StreamGroup(
                            "Torrents", "https://torrents.example/manifest.json",
                            (0..3).map { i ->
                                item(
                                    i, "Torrents", "https://torrents.example/manifest.json", "Torrent\n${listOf("2160p", "1080p", "1080p", "720p")[i]}",
                                    "Sample.S01.COMPLETE.${i}.mkv\n${listOf("14.2", "4.1", "2.3", "1.1")[i]} GB  seeders ${120 - i * 25}",
                                    StreamSource.Torrent("0123456789abcdef0123456789abcdef0123456$i", i, emptyList()),
                                    listOf(14_200_000_000, 4_100_000_000, 2_300_000_000, 1_100_000_000)[i], hasKey,
                                )
                            },
                            null,
                        ),
                    ),
                )
                delay(1500)
                tell(CoreEvent.StreamsLoaded(requestId, StreamGroup("Slow Addon", "https://slow.example/manifest.json", emptyList(), "The addon did not answer in time")))
            } finally {
                streamJobs.remove(requestId)
                flow.tryEmit(CoreEvent.StreamsFinished(requestId))
            }
        }
    }

    override fun cancelStreams(requestId: Long) {
        streamJobs[requestId]?.cancel()
    }

    override suspend fun freshStream(stream: StreamItem): StreamItem = stream

    override suspend fun resolveStream(stream: StreamItem): PlayableStream = when (val s = stream.source) {
        is StreamSource.Url -> PlayableStream(s.url, stream.headers)
        is StreamSource.Torrent -> {
            if (torrents?.let { it.enabled && it.accepted } != true) throw CoreException.Unsupported("Torrents are off. Turn them on in Settings")
            torrentSince = System.currentTimeMillis()
            delay(3_800)
            PlayableStream(sampleVideo, emptyMap())
        }
        else -> throw CoreException.Unsupported("This stream cannot be played in the app")
    }

    /** Same recipe as the Rust core in spirit (addon, video, what names the file), not byte for byte. */
    override fun streamKey(stream: StreamItem): String {
        val file = when (val s = stream.source) {
            is StreamSource.Torrent -> "torrent|${s.infoHash.lowercase()}|${s.fileIdx ?: ""}"
            else -> "url|${stream.filename ?: "|${stream.bingeGroup.orEmpty()}|${stream.name.orEmpty()}"}|${stream.sizeBytes ?: ""}"
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("${stream.addonUrl}|${stream.videoId}|$file".toByteArray())
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    override fun rememberStream(stream: StreamItem) {
        if (stream.source is StreamSource.Url || stream.source is StreamSource.Torrent) {
            lastStreams["${stream.metaId}|${stream.videoId}"] = stream
        }
    }

    override fun lastStream(metaId: String, videoId: String): StreamItem? = lastStreams["$metaId|$videoId"]?.let {
        val usable = it.source is StreamSource.Url || torrentsUsable
        it.copy(playable = usable, downloadable = usable)
    }

    // ------------------------------------------------------------------------------------
    // Library, progress
    // ------------------------------------------------------------------------------------

    private fun libraryItem(p: MetaPreview): LibraryItem {
        val last = positions.entries.filter { it.key == p.id || it.key.startsWith(p.id + ":") }.maxByOrNull { it.value.first }
        val parts = last?.key?.split(':').orEmpty()
        return LibraryItem(
            id = p.id, kind = p.kind, name = p.name, poster = p.poster, posterShape = PosterShape.POSTER,
            videoId = last?.key, season = parts.getOrNull(2)?.toIntOrNull(), episode = parts.getOrNull(3)?.toIntOrNull(),
            positionMs = last?.value?.first ?: 0, durationMs = last?.value?.second ?: 0,
            progress = last?.value?.let { if (it.second > 0) it.first.toFloat() / it.second else 0f } ?: 0f,
            lastWatched = last?.let { "2026-12-01T20:00:00Z" },
            newEpisodes = if (p.id in unseen) 2 else 0,
            timesWatched = watched.count { it == p.id || it.startsWith(p.id + ":") },
        )
    }

    override fun library(): List<LibraryItem> {
        val ids = synchronized(lock) { libraryIds.toList() }
        return allPreviews().filter { it.id in ids }.map(::libraryItem)
    }

    override fun titleState(metaId: String): TitleState {
        val item = library().firstOrNull { it.id == metaId }
        return TitleState(inLibrary = item != null, item = item ?: continueWatching().firstOrNull { it.id == metaId })
    }

    override fun continueWatching(): List<LibraryItem> =
        allPreviews().map(::libraryItem).filter { (it.positionMs > 0 && it.progress < 0.95f) || it.newEpisodes > 0 }

    /** Series with new episodes that were not looked at yet: none, unless a test adds one. */
    val unseen: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun seenNewEpisodes(metaId: String) {
        if (unseen.remove(metaId)) flow.tryEmit(CoreEvent.LibraryChanged)
    }

    /** The library's series around today: the last ones of their second season, and two to come. */
    override suspend fun savedCalendar(): List<CalendarEpisode> {
        val ids = synchronized(lock) { libraryIds.toList() }
        val days = listOf(4 to -8, 5 to -1, 6 to 0, 7 to 1, 8 to 7)
        return shows.filter { it.first in ids }.flatMap { (id, name, _) ->
            days.map { (n, day) ->
                val video = "$id:2:$n"
                CalendarEpisode(
                    metaId = id, kind = "series", name = name, poster = poster(id), posterShape = PosterShape.POSTER, videoId = video,
                    title = "Episode $n", season = 2, episode = n,
                    released = java.time.Instant.now().plusSeconds(day * 86_400L - 60).toString(), thumbnail = wide(video), watched = video in watched,
                )
            }
        }.sortedBy { it.released }
    }

    override suspend fun calendar(refresh: Boolean): List<CalendarEpisode> {
        delay(300)
        return savedCalendar()
    }

    override suspend fun addToLibrary(kind: String, metaId: String) {
        synchronized(lock) { libraryIds.add(metaId) }
        flow.tryEmit(CoreEvent.LibraryChanged)
    }

    override suspend fun removeFromLibrary(metaId: String) {
        synchronized(lock) { libraryIds.remove(metaId) }
        flow.tryEmit(CoreEvent.LibraryChanged)
    }

    override suspend fun dismissContinueWatching(metaId: String) {
        positions.keys.removeAll { it == metaId || it.startsWith("$metaId:") }
        flow.tryEmit(CoreEvent.LibraryChanged)
    }

    override suspend fun reportProgress(report: ProgressReport) {
        positions[report.videoId] = report.positionMs to report.durationMs
        if (report.event == PlaybackEvent.ENDED) watched.add(report.videoId)
        if (report.event != PlaybackEvent.PROGRESS) flow.tryEmit(CoreEvent.LibraryChanged)
    }

    override fun resumePosition(metaId: String, videoId: String): Long = positions[videoId]?.first ?: 0

    /** The sample data has no subtitle addon. */
    override suspend fun subtitles(kind: String, videoId: String): List<SubtitleTrack> = emptyList()
    override suspend fun saveSubtitles(downloadId: String, language: String): Int = 0
    override fun savedSubtitles(metaId: String, videoId: String): List<SubtitleTrack> = emptyList()

    override suspend fun markWatched(metaId: String, videoId: String, watched: Boolean) {
        if (watched) this.watched.add(videoId) else this.watched.remove(videoId)
        flow.tryEmit(CoreEvent.LibraryChanged)
    }

    override suspend fun markVideosWatched(metaId: String, videoIds: List<String>, watched: Boolean) {
        if (watched) this.watched.addAll(videoIds) else this.watched.removeAll(videoIds.toSet())
        flow.tryEmit(CoreEvent.LibraryChanged)
    }

    // ------------------------------------------------------------------------------------
    // Downloads
    // ------------------------------------------------------------------------------------

    private fun emitQueue() {
        flow.tryEmit(CoreEvent.DownloadsChanged(downloads()))
    }

    private fun ensureTicker() {
        synchronized(lock) {
            if (ticker?.isActive == true) return
            ticker = scope.launch {
                while (isActive) {
                    delay(500)
                    var done = false
                    val idle = synchronized(lock) {
                        // One download at a time; the next queued one starts when it ends.
                        val running = queue.values.firstOrNull { it.item.state == DownloadState.DOWNLOADING }
                            ?: queue.values.firstOrNull { it.item.state == DownloadState.QUEUED || it.item.state == DownloadState.PREPARING }
                        if (running == null) return@synchronized true
                        val item = running.item
                        val total = item.totalBytes ?: 100_000_000L
                        val speed = 9_000_000L
                        val got = minOf(total, item.downloadedBytes + speed / 2)
                        if (got >= total) {
                            queue.remove(item.id)
                            finished[item.id] = Dl(item.copy(state = DownloadState.COMPLETED, downloadedBytes = total, progress = 1f, speedBps = 0, etaSecs = null), running.meta)
                            done = true
                        } else {
                            queue[item.id] = Dl(
                                item.copy(
                                    state = DownloadState.DOWNLOADING, downloadedBytes = got, progress = got.toFloat() / total,
                                    speedBps = speed, etaSecs = (total - got) / speed,
                                ),
                                running.meta,
                            )
                        }
                        false
                    }
                    if (idle) break
                    emitQueue()
                    if (done) flow.tryEmit(CoreEvent.OfflineLibraryChanged)
                }
            }
        }
    }

    override suspend fun startBestDownload(streams: List<StreamItem>, meta: MetaSnapshot): String = startDownload(streams.first(), meta)

    override fun downloadedGroup(metaId: String): String? = null

    override suspend fun startDownload(stream: StreamItem, meta: MetaSnapshot): String {
        if (!stream.downloadable) throw CoreException.Unsupported("This stream cannot be downloaded")
        val id = "dl-${meta.videoId}"
        synchronized(lock) {
            if (queue.containsKey(id) || finished.containsKey(id)) return id
            val subtitle = if (meta.season != null && meta.episode != null) {
                "S%02dE%02d - %s".format(meta.season, meta.episode, meta.episodeTitle ?: "Episode ${meta.episode}")
            } else {
                meta.year?.toString().orEmpty()
            }
            queue[id] = Dl(
                DownloadItem(
                    id = id, metaId = meta.metaId, kind = meta.kind, videoId = meta.videoId, title = meta.name, subtitle = subtitle,
                    poster = meta.poster, state = DownloadState.QUEUED, downloadedBytes = 0,
                    totalBytes = (stream.sizeBytes ?: 150_000_000L).coerceAtMost(400_000_000L), progress = 0f, speedBps = 0, etaSecs = null, error = null, streamKey = streamKey(stream),
                ),
                meta,
            )
        }
        emitQueue()
        ensureTicker()
        return id
    }

    private fun update(id: String, change: (DownloadItem) -> DownloadItem?) {
        synchronized(lock) {
            val dl = queue[id] ?: return
            val next = change(dl.item)
            if (next == null) queue.remove(id) else queue[id] = Dl(next, dl.meta)
        }
        emitQueue()
        ensureTicker()
    }

    override fun pauseDownload(id: String) = update(id) { it.copy(state = DownloadState.PAUSED, speedBps = 0, etaSecs = null) }
    override fun resumeDownload(id: String) = update(id) { if (it.state == DownloadState.PAUSED) it.copy(state = DownloadState.QUEUED) else it }
    override fun retryDownload(id: String) = update(id) { it.copy(state = DownloadState.QUEUED, error = null) }
    override fun cancelDownload(id: String) = update(id) { null }

    override fun pauseAllDownloads() {
        synchronized(lock) { queue.keys.toList() }.forEach(::pauseDownload)
    }

    override fun resumeAllDownloads() {
        synchronized(lock) { queue.keys.toList() }.forEach(::resumeDownload)
    }

    override fun downloads(): List<DownloadItem> = synchronized(lock) { queue.values.map { it.item } }

    override fun allDownloads(): List<DownloadItem> = downloads()

    override fun downloadBadges(metaId: String): List<DownloadBadge> = synchronized(lock) {
        (queue.values + finished.values).filter { it.item.metaId == metaId }.map {
            DownloadBadge(
                videoId = it.item.videoId, downloadId = it.item.id, state = it.item.state, progress = it.item.progress,
                filePath = if (it.item.state == DownloadState.COMPLETED) fakePath(it) else null,
                streamKey = it.item.streamKey,
            )
        }
    }

    override fun hasActiveDownloads(): Boolean = synchronized(lock) {
        queue.values.any { it.item.state == DownloadState.QUEUED || it.item.state == DownloadState.PREPARING || it.item.state == DownloadState.DOWNLOADING }
    }

    // External transfers are iOS only: the fake core downloads nothing.
    override fun transferProgress(downloadId: String, bytesDone: Long, bytesTotal: Long?) {}
    override fun transferFinished(downloadId: String, filePath: String) {}
    override fun transferFailed(downloadId: String, httpStatus: Int?, message: String) {}
    override fun activeTransfers(): List<Transfer> = emptyList()

    // ------------------------------------------------------------------------------------
    // Offline library
    // ------------------------------------------------------------------------------------

    private fun fakePath(dl: Dl): String {
        val m = dl.meta
        val title = m.name + (m.year?.let { " ($it)" } ?: "")
        return if (m.season != null && m.episode != null) {
            "/fake/Downloads/Shows/$title/Season %02d/S%02dE%02d - %s.mp4".format(m.season, m.season, m.episode, m.episodeTitle ?: "Episode ${m.episode}")
        } else {
            "/fake/Downloads/Movies/$title/$title.mp4"
        }
    }

    private val before = finished.size

    /** Of those from the start the first ones came last; what is downloaded after that is newer. */
    private fun completedAt(dl: Dl): Long = 1_797_000_000L + finished.keys.indexOf(dl.item.id).let { if (it < before) -it else it }

    override fun offlineLibrary(): OfflineLibrary = synchronized(lock) {
        val (episodes, films) = finished.values.partition { it.meta.season != null && it.meta.episode != null }
        val shows = episodes.groupBy { it.meta.metaId }.map { (metaId, list) ->
            val m = list.first().meta
            OfflineShow(
                metaId = metaId, kind = m.kind, name = m.name, year = m.year, posterPath = m.poster.takeIf { sample != null }, description = m.description,
                episodeCount = list.size, sizeBytes = list.sumOf { it.item.totalBytes ?: 0 },
                seasons = list.groupBy { it.meta.season!! }.toSortedMap().map { (season, eps) ->
                    OfflineSeason(
                        season,
                        eps.sortedBy { it.meta.episode }.map {
                            val pos = positions[it.meta.videoId]
                            OfflineEpisode(
                                downloadId = it.item.id, videoId = it.meta.videoId, season = season, episode = it.meta.episode!!,
                                title = it.meta.episodeTitle ?: "Episode ${it.meta.episode}", overview = it.meta.episodeOverview,
                                thumbnailPath = it.meta.episodeThumbnail.takeIf { _ -> sample != null }, filePath = fakePath(it), sizeBytes = it.item.totalBytes ?: 0,
                                positionMs = pos?.first ?: 0, durationMs = pos?.second ?: 0, watched = it.meta.videoId in watched,
                                completedAt = completedAt(it),
                            )
                        },
                    )
                },
            )
        }.sortedBy { it.name.lowercase() }
        val movies = films.map {
            val pos = positions[it.meta.videoId]
            OfflineMovie(
                downloadId = it.item.id, metaId = it.meta.metaId, kind = it.meta.kind, videoId = it.meta.videoId, name = it.meta.name,
                year = it.meta.year, posterPath = it.meta.poster.takeIf { _ -> sample != null }, description = it.meta.description, filePath = fakePath(it),
                sizeBytes = it.item.totalBytes ?: 0, positionMs = pos?.first ?: 0, durationMs = pos?.second ?: 0,
                watched = it.meta.videoId in watched, completedAt = completedAt(it),
            )
        }.sortedBy { it.name.lowercase() }
        OfflineLibrary(shows, movies)
    }

    override fun deleteOffline(downloadIds: List<String>) {
        synchronized(lock) { downloadIds.forEach(finished::remove) }
        flow.tryEmit(CoreEvent.OfflineLibraryChanged)
    }

    override fun deleteOfflineTitle(metaId: String) {
        synchronized(lock) { finished.values.removeAll { it.meta.metaId == metaId } }
        flow.tryEmit(CoreEvent.OfflineLibraryChanged)
    }

    override fun storageStats(): StorageStats = synchronized(lock) {
        val used = finished.values.sumOf { it.item.totalBytes ?: 0 } + queue.values.sumOf { it.item.downloadedBytes }
        StorageStats(downloadsBytes = used, freeBytes = 64_000_000_000 - used, totalBytes = 128_000_000_000, downloadsDir = "/fake/Downloads", elsewhere = 0, moving = false)
    }

    override suspend fun setLibraryDir(dir: String) {}
    override suspend fun refreshLibrary() {}
    override suspend fun moveLibrary(): Int = 0
    override fun stopMovingLibrary() {}

    // ------------------------------------------------------------------------------------
    // Settings
    // ------------------------------------------------------------------------------------

    private val torrentsUsable: Boolean get() = torrents?.enabled == true

    override fun setOnline(online: Boolean) {}
    override fun setMetered(metered: Boolean) {}
    override fun networkChanged() {}
    override fun wokeUp() {}
    override fun setStoppedBySystem(stopped: Boolean) {}
    override fun logDownloads(what: String) {}
    override fun downloadLog(): String = "sample"
    override fun setPlaying(playing: Playing) {}

    override fun setTorrentOptions(options: TorrentOptions) {
        torrents = options
    }

    override fun torrentStatus(stream: StreamItem): TorrentStatus? {
        if (stream.source !is StreamSource.Torrent || torrents?.enabled != true || torrentSince == 0L) return null
        val secs = (System.currentTimeMillis() - torrentSince) / 1000
        return TorrentStatus(
            found = secs > 0, people = (secs * 7).toInt().coerceAtMost(40), speedBps = secs * 1_200_000,
            loaded = secs * secs * 600_000, ahead = secs * secs * 600_000, start = (secs / 8f).coerceAtMost(1f), size = if (secs > 0) 1_400_000_000 else 0,
        )
    }

    override fun releaseStream(url: String, finished: Boolean) {}
}

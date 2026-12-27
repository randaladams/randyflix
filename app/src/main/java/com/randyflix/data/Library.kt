package com.randyflix.data

import android.content.Context
import com.randyflix.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.Normalizer

sealed class ScanState {
    object Idle : ScanState()
    data class Running(val message: String) : ScanState()
    data class Done(val message: String) : ScanState()
    data class Failed(val message: String) : ScanState()
}

/** The in-memory library index, persisted to library.json on the Firestick. */
object Library {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var file: File

    @Volatile
    var data = LibraryData(emptyList(), emptyList(), 0L)
        private set

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state

    @Volatile private var movieIndex: Map<String, Movie> = emptyMap()
    @Volatile private var showIndex: Map<String, Show> = emptyMap()
    @Volatile private var episodeIndex: Map<String, EpisodeRef> = emptyMap()
    private var job: Job? = null
    /** The saved index was made by an older scanner, so the next scan rescans every folder. */
    private var outdated = false

    fun load(context: Context) {
        file = File(context.filesDir, "library.json")
        if (file.exists()) {
            runCatching {
                val text = file.readText()
                outdated = LibraryJson.version(text) < LibraryJson.VERSION
                publish(LibraryJson.decode(text))
            }
        }
    }

    private fun publish(d: LibraryData) {
        movieIndex = d.movies.associateBy { it.id }
        showIndex = d.shows.associateBy { it.id }
        val eps = HashMap<String, EpisodeRef>()
        d.shows.forEach { s -> s.episodes.forEach { e -> eps[e.id] = EpisodeRef(s, e) } }
        episodeIndex = eps
        data = d
        _version.update { it + 1 }
        warmSearch()
    }

    // ---- deleting (Deleter): take things out of the index without a rescan

    fun forgetMovie(id: String) = change { d -> d.copy(movies = d.movies.filterNot { it.id == id }) }

    fun forgetShow(id: String) = change { d -> d.copy(shows = d.shows.filterNot { it.id == id }) }

    fun forgetEpisode(showId: String, episodeId: String) = change { d ->
        d.copy(shows = d.shows.map { s -> if (s.id == showId) s.copy(episodes = s.episodes.filterNot { it.id == episodeId }) else s })
    }

    @Synchronized
    private fun change(edit: (LibraryData) -> LibraryData) {
        val d = edit(data)
        publish(d)
        runCatching {
            val tmp = File(file.parentFile, "library.json.tmp")
            tmp.writeText(LibraryJson.encode(d))
            tmp.renameTo(file)
        }
    }

    fun movie(id: String?): Movie? = id?.let { movieIndex[it] }
    fun show(id: String?): Show? = id?.let { showIndex[it] }
    fun episode(id: String?): EpisodeRef? = id?.let { episodeIndex[it] }

    val isScanning: Boolean get() = job?.isActive == true

    fun scan(full: Boolean = false) {
        if (isScanning) return
        val fullScan = full || outdated
        // Hidden sections (Settings → Sections) are skipped.
        if (Settings.sectionShown("live")) {
            LiveTv.refresh()
            Schedule.refresh(force = true)
        }
        if (Settings.sectionShown("movies") || Settings.sectionShown("tv")) Imdb.refresh()
        if (Settings.sectionShown("movies")) scope.launch { Tmdb.loadKey() }
        if (Settings.sectionShown("music")) MusicLibrary.scan(full)
        Backgrounds.refresh()
        job = scope.launch {
            _state.value = ScanState.Running("Connecting to ${Settings.host}…")
            try {
                val result = Scanner(data, fullScan) { _state.value = ScanState.Running(it) }.run()
                publish(result.data)
                if (result.errors.isEmpty()) outdated = false
                runCatching {
                    val tmp = File(file.parentFile, "library.json.tmp")
                    tmp.writeText(LibraryJson.encode(result.data))
                    tmp.renameTo(file)
                }
                val summary = "${result.data.movies.size} movies, ${result.data.shows.size} shows" +
                    if (result.warnings.isNotEmpty()) " (${result.warnings.size} folders skipped)" else ""
                _state.value = if (result.errors.isEmpty()) ScanState.Done(summary)
                else ScanState.Failed(result.errors.joinToString("\n"))
            } catch (e: Exception) {
                _state.value = ScanState.Failed(Scanner.describe(e))
            }
        }
    }

    /**
     * Re-reads one movie's folder (after Look up on TMDB saved files there): marks it changed so
     * the next incremental scan rebuilds it, then scans. Replacing a file doesn't always change the
     * folder's modified time, so the scanner wouldn't notice on its own.
     */
    fun rescanMovie(movie: Movie) {
        scope.launch(Dispatchers.Main) {
            job?.join()   // a scan that's already running started from the old index
            data = data.copy(movies = data.movies.map { if (it.folder == movie.folder) it.copy(stamp = -1L) else it })
            scan(false)
        }
    }

    /** Daily automatic refresh (and the very first scan). */
    fun scanIfStale() {
        val age = System.currentTimeMillis() - data.lastScan
        if (outdated || data.lastScan == 0L || age > 20L * 60 * 60 * 1000) scan(false)
    }

    // ------------------------------------------------------------------ queries

    /**
     * Search: titles (and movie collections) first, then movies and shows with a matching person
     * (cast, director or writer, from the .nfo files and the IMDb data), then music artists and
     * albums. Sections hidden in Settings → Sections are left out.
     */
    fun search(query: String, people: Boolean = Settings.searchPeople): List<Any> {
        val q = normalize(query.trim())
        if (q.isEmpty()) return emptyList()
        val withMovies = Settings.sectionShown("movies")
        val withShows = Settings.sectionShown("tv")
        val out = LinkedHashSet<Any>()
        if (withShows) out.addAll(data.shows.filter { normalize(it.title).contains(q) }.sortedBy { it.sortTitle })
        if (withMovies) out.addAll(
            data.movies.filter { normalize(it.title).contains(q) || it.collection?.let { c -> normalize(c).contains(q) } == true }
                .sortedBy { it.sortTitle },
        )
        if (people && q.length >= 3) {
            val people = peopleIndex()
            if (withMovies) out.addAll(data.movies.filter { people[it.id]?.contains(q) == true }.sortedByDescending { it.year ?: 0 })
            if (withShows) out.addAll(data.shows.filter { people[it.id]?.contains(q) == true }.sortedByDescending { it.year ?: 0 })
        }
        if (Settings.sectionShown("music") && MusicLibrary.isEnabled) {
            val music = MusicLibrary.search(query)
            out.addAll(music.artists)
            out.addAll(music.albums)
        }
        return out.toList()
    }

    /** Movies, then shows, that [name] acted in, directed or wrote, newest first. The whole name must match. */
    fun withPerson(name: String): List<Any> {
        val q = "|" + normalize(name.trim()) + "|"
        if (q.length <= 2) return emptyList()
        val people = peopleIndex()
        fun has(id: String) = "|${people[id]}|".contains(q)
        val out = ArrayList<Any>()
        if (Settings.sectionShown("movies")) out.addAll(data.movies.filter { has(it.id) }.sortedByDescending { it.year ?: 0 })
        if (Settings.sectionShown("tv")) out.addAll(data.shows.filter { has(it.id) }.sortedByDescending { it.year ?: 0 })
        return out
    }

    /** id -> everyone in it (lower case, accents removed), rebuilt when the library or IMDb data changes. */
    @Volatile private var peopleCache: Pair<Pair<Int, Int>, Map<String, String>>? = null

    private fun peopleIndex(): Map<String, String> {
        val key = _version.value to Imdb.count
        peopleCache?.let { (k, map) -> if (k == key) return map }
        val map = HashMap<String, String>()
        fun names(local: List<String>, info: Imdb.Info?): String =
            (local + (info?.let { it.directors + it.writers + it.cast.map { c -> c.first } } ?: emptyList()))
                .distinct().joinToString("|") { normalize(it) }
        data.movies.forEach { map[it.id] = names(it.people, Imdb.movie(it)) }
        data.shows.forEach { map[it.id] = names(it.people, Imdb.show(it)) }
        peopleCache = key to map
        return map
    }

    fun collection(name: String): List<Movie> =
        data.movies.filter { it.collection == name }.sortedWith(compareBy({ it.year ?: 9999 }, { it.sortTitle }))

    fun recentMovies(limit: Int = 30): List<Movie> = data.movies.sortedByDescending { it.added }.take(limit)

    fun recentShows(limit: Int = 30): List<Show> = data.shows.sortedByDescending { it.lastAdded }.take(limit)

    /** In-progress movies/episodes plus the next episode of shows you're watching, most recent first. */
    fun continueWatching(limit: Int = 20): List<ContinueItem> {
        val out = ArrayList<Pair<Long, ContinueItem>>()
        for (m in if (Settings.sectionShown("movies")) data.movies else emptyList()) {
            val r = Playback.resume(m.id) ?: continue
            if (Playback.hiddenAt(m.id) >= r.time) continue
            out += r.time to ContinueItem(m, m.id, r)
        }
        for (s in if (Settings.sectionShown("tv")) data.shows else emptyList()) {
            val eps = s.ordered
            var bestTime = 0L
            var bestIdx = -1
            eps.forEachIndexed { i, e ->
                val t = Playback.lastActivity(e.id)
                if (t > bestTime) { bestTime = t; bestIdx = i }
            }
            if (bestIdx < 0 || Playback.hiddenAt(s.id) >= bestTime) continue
            val last = eps[bestIdx]
            val target = if (Playback.resume(last.id) != null) last
            else eps.drop(bestIdx + 1).firstOrNull { it.season != 0 && !Playback.isWatched(it.id) } ?: continue
            out += bestTime to ContinueItem(EpisodeRef(s, target), target.id, Playback.resume(target.id))
        }
        return out.sortedByDescending { it.first }.map { it.second }.take(limit)
    }

    /** First unwatched episode after the last one you watched (or the first episode). */
    fun nextUp(show: Show): Episode? {
        val eps = show.ordered
        eps.firstOrNull { Playback.resume(it.id) != null }?.let { inProgress ->
            val latest = eps.filter { Playback.resume(it.id) != null }.maxByOrNull { Playback.resume(it.id)!!.time }
            return latest ?: inProgress
        }
        val lastWatched = eps.indices.filter { Playback.isWatched(eps[it].id) }.maxByOrNull { Playback.watchedAt(eps[it].id) }
        if (lastWatched != null) {
            eps.drop(lastWatched + 1).firstOrNull { !Playback.isWatched(it.id) }?.let { return it }
        }
        return eps.firstOrNull { !Playback.isWatched(it.id) && it.season != 0 } ?: eps.firstOrNull()
    }

    fun unwatchedCount(show: Show): Int = show.episodes.count { !Playback.isWatched(it.id) }

    // Each name is cleaned up once and remembered (search compares tens of thousands of names).
    private val MARKS = Regex("\\p{M}+")
    private val plain = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun normalize(s: String) = plain.getOrPut(s) { Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase() }

    /** Builds the people list for Search in the background, so the first search doesn't wait for it. */
    fun warmSearch() {
        scope.launch { runCatching { peopleIndex() } }
    }

    /** The Movies grid in the chosen order ([Settings.movieSort]). */
    /**
     * The Movies grid: only the chosen genres (if any), in the chosen order and direction
     * (Settings). Movies with no year, genre, rating or watch date go last either way.
     */
    fun sortedMovies(sort: MovieSort = MovieSort.current, descending: Boolean = Settings.movieSortDescending): List<Movie> {
        val genres = activeGenres()
        val list = if (genres.isEmpty()) data.movies else data.movies.filter { m -> m.genres.any { it in genres } }
        val byTitle = compareBy<Movie> { it.sortTitle }
        fun <T : Comparable<T>> by(key: (Movie) -> T?): Comparator<Movie> = Comparator<Movie> { a, b ->
            val x = key(a)
            val y = key(b)
            when {
                x == null && y == null -> 0
                x == null -> 1
                y == null -> -1
                descending -> y.compareTo(x)
                else -> x.compareTo(y)
            }
        }.then(byTitle)
        return when (sort) {
            MovieSort.TITLE -> list.sortedWith(if (descending) byTitle.reversed() else byTitle)
            MovieSort.YEAR -> list.sortedWith(by { it.year })
            MovieSort.GENRE -> list.sortedWith(by { it.genres.firstOrNull() })
            MovieSort.RATING -> list.sortedWith(by { Playback.rating(it.id).takeIf { r -> r > 0 } })
            MovieSort.WATCHED -> list.sortedWith(by { Playback.lastActivity(it.id).takeIf { t -> t > 0 } })
        }
    }

    /**
     * The genres the Movies grid is limited to (☰ → Show genres…). A chosen genre that no movie has any
     * more (its .nfo was corrected) doesn't count: it would leave the grid empty, with no movie to
     * press ☰ on to change it back.
     */
    fun activeGenres(): Set<String> {
        val chosen = Settings.movieGenres
        if (chosen.isEmpty()) return chosen
        return chosen.filterTo(HashSet()) { g -> data.movies.any { g in it.genres } }
    }

    /** Every movie genre with how many movies have it, by name. */
    fun movieGenres(): List<Pair<String, Int>> =
        data.movies.flatMap { it.genres }.groupingBy { it }.eachCount().toList().sortedBy { it.first.lowercase() }
}

/** Orders for the Movies grid (☰ → Sort movies by…). */
enum class MovieSort(val label: String, private val up: String, private val down: String) {
    TITLE("Title", "A to Z", "Z to A"),
    YEAR("Year", "oldest first", "newest first"),
    GENRE("Genre", "A to Z", "Z to A"),
    RATING("Your rating", "lowest first", "best first"),
    WATCHED("Date watched", "earliest first", "latest first");

    /** "ascending" / "descending" in words that fit this order. */
    fun direction(descending: Boolean) = if (descending) down else up

    companion object {
        val current: MovieSort get() = values().firstOrNull { it.name == Settings.movieSort } ?: TITLE

        /** "Year, newest first" */
        val currentLabel: String get() = "${current.label}, ${current.direction(Settings.movieSortDescending)}"
    }
}

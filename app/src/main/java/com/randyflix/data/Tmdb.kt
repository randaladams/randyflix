package com.randyflix.data

import com.randyflix.Settings
import com.randyflix.smb.Smb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * Movie details from TMDB (themoviedb.org), looked up by hand from ☰ → Look up on TMDB.
 *
 * The API key is the first line of `tmdb.txt` in the RandyFlix folder (a v3 "API Key" or the
 * longer v4 "API Read Access Token"); it's never in the app or the repo. What the person picks is
 * saved next to the movie the way tinyMediaManager does it, so every device sees it and the
 * scanner needs no changes: the .nfo (an existing one is updated, keeping its video/audio info),
 * `<video>-poster.jpg` and `<video>-fanart.jpg`.
 */
object Tmdb {
    data class Match(val id: Int, val title: String, val year: Int?, val overview: String?)

    data class Person(val name: String, val role: String?, val thumb: String?)

    data class Details(
        val id: Int,
        val imdbId: String?,
        val title: String,
        val originalTitle: String?,
        val year: Int?,
        val premiered: String?,
        val plot: String?,
        val tagline: String?,
        val runtime: Int?,
        val rating: Double?,
        val votes: Int?,
        val mpaa: String?,
        val genres: List<String>,
        val studios: List<String>,
        val countries: List<String>,
        val collection: String?,
        val directors: List<String>,
        val writers: List<String>,
        val cast: List<Person>,
        val poster: String?,     // image URLs
        val fanart: String?,
    )

    enum class Part { DETAILS, POSTER, FANART }

    private const val API = "https://api.themoviedb.org/3"
    private const val IMG = "https://image.tmdb.org/t/p/"
    private val IMDB_ID = Regex("""tt\d{7,9}""")

    @Volatile
    private var key: String? = null

    /** Whether tmdb.txt had a key at the last check (Settings → About). */
    val hasKey: Boolean get() = !key.isNullOrBlank()

    /** Re-reads tmdb.txt. Returns the key, or null if there isn't one. */
    suspend fun loadKey(): String? = withContext(Dispatchers.IO) {
        val folder = Settings.appFolder
        key = if (folder.isBlank()) null else runCatching {
            Smb.readBytes("$folder/tmdb.txt").toString(Charsets.UTF_8).removePrefix("\uFEFF")
                .lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
        }.getOrNull()
        key
    }

    // ---- looking up

    /**
     * Likely matches for [movie]: by its IMDb or TMDB ID first (from its .nfo or the Pi's IMDb
     * data), then a title search ([query], default the movie's title and year).
     */
    suspend fun matches(movie: Movie?, query: String, year: Int?): List<Match> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<Int, Match>()
        if (movie != null) {
            val ids = idsOf(movie)
            ids.tmdb?.let { id -> runCatching { details(id) }.getOrNull()?.let { out[it.id] = Match(it.id, it.title, it.year, it.plot) } }
            ids.imdb?.let { tt ->
                runCatching {
                    val a = get("$API/find/$tt?external_source=imdb_id&language=en-US").optJSONArray("movie_results")
                    a?.let { parseMatches(it) }?.forEach { out.putIfAbsent(it.id, it) }
                }
            }
        }
        fun search(y: Int?): List<Match> {
            val q = URLEncoder.encode(query, "UTF-8")
            val url = "$API/search/movie?query=$q&include_adult=false&language=en-US" + (y?.let { "&year=$it" } ?: "")
            return parseMatches(get(url).optJSONArray("results") ?: JSONArray())
        }
        var found = search(year)
        if (found.isEmpty() && year != null) found = search(null)
        found.forEach { out.putIfAbsent(it.id, it) }
        out.values.take(20)
    }

    private fun parseMatches(a: JSONArray): List<Match> = (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        Match(
            id = o.optInt("id"),
            title = o.optString("title").ifBlank { o.optString("original_title") },
            year = o.optString("release_date").take(4).toIntOrNull(),
            overview = o.optString("overview").ifBlank { null },
        ).takeIf { it.id > 0 && it.title.isNotBlank() }
    }

    suspend fun details(id: Int): Details = withContext(Dispatchers.IO) {
        val o = get("$API/movie/$id?append_to_response=credits,release_dates&language=en-US")
        val credits = o.optJSONObject("credits")
        val crew = credits?.optJSONArray("crew")
        fun crewWith(vararg jobs: String) = (0 until (crew?.length() ?: 0)).mapNotNull { i ->
            crew!!.optJSONObject(i)?.takeIf { it.optString("job") in jobs }?.optString("name")?.ifBlank { null }
        }.distinct()
        val castArr = credits?.optJSONArray("cast")
        val cast = (0 until minOf(castArr?.length() ?: 0, 20)).mapNotNull { i ->
            val c = castArr!!.optJSONObject(i) ?: return@mapNotNull null
            Person(
                name = c.optString("name").ifBlank { return@mapNotNull null },
                role = c.optString("character").ifBlank { null },
                thumb = c.optString("profile_path").ifBlank { null }?.let { IMG + "h632" + it },
            )
        }
        Details(
            id = o.optInt("id"),
            imdbId = o.optString("imdb_id").takeIf { IMDB_ID.matches(it) },
            title = o.optString("title"),
            originalTitle = o.optString("original_title").ifBlank { null },
            year = o.optString("release_date").take(4).toIntOrNull(),
            premiered = o.optString("release_date").ifBlank { null },
            plot = o.optString("overview").ifBlank { null },
            tagline = o.optString("tagline").ifBlank { null },
            runtime = o.optInt("runtime").takeIf { it > 0 },
            rating = o.optDouble("vote_average").takeIf { !it.isNaN() && it > 0 },
            votes = o.optInt("vote_count").takeIf { it > 0 },
            mpaa = usCertification(o.optJSONObject("release_dates")),
            genres = names(o.optJSONArray("genres")),
            studios = names(o.optJSONArray("production_companies")).take(3),
            countries = names(o.optJSONArray("production_countries")),
            collection = o.optJSONObject("belongs_to_collection")?.optString("name")?.ifBlank { null },
            directors = crewWith("Director"),
            writers = crewWith("Screenplay", "Writer", "Story", "Novel"),
            cast = cast,
            poster = o.optString("poster_path").ifBlank { null }?.let { IMG + "w780" + it },
            fanart = o.optString("backdrop_path").ifBlank { null }?.let { IMG + "w1280" + it },
        )
    }

    private fun names(a: JSONArray?): List<String> =
        (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it)?.optString("name")?.ifBlank { null } }

    /** The US rating (PG-13, R…) from release_dates, preferring the theatrical release. */
    private fun usCertification(o: JSONObject?): String? {
        val results = o?.optJSONArray("results") ?: return null
        for (i in 0 until results.length()) {
            val r = results.optJSONObject(i) ?: continue
            if (r.optString("iso_3166_1") != "US") continue
            val dates = r.optJSONArray("release_dates") ?: return null
            val certs = (0 until dates.length()).mapNotNull { dates.optJSONObject(it) }
                .sortedBy { if (it.optInt("type") == 3) 0 else 1 }
                .mapNotNull { it.optString("certification").trim().ifBlank { null } }
            return certs.firstOrNull()
        }
        return null
    }

    // ---- what the movie already has

    data class Ids(val imdb: String?, val tmdb: Int?)

    private fun idsOf(movie: Movie): Ids {
        var imdb = Imdb.movie(movie)?.id?.takeIf { IMDB_ID.matches(it) }
        var tmdb: Int? = null
        runCatching {
            val path = nfoPath(movie, Smb.list(movie.folder)) ?: return@runCatching
            val n = Nfo.parse(Smb.readBytes(path)) ?: return@runCatching
            n.all("uniqueid").forEach { u ->
                when (u.attrs["type"]?.lowercase()) {
                    "imdb" -> u.value?.trim()?.takeIf { IMDB_ID.matches(it) }?.let { imdb = it }
                    "tmdb" -> u.value?.trim()?.toIntOrNull()?.let { tmdb = it }
                }
            }
            if (imdb == null) n.str("imdbid")?.let { IMDB_ID.find(it)?.value }?.let { imdb = it }
            if (tmdb == null) n.str("tmdbid")?.trim()?.toIntOrNull()?.let { tmdb = it }
        }
        return Ids(imdb, tmdb)
    }

    private fun ownFolder(movie: Movie) = movie.folder.trim('/') != Settings.moviesPath.trim('/')

    private fun base(movie: Movie) = movie.id.substringAfterLast('/').substringBeforeLast('.')

    /** The .nfo the scanner reads for [movie] (same order as Scanner.buildMovie), or null. */
    private fun nfoPath(movie: Movie, files: List<com.randyflix.smb.SmbEntry>): String? {
        val names = files.filter { !it.isDir }.map { it.name }
        fun has(n: String) = names.firstOrNull { it.equals(n, ignoreCase = true) }
        val b = base(movie)
        val name = if (ownFolder(movie)) {
            has("$b.nfo") ?: has(movie.folder.substringAfterLast('/') + ".nfo") ?: has("movie.nfo")
                ?: names.firstOrNull { it.endsWith(".nfo", ignoreCase = true) }
        } else has("$b.nfo")
        return name?.let { "${movie.folder}/$it" }
    }

    // ---- saving

    /**
     * Saves the chosen [parts] of [d] next to [movie]. Returns a short description of what was
     * written. Network and share work; call off the main thread (it is a suspend function).
     */
    suspend fun save(movie: Movie, d: Details, parts: Set<Part>): List<String> = withContext(Dispatchers.IO) {
        val done = ArrayList<String>()
        val b = base(movie)
        if (Part.DETAILS in parts) {
            val existing = nfoPath(movie, Smb.list(movie.folder))
            val old = existing?.let { runCatching { Smb.readBytes(it) }.getOrNull() }
            val path = existing ?: "${movie.folder}/$b.nfo"
            Smb.writeBytes(path, buildNfo(old, d))
            done += (if (existing != null) "updated " else "wrote ") + path.substringAfterLast('/')
        }
        if (Part.POSTER in parts) {
            val url = d.poster ?: throw IOException("TMDB has no poster for this movie")
            val path = "${movie.folder}/$b-poster.jpg"
            Smb.writeBytes(path, download(url))
            done += "wrote " + path.substringAfterLast('/')
        }
        if (Part.FANART in parts) {
            val url = d.fanart ?: throw IOException("TMDB has no fan art for this movie")
            val path = "${movie.folder}/$b-fanart.jpg"
            Smb.writeBytes(path, download(url))
            done += "wrote " + path.substringAfterLast('/')
        }
        done
    }

    /** Fields this lookup owns in a .nfo; everything else (video/audio info, dates added…) is kept. */
    private val REPLACED = setOf(
        "title", "originaltitle", "sorttitle", "year", "premiered", "releasedate", "plot", "outline", "tagline",
        "runtime", "mpaa", "certification", "genre", "studio", "country", "set", "director", "credits", "actor",
        "ratings", "rating", "votes", "uniqueid", "id", "imdbid", "tmdbid", "thumb", "fanart",
    )

    private fun buildNfo(old: ByteArray?, d: Details): ByteArray {
        val factory = DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        // tinyMediaManager / Kodi "hybrid" files can have a URL after the XML; keep just the XML.
        val doc: Document = old?.let { bytes ->
            runCatching {
                val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
                val end = text.lastIndexOf("</movie>")
                val xml = if (end >= 0) text.substring(0, end + "</movie>".length) else text
                builder.parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
                    .takeIf { it.documentElement?.tagName.equals("movie", ignoreCase = true) }
            }.getOrNull()
        } ?: builder.newDocument().also { it.appendChild(it.createElement("movie")) }
        val root = doc.documentElement

        val kids = root.childNodes
        for (i in kids.length - 1 downTo 0) {
            val k = kids.item(i)
            if (k is Element && k.tagName.lowercase() in REPLACED) root.removeChild(k)
        }
        fun add(parent: Element, name: String, value: String?, vararg attrs: Pair<String, String>): Element? {
            if (value.isNullOrBlank() && attrs.isEmpty()) return null
            val e = doc.createElement(name)
            attrs.forEach { (k, v) -> e.setAttribute(k, v) }
            if (!value.isNullOrBlank()) e.textContent = value
            parent.appendChild(e)
            return e
        }
        /** An element that only holds others (<set>, <fanart>, <actor>). */
        fun box(name: String): Element = doc.createElement(name).also { root.appendChild(it) }
        add(root, "title", d.title)
        add(root, "originaltitle", d.originalTitle)
        d.rating?.let { r ->
            val ratings = doc.createElement("ratings")
            val one = doc.createElement("rating").apply {
                setAttribute("name", "themoviedb"); setAttribute("max", "10"); setAttribute("default", "true")
            }
            add(one, "value", "%.1f".format(java.util.Locale.US, r))
            add(one, "votes", d.votes?.toString())
            ratings.appendChild(one)
            root.appendChild(ratings)
        }
        add(root, "year", d.year?.toString())
        add(root, "premiered", d.premiered)
        add(root, "plot", d.plot)
        add(root, "outline", d.plot)
        add(root, "tagline", d.tagline)
        add(root, "runtime", d.runtime?.toString())
        add(root, "mpaa", d.mpaa?.let { "US:$it" })
        d.genres.forEach { add(root, "genre", it) }
        d.studios.forEach { add(root, "studio", it) }
        d.countries.forEach { add(root, "country", it) }
        d.collection?.let { c -> add(box("set"), "name", c) }
        d.directors.forEach { add(root, "director", it) }
        d.writers.forEach { add(root, "credits", it) }
        add(root, "uniqueid", d.id.toString(), "type" to "tmdb", "default" to (if (d.imdbId == null) "true" else "false"))
        d.imdbId?.let { add(root, "uniqueid", it, "type" to "imdb", "default" to "true") }
        add(root, "tmdbid", d.id.toString())
        d.imdbId?.let { add(root, "imdbid", it) }
        d.poster?.let { add(root, "thumb", it, "aspect" to "poster") }
        d.fanart?.let { f -> add(box("fanart"), "thumb", f) }
        d.cast.forEachIndexed { i, p ->
            val a = box("actor")
            add(a, "name", p.name)
            add(a, "role", p.role)
            add(a, "order", i.toString())
            add(a, "thumb", p.thumb)
        }

        val out = ByteArrayOutputStream()
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.INDENT, "yes")
            setOutputProperty(OutputKeys.STANDALONE, "yes")
            runCatching { setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2") }
        }.transform(DOMSource(doc), StreamResult(out))
        return out.toByteArray()
    }

    // ---- web

    private fun get(url: String): JSONObject {
        val k = key ?: throw IOException("no TMDB key (tmdb.txt in the RandyFlix folder)")
        val bearer = k.startsWith("eyJ")
        val full = if (bearer) url else url + (if ('?' in url) "&" else "?") + "api_key=" + URLEncoder.encode(k, "UTF-8")
        val c = URL(full).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Accept", "application/json")
            if (bearer) c.setRequestProperty("Authorization", "Bearer $k")
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 401) throw IOException("TMDB didn't accept the key in tmdb.txt (HTTP 401)")
            if (code !in 200..299) throw IOException("HTTP $code from TMDB: ${body.take(200)}")
            return JSONObject(body)
        } finally {
            c.disconnect()
        }
    }

    private fun download(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode} for ${url.substringAfterLast('/')}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}

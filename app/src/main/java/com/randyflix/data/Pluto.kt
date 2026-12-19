package com.randyflix.data

import android.content.Context
import android.content.SharedPreferences
import com.randyflix.CrashLog
import com.randyflix.Settings
import com.randyflix.smb.Smb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

data class PlutoEpisode(
    val id: String,              // Pluto's episode ID
    val showId: String,
    val season: Int,
    val number: Int,
    val name: String,
    val description: String?,
    val durationMs: Long,
    val thumb: String?,
) {
    /** Key for resume points and watched marks (Playback) and the player (Nav.play). */
    val key: String get() = Pluto.PREFIX + id
}

data class PlutoShow(
    val id: String,              // Pluto's series ID (or the slug from pluto.txt)
    val name: String,
    val description: String?,
    val poster: String?,
    val fanart: String?,
    val episodes: List<PlutoEpisode>,  // in watch order
)

/**
 * On-demand shows from Pluto TV (free, with Pluto's own ad breaks), shown as categories in the
 * Live TV guide. The list of shows is `pluto.txt` in the RandyFlix folder: one Pluto show page
 * link or series ID per line. The app writes it with Cheers in it the first time.
 *
 * - Episode lists are fetched from Pluto on every start and library refresh (Pluto changes them
 *   now and then), and cached on the Firestick for offline starts.
 * - Pluto's episode streams need a fresh session token, which is tied to the device asking for
 *   it, so [streamUrls] asks Pluto for one each time an episode starts.
 * - Anything that goes wrong is written to the crash log (crash-log.txt and Settings → About),
 *   with Pluto's reply, so it can be fixed.
 */
object Pluto {
    const val PREFIX = "pluto:"
    /** Guide category for one show: "pluto:<show id>". */
    const val LIST_PREFIX = "pluto:"

    private const val CHEERS = "6362d618bc198f0013349589"
    private const val DEFAULT_FILE =
        "# Pluto TV on-demand shows for RandyFlix (Live TV, category list).\n" +
            "# One show per line: its Pluto page link or series ID. Lines starting with # are ignored.\n" +
            "# Changes show up on the next start or Refresh library.\n" +
            "# Cheers: https://pluto.tv/us/shows/cheers-ptv2/\n" +
            "$CHEERS\n"

    private val HEX_ID = Regex("""\b[0-9a-f]{24}\b""")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var cache: File
    private lateinit var prefs: SharedPreferences

    @Volatile
    var shows: List<PlutoShow> = emptyList()
        private set

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    /** Why the last refresh failed, or null. */
    @Volatile
    var error: String? = null
        private set

    val episodeCount: Int get() = shows.sumOf { it.episodes.size }

    fun load(context: Context) {
        cache = File(context.filesDir, "pluto.json")
        prefs = context.getSharedPreferences("pluto", Context.MODE_PRIVATE)
        if (cache.exists()) runCatching { shows = decode(cache.readText()) }
        _version.update { it + 1 }
    }

    fun show(id: String?): PlutoShow? = shows.firstOrNull { it.id == id }

    /** The episode for a [PlutoEpisode.key], with its show. */
    fun episode(key: String?): Pair<PlutoShow, PlutoEpisode>? {
        if (key == null || !key.startsWith(PREFIX)) return null
        val id = key.removePrefix(PREFIX)
        for (s in shows) s.episodes.firstOrNull { it.id == id }?.let { return s to it }
        return null
    }

    /** The episode after [key] in its show, or null at the end. */
    fun next(key: String): PlutoEpisode? {
        val (show, ep) = episode(key) ?: return null
        val i = show.episodes.indexOf(ep)
        return show.episodes.getOrNull(i + 1)
    }

    /** Where to start in a show: the first episode that's in progress or not watched yet. */
    fun upNext(show: PlutoShow): Int {
        val i = show.episodes.indexOfFirst { !Playback.isWatched(it.key) }
        return if (i < 0) 0 else i
    }

    // ---- refresh

    /** Re-reads pluto.txt and fetches each show's episodes. Called with LiveTv.refresh. */
    fun refresh() {
        scope.launch {
            val folder = Settings.appFolder
            if (folder.isBlank()) return@launch
            val path = "$folder/pluto.txt"
            val text = try {
                Smb.readBytes(path).toString(Charsets.UTF_8)
            } catch (e: Exception) {
                if (!Scanner.isNotFound(e)) {
                    error = "pluto.txt: ${Scanner.describe(e)}"
                    return@launch   // share unreachable: keep the cached shows
                }
                // First time: write the file with Cheers in it, so it can be edited from a computer.
                runCatching { Smb.writeBytes(path, DEFAULT_FILE.toByteArray()) }
                DEFAULT_FILE
            }
            val ids = parseList(text)
            val old = shows.associateBy { it.id }
            val out = ArrayList<PlutoShow>()
            val problems = ArrayList<String>()
            for (id in ids) {
                try {
                    out += fetchShow(id)
                } catch (e: Exception) {
                    problems += "$id: ${e.message ?: e.javaClass.simpleName}"
                    old[id]?.let { out += it }   // keep what we had
                }
            }
            error = problems.takeIf { it.isNotEmpty() }?.joinToString("\n")
            if (problems.isNotEmpty()) noteOnce("Pluto TV: couldn't get the episode list", problems.joinToString("\n"))
            else prefs.edit().remove("last_note").apply()
            publish(out)
        }
    }

    /** Series IDs (or slugs) from pluto.txt, in file order. */
    fun parseList(text: String): List<String> =
        text.removePrefix("\uFEFF").lineSequence()
            .map { it.substringBefore(" #").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                HEX_ID.find(line.lowercase())?.value
                    ?: line.trimEnd('/').substringAfterLast("/shows/", "").substringBefore('/').takeIf { it.isNotBlank() }
                    ?: line.takeIf { !it.contains('/') && !it.contains(' ') }
            }
            .distinct()
            .toList()

    private fun fetchShow(id: String): PlutoShow {
        val enc = URLEncoder.encode(id, "UTF-8")
        val tries = ArrayList<String>()
        // 1. The public list the playlist was built from.
        try {
            return parseShow(id, JSONObject(get("https://api.pluto.tv/v3/vod/series/$enc/seasons?deviceType=web")))
        } catch (e: Exception) {
            tries += "v3: ${e.message}"
        }
        // 2. The newer list, which needs a session token.
        try {
            val boot = boot(null)
            val token = boot.optString("sessionToken")
            val url = "https://service-vod.clusters.pluto.tv/v4/vod/series/$enc/seasons?offset=1000&page=1"
            return parseShow(id, JSONObject(get(url, mapOf("Authorization" to "Bearer $token"))))
        } catch (e: Exception) {
            tries += "v4: ${e.message}"
        }
        // 3. Shows from Pluto's newer catalog (pages like pluto.tv/us/shows/3120169/) aren't in
        //    either list; their episodes are read from the show's pages on pluto.tv, as the
        //    website does. The episode IDs are the usual ones, so they play the same way.
        if (!HEX_ID.matches(id)) {
            try {
                return fetchFromWebsite(id)
            } catch (e: Exception) {
                tries += "website: ${e.message}"
            }
        }
        throw IOException(tries.joinToString("; "))
    }

    private val NEXT_DATA = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    /** The page's built-in data (Next.js) and its cached queries, by query name. */
    private fun websiteQueries(url: String): Map<String, JSONObject> {
        val html = get(url, mapOf("Accept" to "text/html"))
        val json = NEXT_DATA.find(html)?.groupValues?.get(1) ?: throw IOException("no page data at $url")
        val qs = JSONObject(json).getJSONObject("props").getJSONObject("pageProps")
            .getJSONObject("dehydratedState").getJSONArray("queries")
        val out = HashMap<String, JSONObject>()
        for (i in 0 until qs.length()) {
            val q = qs.getJSONObject(i)
            val name = q.optJSONArray("queryKey")?.optString(0) ?: continue
            q.optJSONObject("state")?.optJSONObject("data")?.let { out[name] = it }
        }
        return out
    }

    private fun fetchFromWebsite(slug: String): PlutoShow {
        val base = "https://pluto.tv/us/shows/" + URLEncoder.encode(slug, "UTF-8")
        val first = websiteQueries("$base/")
        val show = first["show-home"]?.optJSONObject("showHome")?.optJSONObject("show")
            ?: throw IOException("no show on the page")
        fun seasonOf(q: Map<String, JSONObject>): JSONObject? =
            q["full-episodes-pagination"]?.optJSONArray("pages")?.optJSONObject(0)?.optJSONObject("fullEpisodes")
        val firstSeason = seasonOf(first) ?: throw IOException("no episode list on the page")
        val nums = firstSeason.optJSONArray("availableSeasonNums")?.let { a -> (0 until a.length()).map { a.optString(it) } }
            ?: show.optJSONArray("seasons")?.let { a -> (0 until a.length()).map { a.optJSONObject(it).optString("seasonNum") } }
            ?: emptyList()
        val showId = show.optString("id").ifBlank { slug }
        // Season pages need the show's name in the address, not its number (pluto.tv/us/shows/3120169/).
        val seasonsBase = "https://pluto.tv/us/shows/" + URLEncoder.encode(show.optString("slug").ifBlank { slug }, "UTF-8")
        val eps = LinkedHashMap<String, PlutoEpisode>()
        fun add(season: JSONObject) {
            val list = season.optJSONArray("episodes") ?: return
            for (j in 0 until list.length()) {
                val e = list.optJSONObject(j) ?: continue
                val eid = e.optString("contentId")
                if (!HEX_ID.matches(eid) || e.optString("status", "AVAILABLE") != "AVAILABLE") continue
                val seasonNo = e.optString("seasonNum").toIntOrNull() ?: 0
                var epNo = e.optString("episodeNum").toIntOrNull() ?: (j + 1)
                if (seasonNo > 0 && epNo / 100 == seasonNo && epNo % 100 > 0) epNo %= 100   // "S1 E101" -> E1
                eps[eid] = PlutoEpisode(
                    id = eid,
                    showId = showId,
                    season = seasonNo,
                    number = epNo,
                    name = e.optString("title").ifBlank { e.optString("label") }.ifBlank { "Episode ${j + 1}" },
                    description = e.optString("description").ifBlank { null },
                    durationMs = e.optLong("duration", 0L) * 1000,
                    thumb = e.optString("thumb").ifBlank { null }?.replace("/w300-", "/w640-"),
                )
            }
        }
        add(firstSeason)
        val have = eps.values.map { it.season.toString() }.toSet()
        for (n in nums) {
            if (n in have) continue
            try {
                seasonOf(websiteQueries("$seasonsBase/season/$n/"))?.let { add(it) }
            } catch (e: Exception) {
                throw IOException("season $n: ${e.message}")
            }
        }
        if (eps.isEmpty()) throw IOException("no episodes on the show's pages")
        val art = show.optJSONObject("showAssets")?.optString("filepath_video_endcard_show_image")?.ifBlank { null }
        return PlutoShow(
            id = slug,
            name = show.optString("title").ifBlank { slug },
            description = show.optString("description").ifBlank { null },
            poster = art,
            fanart = art,
            episodes = eps.values.sortedWith(compareBy({ it.season }, { it.number })),
        )
    }

    private fun parseShow(requested: String, o: JSONObject): PlutoShow {
        val showId = o.optString("_id").ifBlank { o.optString("id") }.ifBlank { requested }
        val eps = ArrayList<PlutoEpisode>()
        val seasons = o.optJSONArray("seasons") ?: JSONArray()
        for (i in 0 until seasons.length()) {
            val s = seasons.optJSONObject(i) ?: continue
            val seasonNo = s.optInt("number", i + 1)
            val list = s.optJSONArray("episodes") ?: continue
            for (j in 0 until list.length()) {
                val e = list.optJSONObject(j) ?: continue
                val eid = e.optString("_id").ifBlank { e.optString("id") }
                if (eid.isBlank()) continue
                eps += PlutoEpisode(
                    id = eid,
                    showId = showId,
                    season = e.optInt("season", seasonNo).takeIf { it > 0 } ?: seasonNo,
                    number = e.optInt("number", j + 1),
                    name = e.optString("name").ifBlank { "Episode ${j + 1}" },
                    description = e.optString("description").ifBlank { e.optString("summary") }.ifBlank { null },
                    durationMs = e.optLong("duration", 0L).let { if (it in 1L..86_400L) it * 1000 else it },
                    thumb = image(e, "16:9") ?: e.optJSONObject("thumbnail")?.optString("path")?.ifBlank { null }
                        ?: "https://images.pluto.tv/episodes/$eid/screenshot16_9.jpg",
                )
            }
        }
        if (eps.isEmpty()) throw IOException("no episodes in Pluto's reply (${o.toString().take(200)})")
        eps.sortWith(compareBy({ it.season }, { it.number }))
        return PlutoShow(
            id = requested,
            name = o.optString("name").ifBlank { requested },
            description = o.optString("description").ifBlank { o.optString("summary") }.ifBlank { null },
            poster = image(o, "347:500") ?: "https://images.pluto.tv/series/$showId/poster.jpg",
            fanart = image(o, "16:9") ?: o.optJSONObject("featuredImage")?.optString("path")?.ifBlank { null },
            episodes = eps,
        )
    }

    /** The cover with this aspect ratio, from Pluto's "covers" list. */
    private fun image(o: JSONObject, aspect: String): String? {
        val covers = o.optJSONArray("covers") ?: return null
        for (i in 0 until covers.length()) {
            val c = covers.optJSONObject(i) ?: continue
            if (c.optString("aspectRatio") == aspect) c.optString("url").ifBlank { null }?.let { return it }
        }
        return null
    }

    private fun publish(list: List<PlutoShow>) {
        if (list == shows) return
        shows = list
        runCatching { cache.writeText(encode(list)) }
        _version.update { it + 1 }
    }

    // ---- playing

    /**
     * Ways to play [ep], most likely first. Asks Pluto for a session (like its own web player) and
     * builds the stream address from it. The player tries them in order; if all fail it calls
     * [reportFailure]. Runs the network call off the main thread.
     */
    suspend fun streamUrls(ep: PlutoEpisode): List<String> = withContext(Dispatchers.IO) {
        val boot = try {
            boot(ep.id)
        } catch (e: Exception) {
            CrashLog.note("Pluto TV: couldn't start a session", "${ep.name} (${ep.id})\n${e.message}")
            throw e
        }
        val token = boot.optString("sessionToken")
        val params = boot.optString("stitcherParams")
        val stitcher = boot.optJSONObject("servers")?.optString("stitcher")?.trimEnd('/')?.ifBlank { null }
            ?: "https://cfd-v4-service-channel-stitcher-use1-1.prd.pluto.tv"
        lastServers = boot.optJSONObject("servers")?.toString()?.take(600)
        val query = listOf(params, "jwt=$token", "masterJWTPassthrough=true").filter { it.isNotBlank() }.joinToString("&")
        listOf(
            "$stitcher/v2/stitch/hls/episode/${ep.id}/master.m3u8?$query",
            "$stitcher/stitch/hls/episode/${ep.id}/master.m3u8?$query",
            "https://service-stitcher.clusters.pluto.tv/v2/stitch/hls/episode/${ep.id}/master.m3u8?$query",
        ).distinct()
    }

    @Volatile
    private var lastServers: String? = null

    /** Writes what was tried and what Pluto said to the crash log, for fixing. */
    fun reportFailure(ep: PlutoEpisode, attempts: List<String>) {
        val detail = buildString {
            appendLine("${ep.name} (${ep.id})")
            lastServers?.let { appendLine("servers: $it") }
            attempts.forEach { appendLine(it) }
        }
        CrashLog.note("Pluto TV: episode wouldn't play", detail.trimEnd())
    }

    /** Hides the session token in addresses written to the log. */
    fun redact(url: String): String = url.replace(Regex("""jwt=[^&]+"""), "jwt=…").take(400)

    /** Pluto's session start: servers, stitcherParams and a sessionToken (good for hours). */
    private fun boot(episodeId: String?): JSONObject {
        val q = StringBuilder("appName=web&appVersion=9.0.0&deviceVersion=120.0.0&deviceModel=web&deviceMake=chrome")
            .append("&deviceType=web&clientID=").append(clientId()).append("&clientModelNumber=1.0.0")
        if (episodeId != null) q.append("&episodeId=").append(episodeId)
        val o = JSONObject(get("https://boot.pluto.tv/v4/start?$q"))
        if (o.optString("sessionToken").isBlank()) throw IOException("no session token in Pluto's reply (${o.toString().take(300)})")
        return o
    }

    /** One ID per install, the way a browser keeps one. */
    private fun clientId(): String =
        prefs.getString("client_id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("client_id", it).apply() }

    private fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Origin", "https://pluto.tv")
            c.setRequestProperty("Referer", "https://pluto.tv/")
            c.setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP $code from ${url.substringBefore('?')}: ${body.take(300)}")
            return body
        } finally {
            c.disconnect()
        }
    }

    /** Logs a refresh problem once, not on every start while it lasts. */
    private fun noteOnce(title: String, detail: String) {
        val key = (title + detail).hashCode().toString()
        if (prefs.getString("last_note", null) == key) return
        prefs.edit().putString("last_note", key).apply()
        CrashLog.note(title, detail)
    }

    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 7.1.2) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

    // ---- cache

    private fun encode(list: List<PlutoShow>): String = JSONArray().apply {
        list.forEach { s ->
            put(JSONObject().apply {
                put("id", s.id); put("name", s.name); putOpt("desc", s.description)
                putOpt("poster", s.poster); putOpt("fanart", s.fanart)
                put("eps", JSONArray().apply {
                    s.episodes.forEach { e ->
                        put(JSONObject().apply {
                            put("id", e.id); put("show", e.showId); put("s", e.season); put("e", e.number)
                            put("name", e.name); putOpt("desc", e.description); put("ms", e.durationMs); putOpt("thumb", e.thumb)
                        })
                    }
                })
            })
        }
    }.toString()

    private fun decode(text: String): List<PlutoShow> {
        val a = JSONArray(text)
        return (0 until a.length()).map { i ->
            val s = a.getJSONObject(i)
            val eps = s.getJSONArray("eps")
            PlutoShow(
                id = s.getString("id"), name = s.getString("name"), description = s.opt("desc") as? String,
                poster = s.opt("poster") as? String, fanart = s.opt("fanart") as? String,
                episodes = (0 until eps.length()).map { j ->
                    val e = eps.getJSONObject(j)
                    PlutoEpisode(
                        id = e.getString("id"), showId = e.getString("show"), season = e.getInt("s"), number = e.getInt("e"),
                        name = e.getString("name"), description = e.opt("desc") as? String,
                        durationMs = e.optLong("ms", 0L), thumb = e.opt("thumb") as? String,
                    )
                },
            )
        }
    }
}

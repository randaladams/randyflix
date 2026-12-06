package com.randyflix.data

import android.content.Context
import com.randyflix.Settings
import com.randyflix.smb.Smb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * IMDb details for the library, from imdb.json in the RandyFlix folder. The Pi makes that file
 * each week from IMDb's free datasets (pi/imdb_update.py), keyed by each movie's and show's
 * folder name. Kept on the Firestick too, so it's there before the share has been read.
 */
object Imdb {
    class Info(
        val id: String,
        val title: String,
        val year: Int?,
        val type: String?,
        val rating: Double?,
        val votes: Int?,
        val genres: List<String>,
        val runtime: Int?,
        val directors: List<String>,
        val writers: List<String>,
        /** Actor and the part they play (may be blank). */
        val cast: List<Pair<String, String>>,
    ) {
        val url: String get() = "https://www.imdb.com/title/$id/"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var cache: File

    @Volatile private var movies: Map<String, Info> = emptyMap()
    @Volatile private var shows: Map<String, Info> = emptyMap()

    /** When the Pi last made imdb.json ("2026-11-30T03:15"), or null. */
    @Volatile var updated: String? = null
        private set

    fun load(context: Context) {
        cache = File(context.filesDir, "imdb.json")
        scope.launch { runCatching { if (cache.exists()) parse(cache.readText()) } }
    }

    /** Re-reads imdb.json from the share (start-up and library refresh). */
    fun refresh() {
        val folder = Settings.appFolder
        if (folder.isBlank()) return
        scope.launch {
            runCatching {
                val text = Smb.readBytes("$folder/imdb.json").toString(Charsets.UTF_8)
                parse(text)
                cache.writeText(text)
            }
        }
    }

    fun movie(m: Movie): Info? = movies[m.folder.substringAfterLast('/')]
    fun show(s: Show): Info? = shows[s.id.substringAfterLast('/')]

    val count: Int get() = movies.size + shows.size

    private fun parse(text: String) {
        val o = JSONObject(text)
        movies = section(o.optJSONObject("movies"))
        shows = section(o.optJSONObject("shows"))
        updated = o.optString("updated").ifEmpty { null }
        Library.warmSearch()   // the people list for Search includes IMDb names
    }

    private fun section(o: JSONObject?): Map<String, Info> {
        if (o == null) return emptyMap()
        val out = HashMap<String, Info>(o.length() * 2)
        for (key in o.keys()) {
            val e = o.getJSONObject(key)
            out[key] = Info(
                id = e.getString("id"),
                title = e.optString("title"),
                year = if (e.isNull("year")) null else e.optInt("year"),
                type = e.optString("type").ifEmpty { null },
                rating = if (e.isNull("rating")) null else e.optDouble("rating"),
                votes = if (e.isNull("votes")) null else e.optInt("votes"),
                genres = strings(e.optJSONArray("genres")),
                runtime = if (e.isNull("runtime")) null else e.optInt("runtime"),
                directors = strings(e.optJSONArray("directors")),
                writers = strings(e.optJSONArray("writers")),
                cast = e.optJSONArray("cast")?.let { a ->
                    (0 until a.length()).map { i -> a.getJSONArray(i).let { it.getString(0) to it.optString(1) } }
                } ?: emptyList(),
            )
        }
        return out
    }

    private fun strings(a: JSONArray?): List<String> = a?.let { (0 until it.length()).map { i -> it.getString(i) } } ?: emptyList()
}

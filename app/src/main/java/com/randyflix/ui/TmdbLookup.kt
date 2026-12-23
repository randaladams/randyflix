package com.randyflix.ui

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.randyflix.CrashLog
import com.randyflix.Settings
import com.randyflix.data.Library
import com.randyflix.data.Movie
import com.randyflix.data.Tmdb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ☰ on a movie → Look up on TMDB: pick the right match (by IMDb/TMDB ID first, then a title search,
 * or search for another title), then choose what to save: details, poster, fan art. Saved files go
 * next to the movie (see [Tmdb.save]) and the movie is re-read.
 */
object TmdbLookup {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun start(activity: Activity, movie: Movie) {
        busy(activity, "Checking for your TMDB key…") { done ->
            scope.launch {
                val key = runCatching { Tmdb.loadKey() }.getOrNull()
                done()
                if (!alive(activity)) return@launch
                if (key.isNullOrBlank()) noKey(activity) else search(activity, movie, movie.title, movie.year)
            }
        }
    }

    private fun noKey(activity: Activity) {
        AlertDialog.Builder(activity)
            .setTitle("No TMDB key yet")
            .setMessage(
                "Put your TMDB API key (or API Read Access Token) on the first line of a text file named " +
                    "tmdb.txt in the RandyFlix folder:\n\n\\\\${Settings.host}\\${Settings.appFolder.replace('/', '\\')}\\tmdb.txt\n\n" +
                    "You'll find it at themoviedb.org → Settings → API. Then try again."
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun search(activity: Activity, movie: Movie, query: String, year: Int?) {
        busy(activity, "Searching TMDB for “$query”…") { done ->
            scope.launch {
                val result = runCatching { Tmdb.matches(movie.takeIf { query == movie.title }, query, year) }
                done()
                if (!alive(activity)) return@launch
                result.onFailure { return@launch failed(activity, "Couldn't search TMDB", it) }
                val list = result.getOrThrow()
                val labels = list.map { m ->
                    listOfNotNull(
                        m.title + (m.year?.let { " ($it)" } ?: ""),
                        m.overview?.let { if (it.length > 110) it.take(107).trimEnd() + "…" else it },
                    ).joinToString("\n")
                } + "Search for another title…"
                AlertDialog.Builder(activity)
                    .setTitle(if (list.isEmpty()) "Nothing on TMDB for “$query”" else "Which is “${movie.title}”?")
                    .setItems(labels.toTypedArray()) { _, i ->
                        if (i == list.size) askTitle(activity, movie, query, year)
                        else fetch(activity, movie, list[i].id)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    /** Type another title; a year at the end ("Aliens 1986") narrows the search. */
    private fun askTitle(activity: Activity, movie: Movie, query: String, year: Int?) {
        val field = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setText(query + (year?.let { " $it" } ?: ""))
            setSelection(text.length)
            hint = "Title, optionally followed by the year"
        }
        val pad = Format.dp(activity, 20)
        val box = LinearLayout(activity).apply { setPadding(pad, pad / 2, pad, 0); addView(field) }
        AlertDialog.Builder(activity)
            .setTitle("Search TMDB")
            .setView(box)
            .setPositiveButton("Search") { _, _ ->
                val text = field.text.toString().trim()
                if (text.isEmpty()) return@setPositiveButton
                val m = Regex("""^(.*?)\s*\(?((?:19|20)\d\d)\)?$""").find(text)
                if (m != null && m.groupValues[1].isNotBlank()) search(activity, movie, m.groupValues[1], m.groupValues[2].toInt())
                else search(activity, movie, text, null)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun fetch(activity: Activity, movie: Movie, id: Int) {
        busy(activity, "Getting the details from TMDB…") { done ->
            scope.launch {
                val result = runCatching { Tmdb.details(id) }
                done()
                if (!alive(activity)) return@launch
                result.onFailure { return@launch failed(activity, "Couldn't get the details from TMDB", it) }
                choose(activity, movie, result.getOrThrow())
            }
        }
    }

    /** What to save, each marked as replacing what's there or filling a gap. */
    private fun choose(activity: Activity, movie: Movie, d: Tmdb.Details) {
        val parts = ArrayList<Tmdb.Part>()
        val labels = ArrayList<String>()
        fun state(has: Boolean) = if (has) "replaces what's there" else "none now"
        parts += Tmdb.Part.DETAILS
        labels += "Details: plot, cast, genres, rating, runtime (${state(movie.plot != null || movie.people.isNotEmpty())})"
        if (d.poster != null) {
            parts += Tmdb.Part.POSTER
            labels += "Poster (${state(movie.poster?.startsWith("http") == false)})"
        }
        if (d.fanart != null) {
            parts += Tmdb.Part.FANART
            labels += "Fan art (${state(movie.fanart?.startsWith("http") == false)})"
        }
        val checked = BooleanArray(parts.size) { true }
        val title = d.title + (d.year?.let { " ($it)" } ?: "")
        AlertDialog.Builder(activity)
            .setTitle("Save from TMDB: $title")
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("Save") { _, _ ->
                val chosen = parts.filterIndexed { i, _ -> checked[i] }.toSet()
                if (chosen.isNotEmpty()) save(activity, movie, d, chosen)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun save(activity: Activity, movie: Movie, d: Tmdb.Details, parts: Set<Tmdb.Part>) {
        busy(activity, "Saving to the share…") { done ->
            scope.launch {
                val result = runCatching { Tmdb.save(movie, d, parts) }
                done()
                result.onSuccess {
                    // Old pictures stay cached under the same path otherwise.
                    val ctx = activity.applicationContext
                    listOf(movie.poster, movie.fanart).forEach { ImageLoader.forget(ctx, it) }
                    val base = movie.id.substringBeforeLast('.')
                    ImageLoader.forget(ctx, "$base-poster.jpg")
                    ImageLoader.forget(ctx, "$base-fanart.jpg")
                    Library.rescanMovie(movie)
                    if (alive(activity)) Toast.makeText(activity, "Saved from TMDB. Updating the library…", Toast.LENGTH_LONG).show()
                }
                result.onFailure {
                    CrashLog.note("TMDB: couldn't save ${movie.title}", "${movie.folder}\n${it.message ?: it.javaClass.simpleName}")
                    if (alive(activity)) failed(activity, "Couldn't save to the share", it)
                }
            }
        }
    }

    // ---- helpers

    /** A "please wait" dialog while [work] runs; [work] calls done() to close it. */
    private fun busy(activity: Activity, message: String, work: (done: () -> Unit) -> Unit) {
        val dialog = AlertDialog.Builder(activity).setMessage(message).setCancelable(false).show()
        work { runCatching { if (dialog.isShowing) dialog.dismiss() } }
    }

    private fun failed(activity: Activity, title: String, e: Throwable) {
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(e.message ?: e.javaClass.simpleName)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun alive(activity: Activity) = !activity.isFinishing && !activity.isDestroyed
}

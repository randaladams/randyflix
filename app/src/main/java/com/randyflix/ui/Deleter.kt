package com.randyflix.ui

import android.app.AlertDialog
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.randyflix.Settings
import com.randyflix.data.Album
import com.randyflix.data.EpisodeRef
import com.randyflix.data.Library
import com.randyflix.data.Movie
import com.randyflix.data.MusicLibrary
import com.randyflix.data.Scanner
import com.randyflix.data.Show
import com.randyflix.data.Track
import com.randyflix.smb.Smb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Deleting a movie, show, episode, song or album. Made hard on purpose: it's off until a PIN is
 * set (Settings → Deleting), every delete asks for the PIN, then shows exactly what will go with
 * Cancel highlighted. Nothing is erased: the files are moved to a _deleted folder at the top of
 * the same share (RandyFlix skips folders starting with _), so a mistake can be undone from a
 * computer, and the folder emptied there when you're sure.
 */
object Deleter {
    val enabled: Boolean get() = Settings.deletingOn

    fun movie(activity: FragmentActivity, m: Movie, done: () -> Unit = {}) = run(activity, "the movie \"${m.title}\"", done,
        paths = {
            // Its own folder if it has one; a movie loose at the top of the share takes just its files.
            if (m.folder.contains('/')) listOf(m.folder)
            else m.files.flatMap { companions(it.path) }.distinct()
        },
        afterwards = { Library.forgetMovie(m.id) })

    fun show(activity: FragmentActivity, s: Show, done: () -> Unit = {}) = run(activity, "the whole show \"${s.title}\" (every season)", done,
        paths = { listOf(s.id) },
        afterwards = { Library.forgetShow(s.id) })

    fun episode(activity: FragmentActivity, ref: EpisodeRef, done: () -> Unit = {}) =
        run(activity, "${ref.show.title} ${Format.episodeCode(ref.episode.season, ref.episode.episode)} \"${ref.episode.title}\"", done,
            paths = { companions(ref.episode.id) },
            afterwards = { Library.forgetEpisode(ref.show.id, ref.episode.id) })

    fun song(activity: FragmentActivity, t: Track, done: () -> Unit = {}) = run(activity, "the song \"${t.title}\" by ${t.artist}", done,
        paths = { listOf(t.id) },
        afterwards = { MusicLibrary.forgetTracks(setOf(t.id)) })

    fun album(activity: FragmentActivity, al: Album, done: () -> Unit = {}) = run(activity, "the album \"${al.title}\" by ${al.artist}", done,
        paths = {
            // The album's folder when everything in it is this album; otherwise just its songs.
            val folder = al.key.substringBefore('|')
            val inFolder = MusicLibrary.data.tracks.filter { it.folder == folder }.map { it.id }.toSet()
            if (folder.contains('/') && inFolder == al.tracks.map { it.id }.toSet()) listOf(folder) else al.tracks.map { it.id }
        },
        afterwards = { MusicLibrary.forgetTracks(al.tracks.map { it.id }.toSet()) })

    /** A video and the files that go with it: "Name.mkv", "Name.nfo", "Name-thumb.jpg", "Name.en.srt"… */
    private fun companions(path: String): List<String> {
        val folder = path.substringBeforeLast('/')
        val base = path.substringAfterLast('/').substringBeforeLast('.')
        val names = Smb.list(folder).filter { !it.isDir }.map { it.name }
            .filter { it == path.substringAfterLast('/') || it.startsWith("$base.") || it.startsWith("$base-") }
        return (names.map { "$folder/$it" } + path).distinct()
    }

    private fun run(
        activity: FragmentActivity, what: String, done: () -> Unit,
        paths: () -> List<String>, afterwards: () -> Unit,
    ) {
        if (!enabled) {
            Toast.makeText(activity, "Deleting is off. Set a PIN in Settings → Deleting to turn it on.", Toast.LENGTH_LONG).show()
            return
        }
        Pin.check(activity, "PIN to delete") {
            activity.lifecycleScope.launch {
                val list = try {
                    withContext(Dispatchers.IO) { paths() }
                } catch (e: Exception) {
                    toast(activity, "Couldn't look up the files: ${Scanner.describe(e)}")
                    return@launch
                }
                confirm(activity, what, list) {
                    activity.lifecycleScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            try {
                                list.forEach { Smb.moveToDeleted(it) }
                                afterwards()
                                null
                            } catch (e: Exception) {
                                Scanner.describe(e)
                            }
                        }
                        if (result == null) {
                            toast(activity, "Deleted $what (moved to the _deleted folder)")
                            done()
                        } else toast(activity, "Couldn't delete it: $result")
                    }
                }
            }
        }
    }

    /** "Delete …?" listing what moves, with Cancel highlighted (Delete has to be chosen on purpose). */
    private fun confirm(activity: FragmentActivity, what: String, paths: List<String>, go: () -> Unit) {
        val shown = paths.take(8).joinToString("\n") { "•  $it" } + if (paths.size > 8) "\n…and ${paths.size - 8} more" else ""
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Delete $what?")
            .setMessage("This moves to the _deleted folder on its share:\n\n$shown\n\nRandyFlix won't show it any more.")
            .setPositiveButton("Cancel", null)
            .setNegativeButton("Delete") { _, _ -> go() }
            .create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus() }
        dialog.show()
    }

    private fun toast(activity: FragmentActivity, text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}

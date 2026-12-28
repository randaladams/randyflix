package com.randyflix.ui

import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.randyflix.R
import com.randyflix.Settings
import com.randyflix.Updates
import com.randyflix.data.Library
import com.randyflix.data.LiveTv
import com.randyflix.data.Backgrounds
import com.randyflix.data.M3u
import com.randyflix.data.MusicLibrary
import com.randyflix.data.ScanState
import com.randyflix.data.Scanner
import com.randyflix.smb.Smb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : TvActivity() {
    private lateinit var status: TextView
    private lateinit var clock: ClockView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        status = findViewById(R.id.status)
        Screen.background(this)
        clock = Screen.topBar(this, Tab.SETTINGS).clock

        val host = findViewById<EditText>(R.id.host)
        val movies = findViewById<EditText>(R.id.movies)
        val tv = findViewById<EditText>(R.id.tv)
        val music = findViewById<EditText>(R.id.music)
        val appFolder = findViewById<EditText>(R.id.app_folder)

        host.setText(Settings.host)
        // Phone app: a home address (used directly on the home Wi-Fi, no VPN needed) and an away
        // address (Tailscale), tried in that order.
        val away = findViewById<EditText>(R.id.away_host)
        away.setText(Settings.awayHost)
        if (com.randyflix.Device.isPhone) {
            findViewById<TextView>(R.id.host_label).text = "Home server: the Pi's address on your home Wi-Fi (e.g. 192.168.1.20)"
            findViewById<View>(R.id.away_label).visibility = View.VISIBLE
            away.visibility = View.VISIBLE
        }
        movies.setText(Settings.moviesPath)
        tv.setText(Settings.tvPath)
        music.setText(Settings.musicPath)
        appFolder.setText(Settings.appFolder)

        @Suppress("DEPRECATION")
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        findViewById<TextView>(R.id.version).text = "RandyFlix $version"
        findViewById<TextView>(R.id.about_text).text =
            "Plays the movie, TV and music library on ${Settings.host} over the network, plus Live TV and " +
                "background pictures from the RandyFlix folder (${Settings.appFolder.ifBlank { "off" }}).\n\n" +
                "Movies and TV: ${Library.data.movies.size} movies, ${Library.data.shows.size} TV shows.\n" +
                (if (MusicLibrary.isEnabled)
                    "Music (${Settings.musicPath}): ${MusicLibrary.data.tracks.size} songs, ${MusicLibrary.albums().size} albums, " +
                        "${MusicLibrary.artists().size} artists, ${MusicLibrary.playlists().size} playlists." +
                        (MusicPlayer.current.value?.let { "\nNow playing: ${it.title} · ${it.artist}" + if (MusicPlayer.isPlaying) "" else " (paused)" } ?: "")
                else "Music: off (set the Music folder under Connection).") +
                "\nTV guide: " + (if (com.randyflix.data.Schedule.count > 0)
                    "${com.randyflix.data.Schedule.count} channels with a schedule (updated ${com.randyflix.data.Schedule.updated?.replace('T', ' ') ?: "?"})"
                else com.randyflix.data.Schedule.error?.let { "couldn't read it: $it" } ?: "not loaded yet") +
                "\nIMDb info: " + (if (com.randyflix.data.Imdb.count > 0)
                    "${com.randyflix.data.Imdb.count} movies and shows (updated ${com.randyflix.data.Imdb.updated?.replace('T', ' ') ?: "?"})"
                else "none yet (made weekly on the Pi by imdb_update.py)") +
                "\nTMDB lookups (☰ on a movie): " + (if (com.randyflix.data.Tmdb.hasKey) "key found in tmdb.txt" else "no key yet (tmdb.txt in the RandyFlix folder)") +
                "\nPluto TV on demand: " + com.randyflix.data.Pluto.let { p ->
                    (if (p.shows.isNotEmpty()) p.shows.joinToString(", ") { "${it.name} (${it.episodes.size} episodes)" }
                    else "no shows yet (pluto.txt in the RandyFlix folder)") +
                        (p.error?.let { "\n  Last refresh: $it" } ?: "")
                } +
                (com.randyflix.CrashLog.lastSummary()?.let { "\n\nLast problem: $it  (details in crash-log.txt in the RandyFlix folder)" } ?: "")

        findViewById<Button>(R.id.save).setOnClickListener {
            // The app folder (playlist, backgrounds) isn't part of the library index, so changing it needs no full rescan.
            // Neither does the Server alone (e.g. "adamsnas" → its IP address): the library is
            // stored by share and folder, so the normal scan just checks for changes.
            val pathsChanged = movies.text.toString().trim('/', '\\', ' ') != Settings.moviesPath ||
                tv.text.toString().trim('/', '\\', ' ') != Settings.tvPath
            Settings.host = host.text.toString()
            if (com.randyflix.Device.isPhone) Settings.awayHost = away.text.toString()
            Settings.moviesPath = movies.text.toString()
            Settings.tvPath = tv.text.toString()
            Settings.musicPath = music.text.toString()   // a new music folder is scanned from scratch by itself
            Settings.appFolder = appFolder.text.toString()
            testConnection(scanAfter = true, full = pathsChanged)
        }
        findViewById<Button>(R.id.refresh).setOnClickListener { Library.scan(false) }
        findViewById<Button>(R.id.full).setOnClickListener { Library.scan(true) }
        findViewById<Button>(R.id.clear_images).setOnClickListener {
            ImageLoader.clearCache(this)
            status.text = "Artwork cache cleared."
        }
        findViewById<Button>(R.id.reset_lists).setOnClickListener {
            Settings.resetLists()
            status.text = "Lists reset: Movies shows every genre, A to Z; Search includes names; Live TV starts on every channel."
        }
        val intro = findViewById<Button>(R.id.intro)
        fun showIntroState() {
            intro.text = if (Settings.showIntro) "Intro on startup: On" else "Intro on startup: Off"
        }
        showIntroState()
        intro.setOnClickListener {
            Settings.showIntro = !Settings.showIntro
            showIntroState()
        }
        val autoplay = findViewById<Button>(R.id.autoplay)
        fun showAutoplayState() {
            autoplay.text = if (Settings.autoPlayNext) "Auto-play next episode: On" else "Auto-play next episode: Off"
        }
        showAutoplayState()
        autoplay.setOnClickListener {
            Settings.autoPlayNext = !Settings.autoPlayNext
            showAutoplayState()
        }
        val clockButton = findViewById<Button>(R.id.clock)
        fun showClockState() {
            clockButton.text = if (Settings.clock24) "Clock: 24-hour" else "Clock: 12-hour"
            clock.update()
        }
        showClockState()
        clockButton.setOnClickListener {
            Settings.clock24 = !Settings.clock24
            showClockState()
        }
        val clicks = findViewById<Button>(R.id.key_clicks)
        fun showClicksState() {
            clicks.text = if (Settings.keyClicks) "Key clicks: On" else "Key clicks: Off"
        }
        showClicksState()
        clicks.setOnClickListener {
            Settings.keyClicks = !Settings.keyClicks
            showClicksState()
            clicksChangedHere()
        }
        val order = findViewById<Button>(R.id.channel_order)
        fun showOrderState() {
            order.text = if (Settings.channelsByUse) "My channels order: Most watched" else "My channels order: By name"
        }
        showOrderState()
        order.setOnClickListener {
            Settings.channelsByUse = !Settings.channelsByUse
            showOrderState()
        }
        findViewById<Button>(R.id.reset_favorites).setOnClickListener {
            if (LiveTv.hasCustomFavorites) {
                LiveTv.resetFavorites()
                status.text = "Live TV favorites reset to the playlist's Favorites section."
            } else {
                status.text = "Live TV favorites already come from the playlist."
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    MusicLibrary.state.collect { s ->
                        when (s) {
                            is ScanState.Running -> status.text = s.message
                            is ScanState.Done -> status.text = "Music updated: ${s.message}"
                            is ScanState.Failed -> status.text = "Problem:\n${s.message}"
                            ScanState.Idle -> {}
                        }
                    }
                }
                Library.state.collect { s ->
                    when (s) {
                        is ScanState.Running -> status.text = "Scanning… ${s.message}"
                        is ScanState.Done -> status.text = "Library updated: ${s.message}"
                        is ScanState.Failed -> status.text = "Problem:\n${s.message}"
                        ScanState.Idle -> {}
                    }
                }
            }
        }
        val saverButtons = listOf(R.id.saver_3 to 3, R.id.saver_10 to 10, R.id.saver_30 to 30, R.id.saver_never to 0)
        fun showSaverState() {
            for ((id, min) in saverButtons) {
                val label = if (min == 0) "Never" else "$min minutes"
                findViewById<Button>(id).text = (if (Settings.screenSaverMinutes == min) "✓  " else "     ") + label
            }
        }
        showSaverState()
        for ((id, min) in saverButtons) findViewById<Button>(id).setOnClickListener {
            Settings.screenSaverMinutes = min
            showSaverState()
            saverSettingsChanged()
            status.text = if (min == 0) "Screen saver off." else "Screen saver after $min minutes without a button press."
        }

        Screen.noFocusOnScrollers(this)
        setUpSectionSwitches()
        setUpDeleting()
        setUpUpdates()
        setUpSections(first = if (Settings.isConfigured) R.id.nav_about else R.id.nav_connection)

        // A text field uses Left/Right to move its cursor, so Left could take many presses to
        // get out of it. Left always goes back to the section list instead (the keyboard that
        // opens on Select is where the text is edited).
        for (field in listOf(host, away, movies, tv, music, appFolder)) {
            field.setOnKeyListener { _, keyCode, event ->
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (event.action == android.view.KeyEvent.ACTION_DOWN) findViewById<View>(R.id.nav_connection).requestFocus()
                    true
                } else false
            }
        }
    }

    /** About → Check for updates: look, ask, download, then Android's installer asks once more. */
    private fun setUpUpdates() {
        val button = findViewById<Button>(R.id.update)
        var busy = false
        /** Runs one step at a time and shows what went wrong, if anything. */
        fun run(step: suspend () -> Unit) {
            if (busy) return
            busy = true
            lifecycleScope.launch {
                try {
                    step()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status.text = "Couldn't update: " +
                        if (e is java.net.UnknownHostException) "no internet connection." else e.message ?: e.javaClass.simpleName
                } finally {
                    busy = false
                    button.text = "Check for updates"
                }
            }
        }
        fun getUpdate(release: Updates.Release) = run {
            val apk = Updates.download(this, release) { button.text = "Downloading… $it%" }
            status.text = "Version ${release.version} is downloaded. Choose Install (or Update) on the next screen."
            Updates.install(this, apk)
        }
        button.setOnClickListener {
            run {
                button.text = "Checking…"
                val release = Updates.latest()
                val installed = Updates.installedBuild(this)
                if (release.build <= installed) {
                    status.text = "You have the newest version (0.1.$installed)."
                } else if (!Updates.mayInstall(this)) {
                    status.text = "Version ${release.version} is available. First allow RandyFlix to install apps, then come back and check again."
                    if (!Updates.askToAllow(this)) status.text = "Version ${release.version} is available. First allow RandyFlix to " +
                        "install apps: on a Firestick, Settings → My Fire TV → Developer options → Install unknown apps."
                } else {
                    status.text = "Version ${release.version} is available."
                    android.app.AlertDialog.Builder(this)
                        .setTitle("Update RandyFlix?")
                        .setMessage("Version ${release.version} is available (${release.size / 1_000_000} MB). You have 0.1.$installed.\n\n" +
                            "Your settings and watched marks are kept. RandyFlix closes while it updates.")
                        .setPositiveButton("Update") { _, _ -> getUpdate(release) }
                        .setNegativeButton("Not now", null)
                        .show()
                }
            }
        }
    }

    /**
     * Left list of sections (sorted by name): moving onto one shows it on the right; Select or
     * Right moves into it, and Left from inside comes back to its entry in the list.
     */
    private fun setUpSections(first: Int) {
        val sections = listOf(
            R.id.nav_about to R.id.sec_about,
            R.id.nav_clock to R.id.sec_clock,
            R.id.nav_connection to R.id.sec_connection,
            R.id.nav_deleting to R.id.sec_deleting,
            R.id.nav_library to R.id.sec_library,
            R.id.nav_live to R.id.sec_live,
            R.id.nav_playback to R.id.sec_playback,
            R.id.nav_saver to R.id.sec_saver,
            R.id.nav_sections to R.id.sec_sections,
            R.id.nav_sound to R.id.sec_sound,
        )
        fun show(nav: Int) {
            for ((n, sec) in sections) {
                findViewById<View>(sec).visibility = if (n == nav) View.VISIBLE else View.GONE
                findViewById<View>(n).isActivated = n == nav
            }
            // Left from anything in the section returns to this entry in the list.
            val section = findViewById<ViewGroup>(sections.first { it.first == nav }.second)
            focusables(section).forEach { it.nextFocusLeftId = nav }
        }
        for ((nav, sec) in sections) {
            val button = findViewById<View>(nav)
            button.setOnFocusChangeListener { _, has -> if (has) show(nav) }
            button.setOnClickListener {
                show(nav)
                focusables(findViewById(sec)).firstOrNull()?.requestFocus()
            }
            button.nextFocusRightId = View.NO_ID
        }
        show(first)
        findViewById<View>(first).requestFocus()
    }

    /** Settings → Sections: show or hide Movies, TV Shows, Music and Live TV. */
    private fun setUpSectionSwitches() {
        val switches = listOf(
            Triple(R.id.show_movies, "movies", "Movies"), Triple(R.id.show_tv, "tv", "TV Shows"),
            Triple(R.id.show_music, "music", "Music"), Triple(R.id.show_live, "live", "Live TV"),
        )
        fun label() = switches.forEach { (id, key, name) ->
            findViewById<Button>(id).text = "$name: " + if (Settings.sectionShown(key)) "Shown" else "Hidden"
        }
        label()
        for ((id, key, name) in switches) findViewById<Button>(id).setOnClickListener {
            val show = !Settings.sectionShown(key)
            Settings.setSectionShown(key, show)
            if (key == "music" && !show) MusicPlayer.stop()
            label()
            status.text = if (show) "$name is shown again. Refresh library to bring it up to date."
            else "$name is hidden. Its tab and home rows go away when you leave Settings."
        }
    }

    /** Settings → Deleting: set, change or remove the PIN that deleting needs. */
    private fun setUpDeleting() {
        val pinButton = findViewById<Button>(R.id.delete_pin)
        val offButton = findViewById<Button>(R.id.delete_off)
        fun refresh() {
            pinButton.text = if (Settings.deletingOn) "Change the PIN" else "Set a PIN to allow deleting"
            offButton.visibility = if (Settings.deletingOn) View.VISIBLE else View.GONE
        }
        refresh()
        pinButton.setOnClickListener {
            val setNew = {
                Pin.ask(this, "New 4-digit PIN") { first ->
                    Pin.ask(this, "Enter the PIN again") { second ->
                        if (first == second) {
                            Settings.setDeletePin(first)
                            status.text = "Deleting is on. ☰ on a movie, show, episode, song or album now has Delete."
                        } else status.text = "The two PINs didn't match. Nothing changed."
                        refresh()
                    }
                }
            }
            if (Settings.deletingOn) Pin.check(this, "Current PIN") { setNew() } else setNew()
        }
        offButton.setOnClickListener {
            Pin.check(this, "PIN to turn deleting off") {
                Settings.setDeletePin(null)
                status.text = "Deleting is off."
                refresh()
            }
        }
    }

    private fun focusables(group: ViewGroup): List<View> {
        val out = ArrayList<View>()
        for (i in 0 until group.childCount) {
            val v = group.getChildAt(i)
            if (v.isFocusable && v.visibility == View.VISIBLE) out += v
            if (v is ViewGroup) out += focusables(v)
        }
        return out
    }

    private fun testConnection(scanAfter: Boolean, full: Boolean) {
        status.text = "Connecting to ${Settings.host}…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    Smb.reset()
                    val lines = ArrayList<String>()
                    for ((label, path) in listOf("Movies" to Settings.moviesPath, "TV" to Settings.tvPath)) {
                        if (path.isBlank()) continue
                        lines += try {
                            val n = Smb.list(path).count { it.isDir }
                            "✓ $label ($path): $n folders"
                        } catch (e: Exception) {
                            "✗ $label ($path): ${Scanner.describe(e)}"
                        }
                    }
                    // Music is optional: a problem with it doesn't stop the movie and TV scan.
                    Settings.musicPath.takeIf { it.isNotBlank() }?.let { path ->
                        lines += try {
                            val n = Smb.list(path).count { it.isDir }
                            "✓ Music ($path): $n folders"
                        } catch (e: Exception) {
                            "⚠ Music ($path): ${Scanner.describe(e)}"
                        }
                    }
                    // A missing playlist only turns Live TV off, so it doesn't stop the library scan.
                    Settings.livePlaylist.takeIf { it.isNotBlank() }?.let { path ->
                        lines += try {
                            val text = Smb.readBytes(path).toString(Charsets.UTF_8)
                            val channels = M3u.parse(text, "")
                            "✓ Live TV ($path): ${channels.size} channels, ${channels.count { it.inFavorites }} in Favorites"
                        } catch (e: Exception) {
                            "⚠ Live TV ($path): ${Scanner.describe(e)}"
                        }
                    }
                    Settings.catalogPath.takeIf { it.isNotBlank() }?.let { path ->
                        lines += try {
                            val text = Smb.readBytes(path).toString(Charsets.UTF_8)
                            "✓ Channel guide ($path): ${M3u.parse(text, "").size} channels"
                        } catch (e: Exception) {
                            "⚠ Channel guide ($path): ${Scanner.describe(e)}"
                        }
                    }
                    Settings.appFolder.takeIf { it.isNotBlank() }?.let { folder ->
                        lines += try {
                            val text = Smb.readBytes("$folder/guide.json").toString(Charsets.UTF_8)
                            val n = org.json.JSONObject(text).optJSONObject("channels")?.length() ?: 0
                            "✓ TV guide ($folder/guide.json): $n channels with a schedule"
                        } catch (e: Exception) {
                            "⚠ TV guide ($folder/guide.json): ${Scanner.describe(e)}"
                        }
                    }
                    Settings.backgroundsFolder.takeIf { it.isNotBlank() }?.let { path ->
                        lines += try {
                            val n = Smb.list(path).count { !it.isDir && it.name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp") }
                            "✓ Backgrounds ($path): $n pictures"
                        } catch (e: Exception) {
                            "⚠ Backgrounds ($path): ${Scanner.describe(e)}"
                        }
                    }
                    Smb.connectedVia?.let { lines.add(0, it) }
                    lines.joinToString("\n")
                } catch (e: Exception) {
                    "✗ Could not connect: ${Scanner.describe(e)}"
                }
            }
            status.text = result
            LiveTv.refresh()
            Backgrounds.refresh()
            if (scanAfter && !result.contains("✗")) Library.scan(full)
        }
    }
}

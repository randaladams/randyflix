package com.randyflix.ui

import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.lifecycle.lifecycleScope
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.randyflix.R
import com.randyflix.Settings
import com.randyflix.data.Library
import com.randyflix.data.Movie
import com.randyflix.data.Playback
import com.randyflix.data.Pluto
import com.randyflix.data.PlutoEpisode
import com.randyflix.data.Subtitle
import com.randyflix.smb.Smb
import com.randyflix.smb.SmbDataSource
import com.randyflix.smb.StreamDataSource
import kotlinx.coroutines.launch

/**
 * Full-screen player. For TV episodes it queues the rest of the show, so the next episode
 * starts automatically; for multi-disc movies it queues every disc. Saves the resume
 * position every 10 seconds and on exit. Pluto TV episodes (ids starting "pluto:") stream from
 * Pluto with a fresh session each time; see [startPluto].
 */
@OptIn(UnstableApi::class)
class PlayerActivity : TvActivity() {
    // Media buttons control the video here, not the music.
    override val musicKeys = false

    // Screen saver only while paused (and not while the ☰ panel is open). The player keeps the screen on itself.
    override fun saverAllowed() = player?.playWhenReady == false && !menu.isOpen
    override val saverHoldsScreenOn = false

    private lateinit var playerView: PlayerView
    private var player: ExoPlayer? = null
    private var currentId: String? = null   // episode being played, or the movie (for every disc)
    private var movie: Movie? = null
    private var seekFlash = false   // controls are showing only because Left/Right seeked
    private lateinit var clock: ClockView
    private var controlsVisible = false
    private lateinit var menu: PlayerMenu
    private var resumeAfterMenu = false
    private val handler = Handler(Looper.getMainLooper())
    private val saver = object : Runnable {
        override fun run() {
            saveProgress()
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.player_view)
        // The time, upper right, only while paused; never over playing video.
        clock = Screen.bigClock(this)
        clock.visibility = View.GONE
        menu = PlayerMenu(this) { if (resumeAfterMenu) player?.playWhenReady = true }
        // Phone app: ☰, pause/play and stop buttons (upper left) while the controls are showing
        // (a tap shows them); the clock is upper right.
        val buttons = com.randyflix.Device.PlayerButtons.add(this, android.view.Gravity.TOP or android.view.Gravity.START, { player })
        if (com.randyflix.Device.isPhone) playerView.controllerShowTimeoutMs = PHONE_CONTROLS_TIMEOUT_MS
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            controlsVisible = v == View.VISIBLE
            buttons?.setVisible(v)
            updateClock()
        })
    }

    private fun updateClock() {
        val paused = player?.let { !it.playWhenReady } ?: false
        // Only while paused: the controls stay up a few seconds after Play, and the time
        // shouldn't sit over the picture then.
        clock.visibility = if (paused) View.VISIBLE else View.GONE
    }

    override fun onStart() {
        super.onStart()
        if (player == null) startPlayback()
    }

    override fun onStop() {
        super.onStop()
        menu.close()
        handler.removeCallbacks(saver)
        saveProgress()
        player?.release()
        player = null
    }

    private fun startPlayback() {
        // If we come back after being stopped, continue from where we left off.
        val id = currentId ?: intent.getStringExtra(Nav.EXTRA_ID) ?: return finish()
        val start = if (currentId != null) Playback.resume(id)?.position ?: 0L
        else intent.getLongExtra(EXTRA_START, 0L)
        val part = if (currentId != null) Playback.resume(id)?.part ?: 0
        else intent.getIntExtra(EXTRA_PART, 0)

        if (id.startsWith(Pluto.PREFIX)) {
            startPluto(id, start)
            return
        }
        movie = Library.movie(id)
        val queue = buildQueue(id)
        if (queue.isEmpty()) {
            finish()
            return
        }

        val p = newPlayer(SmbDataSource.Factory())
        currentId = id

        p.setMediaItems(queue, if (movie != null) part.coerceIn(0, queue.size - 1) else 0, start)
        p.prepare()
        p.playWhenReady = true
        handler.postDelayed(saver, 10_000)
    }

    private fun newPlayer(sources: DataSource.Factory): ExoPlayer {
        val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(sources))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        player = p
        playerView.player = p
        // Remembered per movie, or per show for episodes.
        PictureSize.attach(playerView, p) {
            movie?.id ?: Library.episode(currentId)?.show?.id
                ?: Pluto.episode(currentId)?.let { Pluto.LIST_PREFIX + it.first.id } ?: currentId ?: ""
        }
        TrackChoice.startOff(p)   // captions start off; turning them on lasts until the player closes

        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (movie != null || plutoEpisode != null) return   // next disc of the same movie
                val previous = currentId
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && previous != null) {
                    Playback.setWatched(previous, true)
                }
                currentId = mediaItem?.mediaId
                PictureSize.update(playerView, p)   // the next episode may be another show's
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) checkPlutoSlate(p)
                if (state == Player.STATE_ENDED) {
                    currentId?.let { Playback.setWatched(it, true) }
                    val next = currentId?.takeIf { plutoEpisode != null && Settings.autoPlayNext }?.let { Pluto.next(it) }
                    if (next != null) playPluto(next, 0L) else finish()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                updateClock()
                saverPoke()   // the countdown starts when playback pauses
            }

            override fun onTracksChanged(tracks: Tracks) {
                TrackChoice.reapplyCaptions(p)   // keep captions on into the next episode or disc
            }

            override fun onPlayerError(error: PlaybackException) {
                if (plutoEpisode != null) plutoFailed(describe(error)) else showError(error)
            }
        })
        return p
    }

    // ---- Pluto TV

    private var plutoEpisode: PlutoEpisode? = null
    private var plutoUrls: List<String> = emptyList()
    private var plutoTry = 0
    private var plutoStart = 0L
    private var plutoChecked = false   // the "not available" check is done for this try
    private val plutoAttempts = ArrayList<String>()

    /**
     * A Pluto episode: asks Pluto for a session, then plays the first address that works. If Pluto
     * refuses, the next address is tried; if none work, what happened goes in the crash log
     * (Settings → About, crash-log.txt) and an error is shown. Auto-play goes on to the show's next
     * episode, each with its own session.
     */
    private fun startPluto(id: String, start: Long) {
        val ep = Pluto.episode(id)?.second ?: return finish()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Pluto.USER_AGENT)
            .setDefaultRequestProperties(mapOf("Origin" to "https://pluto.tv", "Referer" to "https://pluto.tv/"))
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        newPlayer(StreamDataSource.Factory(http))
        playPluto(ep, start)
    }

    private fun playPluto(ep: PlutoEpisode, start: Long) {
        val p = player ?: return
        handler.removeCallbacks(saver)
        plutoEpisode = ep
        currentId = ep.key
        plutoUrls = emptyList()
        plutoTry = 0
        plutoStart = start
        plutoAttempts.clear()
        p.stop()
        lifecycleScope.launch {
            val urls = try {
                Pluto.streamUrls(ep)
            } catch (e: Exception) {
                if (player === p) showPlutoError("Pluto TV didn't start a session.\n${e.message ?: e.javaClass.simpleName}")
                return@launch
            }
            if (player !== p || plutoEpisode != ep) return@launch   // left the player meanwhile
            plutoUrls = urls
            tryPluto()
        }
    }

    private fun tryPluto() {
        val p = player ?: return
        val ep = plutoEpisode ?: return
        val url = plutoUrls.getOrNull(plutoTry) ?: return
        plutoChecked = false
        val show = Pluto.episode(ep.key)?.first
        val title = listOfNotNull(show?.name, Format.episodeCode(ep.season, ep.number), ep.name).joinToString(" · ")
        p.setMediaItem(
            MediaItem.Builder().setUri(url).setMediaId(ep.key).setMimeType(MimeTypes.APPLICATION_M3U8)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build(),
            plutoStart,
        )
        p.prepare()
        p.playWhenReady = true
        PictureSize.update(playerView, p)
        handler.removeCallbacks(saver)
        handler.postDelayed(saver, 10_000)
    }

    /** This address didn't work: note why and try the next one. */
    private fun plutoFailed(why: String) {
        val ep = plutoEpisode ?: return
        plutoAttempts += "try ${plutoTry + 1}: ${Pluto.redact(plutoUrls.getOrNull(plutoTry) ?: "?")}\n  -> $why"
        plutoTry++
        if (plutoTry < plutoUrls.size) {
            tryPluto()
            return
        }
        Pluto.reportFailure(ep, plutoAttempts)
        showPlutoError("Pluto TV wouldn't play this episode. The details are in Settings → About and crash-log.txt.\n\n$why")
    }

    /**
     * When Pluto won't stream to a device it plays a short "isn't available on this device" clip
     * instead of failing. A stream far shorter than the episode is taken to be that clip.
     */
    private fun checkPlutoSlate(p: ExoPlayer) {
        val ep = plutoEpisode ?: return
        if (plutoChecked) return
        val d = p.duration
        if (d == C.TIME_UNSET || d <= 0) return
        plutoChecked = true
        val short = if (ep.durationMs > 0) d < ep.durationMs / 2 else d < 180_000
        if (short) {
            p.stop()
            plutoFailed("stream is only ${Format.clock(d)} long (episode is ${Format.clock(ep.durationMs)}): probably Pluto's \"not available\" clip")
        }
    }

    private fun describe(error: PlaybackException): String {
        val http = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        val cause = generateSequence(error.cause) { it.cause }.lastOrNull()?.message
        return listOfNotNull(
            error.errorCodeName,
            http?.let { "HTTP ${it.responseCode} from ${it.dataSpec.uri.host}: ${String(it.responseBody).take(300)}" },
            cause?.let { Pluto.redact(it) },
        ).distinct().joinToString(" · ")
    }

    private fun showPlutoError(message: String) {
        handler.removeCallbacks(saver)
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle("Can't play this episode")
            .setMessage(message)
            .setPositiveButton("OK") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun buildQueue(id: String): List<MediaItem> {
        Library.movie(id)?.let { m ->
            val files = m.files
            return files.mapIndexed { i, f ->
                mediaItem(f.path, if (files.size > 1) "${m.title} · Disc ${i + 1} of ${files.size}" else m.title, f.subtitles)
            }
        }
        val ref = Library.episode(id) ?: return emptyList()
        val eps = ref.show.ordered
        val idx = eps.indexOfFirst { it.id == id }.coerceAtLeast(0)
        // Queue this episode and, with auto-play on, the rest of the show (specials are not auto-played).
        return eps.drop(idx)
            .take(if (Settings.autoPlayNext) Int.MAX_VALUE else 1)
            .filterIndexed { i, e -> i == 0 || e.season != 0 }
            .map { e ->
                mediaItem(e.id, "${ref.show.title} · ${Format.episodeCode(e.season, e.episode)} · ${e.title}", e.subtitles)
            }
    }

    private fun mediaItem(id: String, title: String, subs: List<Subtitle>): MediaItem =
        MediaItem.Builder()
            .setUri(Smb.uri(id))
            .setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
            .setSubtitleConfigurations(subs.map { s ->
                MediaItem.SubtitleConfiguration.Builder(Smb.uri(s.path))
                    .setMimeType(subtitleMime(s.path))
                    .setLanguage(s.lang)
                    .setLabel(s.label)
                    .setSelectionFlags(if (s.label.contains("Forced")) C.SELECTION_FLAG_FORCED else 0)
                    .build()
            })
            .build()

    private fun subtitleMime(path: String): String = when (path.substringAfterLast('.').lowercase()) {
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        "vtt" -> MimeTypes.TEXT_VTT
        else -> MimeTypes.APPLICATION_SUBRIP
    }

    private fun saveProgress() {
        val p = player ?: return
        val id = currentId ?: return
        val duration = p.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        if (p.playbackState == Player.STATE_ENDED) return
        if (movie != null) {
            val part = p.currentMediaItemIndex
            Playback.save(id, p.currentPosition, duration, part, lastPart = part >= p.mediaItemCount - 1)
        } else {
            Playback.save(id, p.currentPosition, duration)
        }
    }

    private fun showError(error: PlaybackException) {
        handler.removeCallbacks(saver)
        val cause = generateSequence(error.cause) { it.cause }.lastOrNull()?.message
        AlertDialog.Builder(this)
            .setTitle("Can't play this file")
            .setMessage(listOfNotNull(error.errorCodeName, error.message, cause).distinct().joinToString("\n"))
            .setPositiveButton("OK") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    /**
     * Left/right on the remote skips back 10s / forward 30s while the controls are hidden, flashing
     * the controls just long enough to see the new time. Other buttons show them a little longer.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (saverKey(event)) return true
        val p = player
        if (p != null) when (menu.dispatchKey(event) { openMenu() }) {
            PlayerMenu.Key.CONSUMED -> return true
            PlayerMenu.Key.TO_PANEL -> return super.dispatchKeyEvent(event)
            PlayerMenu.Key.NOT_MINE -> {}
        }
        // Repeated presses keep seeking while the controls are only up because of a seek.
        val seeking = !playerView.isControllerFullyVisible || seekFlash
        if (p != null && event.action == KeyEvent.ACTION_DOWN && seeking) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { p.seekBack(); flashControls(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { p.seekForward(); flashControls(); return true }
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            seekFlash = false
            playerView.controllerShowTimeoutMs = CONTROLS_TIMEOUT_MS
        }
        return playerView.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    // ---- ☰ panel: bookmarks, captions, audio ----

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /** Pauses and opens the panel; playback continues when it closes (unless it was paused already). */
    private fun openMenu() {
        val p = player ?: return
        resumeAfterMenu = p.playWhenReady
        p.playWhenReady = false
        playerView.hideController()
        menu.open { mainPage() }
    }

    private fun mainPage(): Pair<String, List<PlayerMenu.Item>> {
        val p = player ?: return "" to emptyList()
        val id = currentId ?: return "" to emptyList()
        val multiDisc = movie?.let { it.files.size > 1 } ?: false
        val here = Playback.Bookmark(p.currentPosition.coerceAtLeast(0), if (movie != null) p.currentMediaItemIndex else 0)
        val marks = Playback.bookmarks(id)
        val items = ArrayList<PlayerMenu.Item>()
        items += PlayerMenu.Item("🔖  Add bookmark at ${Format.bookmark(here, multiDisc)}") {
            Playback.addBookmark(id, here)
            toast("Bookmark added at ${Format.bookmark(here, multiDisc)}")
        }
        if (marks.isNotEmpty()) {
            items += PlayerMenu.Item("Bookmarks (${marks.size})…", PlayerMenu.After.STAY) { menu.push { bookmarksPage(id, multiDisc) } }
        }
        items += TrackChoice.menuItems(p, menu, ::toast)
        items += PictureSize.menuItems(playerView, p, menu)
        val about: Any? = movie ?: Library.episode(currentId)
        if (about != null) items += PlayerMenu.Item("ⓘ  IMDb info", PlayerMenu.After.STAY) { ImdbPanel.showFor(this, about) }
        return (p.mediaMetadata.title?.toString() ?: "Menu") to items
    }

    private fun bookmarksPage(id: String, multiDisc: Boolean): Pair<String, List<PlayerMenu.Item>> {
        val marks = Playback.bookmarks(id)
        val items = marks.map { b -> PlayerMenu.Item("Go to ${Format.bookmark(b, multiDisc)}", PlayerMenu.After.CLOSE) { goTo(b) } }
        val delete = if (marks.isEmpty()) emptyList() else listOf(PlayerMenu.Item("Delete a bookmark…", PlayerMenu.After.STAY) {
            menu.push {
                "Delete which bookmark?" to Playback.bookmarks(id).map { b ->
                    PlayerMenu.Item("✕  ${Format.bookmark(b, multiDisc)}", PlayerMenu.After.BACK) {
                        Playback.removeBookmark(id, b)
                        toast("Bookmark deleted")
                    }
                }
            }
        })
        return "Bookmarks" to items + delete
    }

    private fun goTo(b: Playback.Bookmark) {
        val p = player ?: return
        if (movie != null && b.part != p.currentMediaItemIndex && b.part < p.mediaItemCount) p.seekTo(b.part, b.position)
        else p.seekTo(b.position)
    }

    private fun flashControls() {
        seekFlash = true
        playerView.controllerShowTimeoutMs = SEEK_CONTROLS_TIMEOUT_MS
        playerView.showController()
    }

    companion object {
        const val EXTRA_START = "start"
        const val EXTRA_PART = "part"
        private const val CONTROLS_TIMEOUT_MS = 2500
        private const val SEEK_CONTROLS_TIMEOUT_MS = 1500
        private const val PHONE_CONTROLS_TIMEOUT_MS = 4000
    }
}

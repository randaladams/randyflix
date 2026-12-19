package com.randyflix.ui

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.randyflix.R
import com.randyflix.Settings
import com.randyflix.data.Channel
import com.randyflix.data.LiveTv
import com.randyflix.data.Playback
import com.randyflix.data.Pluto
import com.randyflix.data.PlutoEpisode
import com.randyflix.data.PlutoShow
import com.randyflix.data.Schedule
import com.randyflix.smb.Smb
import com.randyflix.smb.StreamDataSource
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Live TV, laid out like a cable box guide: the highlighted channel's details and a live preview
 * (with sound) on top, one row per channel below with what's on now and next (from the Pi's
 * guide.json). Moving through the rows switches the preview after a short pause. Select grows
 * the same picture to full screen (no reload); there Up/Down change channel, ☰ has favorites,
 * captions and picture size, and Back returns to the guide. Left or the button at the top picks
 * the category. Opening Live TV starts the last channel watched.
 *
 * Pluto TV on-demand shows (pluto.txt) are categories too: one row per episode, nothing
 * previewed, Select plays it in the regular player (resume, watched marks, next episode).
 */
@OptIn(UnstableApi::class)
class GuideActivity : TvActivity() {
    private lateinit var main: View
    private lateinit var rows: RecyclerView
    private lateinit var chip: Button
    private lateinit var slot: View
    private lateinit var box: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var note: TextView
    private lateinit var banner: View
    private lateinit var empty: TextView
    private lateinit var topBar: TopBar
    private lateinit var menu: PlayerMenu
    private val adapter = RowAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var playing: Channel? = null
    private var kind = LiveTv.LIST_EVERY
    private var channels: List<Channel> = emptyList()
    private var episodes: List<PlutoEpisode> = emptyList()
    private var plutoShow: PlutoShow? = null
    private lateinit var art: ImageView
    /** An on-demand show's episodes are listed, not channels. */
    private val onDemand: Boolean get() = plutoShow != null
    private val rowCount: Int get() = if (onDemand) episodes.size else channels.size
    private var index = 0
    private var full = false

    private val tuneHighlighted = Runnable { if (!onDemand) channels.getOrNull(index)?.let { tune(it) } }
    private val hideBanner = Runnable { banner.visibility = View.GONE }
    private var counted: Channel? = null
    private val countWatch = Runnable { counted?.let { LiveTv.countWatch(it) } }
    private val minute = object : Runnable {
        override fun run() {
            if (Schedule.count == 0) Schedule.refresh()   // retries a failed read (once a minute at most)
            updateStrip()
            if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)   // progress, now/next
            showCurrent()
            handler.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 200)
        }
    }

    // Per-channel user agent / referrer are set on this before each tune.
    private val http = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(20_000)

    // Live video is always playing here, so no screen saver.
    override fun saverAllowed() = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guide)
        main = findViewById(R.id.guide_main)
        rows = findViewById(R.id.guide_rows)
        chip = findViewById(R.id.category_chip)
        slot = findViewById(R.id.preview_slot)
        box = findViewById(R.id.preview_box)
        playerView = findViewById(R.id.preview)
        note = findViewById(R.id.preview_note)
        art = findViewById(R.id.preview_art)
        banner = findViewById(R.id.fs_banner)
        empty = findViewById(R.id.guide_empty)
        Screen.background(this)
        topBar = Screen.topBar(this, Tab.LIVE)
        menu = PlayerMenu(this) {}
        rows.layoutManager = LinearLayoutManager(this)
        rows.adapter = adapter
        rows.itemAnimator = null
        chip.setOnClickListener { chooseCategory() }

        // Phone app, full screen: a tap shows ☰, pause/play and stop (back to the guide); play
        // after a pause jumps back to live.
        buttons = com.randyflix.Device.PlayerButtons.add(
            this, android.view.Gravity.TOP or android.view.Gravity.END, { player },
            onPlay = { p -> p.seekToDefaultPosition(); p.play() },
            onStop = { if (full) exitFull() },
        )

        // The preview box follows its slot in the layout (until it's full screen).
        slot.viewTreeObserver.addOnGlobalLayoutListener { if (!full) placePreview() }

        kind = savedInstanceState?.getString(STATE_KIND) ?: Settings.lastChannelList
        loadList(keepChannel = Settings.lastChannel, focusRows = true)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { LiveTv.version.collect { loadList(keepChannel = currentKey(), focusRows = false) } }
                launch { Pluto.version.collect { loadList(keepChannel = currentKey(), focusRows = false) } }
                launch {
                    Schedule.version.collect {
                        if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
                        showCurrent()
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_KIND, kind)
    }

    // The player is made and released with resume/pause, so it never holds the video decoder
    // while another screen is playing.
    override fun onResume() {
        super.onResume()
        Schedule.refresh(force = Schedule.count == 0)
        val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(StreamDataSource.Factory(http)))
            // Takes the speakers like any player (music pauses).
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) note.text = ""
            }

            override fun onTracksChanged(tracks: Tracks) = TrackChoice.reapplyCaptions(p)

            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    p.seekToDefaultPosition()
                    p.prepare()
                    return
                }
                note.text = "Can't play this channel right now"
            }
        })
        player = p
        playerView.player = p
        TrackChoice.startOff(p)
        PictureSize.attach(playerView, p) { "live:" + (playing?.url ?: "") }
        playing = null
        // Start on the highlighted channel straight away, with sound.
        if (!onDemand) channels.getOrNull(index)?.let { tune(it) }
        handler.post(minute)   // also redraws the rows (watched marks after coming back from an episode)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tuneHighlighted)
        handler.removeCallbacks(minute)
        handler.removeCallbacks(countWatch)
        if (::menu.isInitialized) menu.close()
        player?.release()
        player = null
        playing = null
    }

    // ---- channel list

    /**
     * (Re)loads the current category, keeping [keepChannel] (a channel URL or episode key)
     * highlighted if it's in it. [fresh]: just picked from the category list, so a show starts
     * on its next episode.
     */
    private fun loadList(keepChannel: String?, focusRows: Boolean, fresh: Boolean = false) {
        val wasOnDemand = onDemand
        val show = if (kind.startsWith(Pluto.LIST_PREFIX)) Pluto.show(kind.removePrefix(Pluto.LIST_PREFIX))?.takeIf { it.episodes.isNotEmpty() } else null
        if (show != null) {
            val sameShow = !fresh && plutoShow?.id == show.id
            plutoShow = show
            episodes = show.episodes
            channels = emptyList()
            index = episodes.indexOfFirst { it.key == keepChannel }.takeIf { it >= 0 }
                ?: if (sameShow) index.coerceIn(0, episodes.size - 1) else Pluto.upNext(show)
            chip.text = "${show.name} · on demand  (${episodes.size})  ▾"
            if (!wasOnDemand) stopPreview()
        } else {
            plutoShow = null
            episodes = emptyList()
            var list = LiveTv.list(kind)
            if (list.isEmpty() && kind != LiveTv.LIST_EVERY) {
                kind = LiveTv.LIST_EVERY
                list = LiveTv.list(kind)
            }
            channels = list
            index = channels.indexOfFirst { it.url == keepChannel }.takeIf { it >= 0 } ?: index.coerceIn(0, maxOf(0, channels.size - 1))
            chip.text = "${LiveTv.listName(kind)}  (${channels.size})  ▾"
            art.visibility = View.GONE
            if (wasOnDemand) channels.getOrNull(index)?.let { tune(it) }
        }
        empty.visibility = if (rowCount == 0) View.VISIBLE else View.GONE
        empty.text = "No channels yet. Check the RandyFlix folder in Settings → Connection."
        rows.isFocusable = rowCount > 0
        submit(focusRows || rows.hasFocus())
        showCurrent()
        updateStrip()
    }

    /** The highlighted row's channel URL or episode key. */
    private fun currentKey(): String? = if (onDemand) episodes.getOrNull(index)?.key else channels.getOrNull(index)?.url

    private fun showCurrent() {
        if (onDemand) episodes.getOrNull(index)?.let { showEpisode(it) } else channels.getOrNull(index)?.let { showInfo(it) }
    }

    /** On-demand: no live picture, just the episode's image. */
    private fun stopPreview() {
        handler.removeCallbacks(tuneHighlighted)
        handler.removeCallbacks(countWatch)
        player?.stop()
        playing = null
        note.text = ""
        art.visibility = View.VISIBLE
    }

    /**
     * Replaces the rows. If the highlight is in the list it's parked on the list itself meanwhile
     * (otherwise Android hands it to something else mid-redraw), then put on row [index].
     */
    private fun submit(focus: Boolean) {
        val had = rows.hasFocus()
        if (had) {
            rows.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            rows.requestFocus()
        }
        adapter.notifyDataSetChanged()
        if (!focus && !had) return
        rows.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                rows.viewTreeObserver.removeOnGlobalLayoutListener(this)
                rows.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                focusRow(index)
            }
        })
    }

    private fun focusRow(i: Int) {
        if (rowCount == 0) return
        val at = i.coerceIn(0, rowCount - 1)
        (rows.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(at, rows.height / 3)
        rows.post { rows.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus() }
    }

    private fun chooseCategory() {
        val shows = Pluto.shows.filter { it.episodes.isNotEmpty() }
        val kinds = listOf(LiveTv.LIST_EVERY, LiveTv.LIST_FAVORITES, LiveTv.LIST_ALL) +
            shows.map { Pluto.LIST_PREFIX + it.id } +
            LiveTv.categories().map { LiveTv.LIST_CATEGORY + it }
        val labels = kinds.map { k ->
            shows.firstOrNull { Pluto.LIST_PREFIX + it.id == k }?.let { "▶ ${it.name} · on demand  (${it.episodes.size})" }
                ?: "${LiveTv.listName(k)}  (${LiveTv.list(k).size})"
        }
        AlertDialog.Builder(this)
            .setTitle("Channels")
            .setSingleChoiceItems(labels.toTypedArray(), kinds.indexOf(kind).coerceAtLeast(0)) { d, i ->
                d.dismiss()
                kind = kinds[i]
                Settings.lastChannelList = kind
                index = 0
                loadList(keepChannel = if (kind.startsWith(Pluto.LIST_PREFIX)) null else playing?.url ?: Settings.lastChannel, focusRows = true, fresh = true)
            }
            .show()
    }

    // ---- top area

    private fun showEpisode(ep: PlutoEpisode) {
        val show = plutoShow ?: return
        findViewById<TextView>(R.id.ch_name).text = show.name
        findViewById<TextView>(R.id.ch_now).text = "${Format.episodeCode(ep.season, ep.number)}  ·  ${ep.name}"
        findViewById<TextView>(R.id.ch_next).text = listOfNotNull(
            Format.minutes(((ep.durationMs + 30_000) / 60_000).toInt()),
            Format.status(ep.key),
        ).joinToString("  ·  ")
        findViewById<TextView>(R.id.ch_desc).text = ep.description ?: show.description ?: ""
        findViewById<TextView>(R.id.ch_marks).text = "Pluto TV  ·  on demand, with Pluto's ad breaks  ·  ☰ for watched marks"
        ImageLoader.load(art, ep.thumb ?: show.fanart ?: show.poster, Format.dp(this, 420), placeholder = R.drawable.ic_tv)
    }

    private fun showInfo(ch: Channel) {
        val now = Schedule.now(ch.url)
        val next = Schedule.next(ch.url)
        findViewById<TextView>(R.id.ch_name).text = ch.name
        findViewById<TextView>(R.id.ch_now).text = now?.let {
            "${Format.timeOfDay(it.start)} – ${Format.timeOfDay(it.stop)}  ·  ${it.title}" + (it.episode?.let { e -> "  ·  $e" } ?: "")
        } ?: (ch.groups.firstOrNull() ?: "Live")
        findViewById<TextView>(R.id.ch_next).text = next?.let { "Up next: ${it.title}  ·  ${Format.timeOfDay(it.start)}" }
            ?: if (now == null) "No schedule available for this channel" else ""
        findViewById<TextView>(R.id.ch_desc).text = now?.description ?: ""
        findViewById<TextView>(R.id.ch_marks).text = listOfNotNull(
            ch.groups.firstOrNull(),
            "★ Favorite".takeIf { LiveTv.isFavorite(ch) },
            "✓ My channels".takeIf { LiveTv.isMine(ch) },
        ).joinToString("   ·   ")
    }

    private fun updateStrip() {
        val now = System.currentTimeMillis()
        findViewById<TextView>(R.id.strip_date).text = SimpleDateFormat("EEE MM/dd", Locale.getDefault()).format(Date(now))
        findViewById<TextView>(R.id.strip_now).text = "Now  ·  ${Format.timeOfDay(now)}"
    }

    private fun placePreview() {
        if (slot.width == 0) return
        val loc = IntArray(2)
        val rootLoc = IntArray(2)
        slot.getLocationInWindow(loc)
        findViewById<View>(R.id.guide_root).getLocationInWindow(rootLoc)
        val lp = box.layoutParams as FrameLayout.LayoutParams
        val l = loc[0] - rootLoc[0]
        val t = loc[1] - rootLoc[1]
        if (lp.width != slot.width || lp.height != slot.height || lp.leftMargin != l || lp.topMargin != t) {
            lp.width = slot.width
            lp.height = slot.height
            lp.leftMargin = l
            lp.topMargin = t
            box.layoutParams = lp
        }
    }

    // ---- playing

    private fun tune(ch: Channel) {
        if (onDemand) return
        val p = player ?: return
        handler.removeCallbacks(tuneHighlighted)
        if (playing?.url == ch.url) return
        playing = ch
        note.text = "Loading…"
        http.setUserAgent(ch.userAgent ?: LiveActivity.DEFAULT_USER_AGENT)
        http.setDefaultRequestProperties(ch.referrer?.let { mapOf("Referer" to it) } ?: emptyMap())
        p.setMediaItem(MediaItem.Builder().setUri(if (ch.isRemote) Uri.parse(ch.url) else Smb.uri(ch.url)).setMediaId(ch.url).build())
        p.prepare()
        p.playWhenReady = true
        PictureSize.update(playerView, p)
        Settings.lastChannel = ch.url
        Settings.lastChannelList = kind
        handler.removeCallbacks(countWatch)
        counted = ch
        handler.postDelayed(countWatch, 60_000)   // counts toward "most watched" after a minute
    }

    private fun onRowHighlighted(i: Int) {
        index = i
        if (onDemand) {
            episodes.getOrNull(i)?.let { showEpisode(it) }
            return
        }
        val ch = channels.getOrNull(i) ?: return
        showInfo(ch)
        handler.removeCallbacks(tuneHighlighted)
        // A short pause first, so holding Down to scroll doesn't play every channel on the way.
        if (playing?.url != ch.url) handler.postDelayed(tuneHighlighted, TUNE_DELAY_MS)
    }

    private fun enterFull() {
        if (onDemand) {
            episodes.getOrNull(index)?.let { Nav.playWithPrompt(this, it.key, it.name) }
            return
        }
        val ch = channels.getOrNull(index) ?: return
        tune(ch)
        full = true
        // Phone app: no dimming while watching (on the TV the screen saver keeps the screen on).
        if (com.randyflix.Device.isPhone) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        topBar.visibility = View.GONE
        main.visibility = View.INVISIBLE
        val lp = box.layoutParams as FrameLayout.LayoutParams
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT
        lp.leftMargin = 0
        lp.topMargin = 0
        box.layoutParams = lp
        showBanner()
    }

    private fun exitFull() {
        full = false
        buttons?.setVisible(View.GONE)
        if (com.randyflix.Device.isPhone) window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        menu.close()
        banner.visibility = View.GONE
        topBar.visibility = View.VISIBLE
        main.visibility = View.VISIBLE
        placePreview()
        channels.getOrNull(index)?.let { showInfo(it) }
        focusRow(index)
    }

    /** Full screen: Up/Down change channel straight away, wrapping around the category. */
    private fun step(d: Int) {
        if (channels.isEmpty()) return
        index = Math.floorMod(index + d, channels.size)
        tune(channels[index])
        showBanner()
    }

    private fun showBanner() {
        val ch = channels.getOrNull(index) ?: return
        handler.removeCallbacks(hideBanner)
        val now = Schedule.now(ch.url)
        val next = Schedule.next(ch.url)
        findViewById<TextView>(R.id.fs_name).text = ch.name
        findViewById<TextView>(R.id.fs_now).text = now?.let { "Now: ${it.title}" + (it.episode?.let { e -> " · $e" } ?: "") + "  (until ${Format.timeOfDay(it.stop)})" }
            ?: (ch.groups.firstOrNull() ?: "Live")
        findViewById<TextView>(R.id.fs_next).text = listOfNotNull(
            next?.let { "Next: ${it.title} at ${Format.timeOfDay(it.start)}" },
            "${index + 1} of ${channels.size} · ${LiveTv.listName(kind)}",
        ).joinToString("    ")
        ImageLoader.load(findViewById<ImageView>(R.id.fs_logo), ch.logo, Format.dp(this, 120), placeholder = R.drawable.ic_tv)
        banner.visibility = View.VISIBLE
        handler.postDelayed(hideBanner, 4_000)
    }

    /** ☰ while full screen: favorites, My channels, captions, picture size. */
    private fun openMenu() {
        val ch = channels.getOrNull(index) ?: return
        val p = player ?: return
        buttons?.setVisible(View.GONE)
        menu.open {
            val items = ArrayList<PlayerMenu.Item>()
            items += PlayerMenu.Item(if (LiveTv.isFavorite(ch)) "★  Remove from favorites" else "☆  Add to favorites") {
                val was = LiveTv.isFavorite(ch)
                if (!LiveTv.toggleFavorite(ch)) toast("Favorites are full (${LiveTv.MAX_FAVORITES}). Remove one first.")
                else toast(if (was) "Removed from favorites" else "Added to favorites")
            }
            items += PlayerMenu.Item(if (LiveTv.isMine(ch)) "✓  Remove from My channels" else "+  Add to My channels") {
                toast(if (LiveTv.toggleMine(ch)) "Added to My channels" else "Removed from My channels")
            }
            items += TrackChoice.menuItems(p, menu, ::toast)
            items += PictureSize.menuItems(playerView, p, menu)
            ch.name to items
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // ---- touch (phone app, full screen): tap = buttons and channel info, swipe up/down = channel

    private var buttons: com.randyflix.Device.PlayerButtons? = null
    private var touchX = 0f
    private var touchY = 0f

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        val b = buttons
        if (b != null && full && !menu.isOpen) {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { touchX = event.rawX; touchY = event.rawY }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    val far = Format.dp(this, 80)
                    if (Math.abs(dy) > far && Math.abs(dy) > 2 * Math.abs(dx)) {
                        step(if (dy < 0) 1 else -1)   // swipe up = next channel
                        return cancel(event)
                    }
                    if (Math.hypot(dx.toDouble(), dy.toDouble()) < Format.dp(this, 24) && !b.isHit(event)) {
                        if (b.toggle()) showBanner()
                        return cancel(event)
                    }
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    /** Ends the touch for everything underneath without it counting as a tap. */
    private fun cancel(event: android.view.MotionEvent): Boolean {
        val c = android.view.MotionEvent.obtain(event)
        c.action = android.view.MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(c)
        c.recycle()
        return true
    }

    // ---- keys

    private var leftDown = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (full && !screenSaverShowing()) {
            when (menu.dispatchKey(event) { openMenu() }) {
                PlayerMenu.Key.CONSUMED -> return true
                PlayerMenu.Key.TO_PANEL -> return super.dispatchKeyEvent(event)
                PlayerMenu.Key.NOT_MINE -> {}
            }
            val down = event.action == KeyEvent.ACTION_DOWN
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { if (down) step(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (down) step(1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) showBanner(); return true }
                KeyEvent.KEYCODE_BACK -> { if (!down && !event.isCanceled) exitFull(); return true }
            }
            return super.dispatchKeyEvent(event)
        }
        // In the list: Left picks the category, ☰ is the channel's menu.
        if (rows.hasFocus() && !screenSaverShowing()) {
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) leftDown = true
                if (event.action == KeyEvent.ACTION_UP && leftDown) { leftDown = false; chooseCategory() }
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_UP) {
                    if (onDemand) episodeMenu() else channels.getOrNull(index)?.let { Nav.channelMenu(this, it, kind) }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** ☰ on an episode: play, watched / unwatched, or everything up to here watched. */
    private fun episodeMenu() {
        val ep = episodes.getOrNull(index) ?: return
        val watched = Playback.isWatched(ep.key)
        val labels = arrayOf("Play", if (watched) "Mark unwatched" else "Mark watched", "Mark watched up to here", "Mark the whole show unwatched")
        AlertDialog.Builder(this)
            .setTitle("${Format.episodeCode(ep.season, ep.number)} · ${ep.name}")
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> Nav.playWithPrompt(this, ep.key, ep.name)
                    1 -> Playback.setWatched(ep.key, !watched)
                    2 -> episodes.take(index + 1).forEach { Playback.setWatched(it.key, true) }
                    3 -> episodes.forEach { Playback.setWatched(it.key, false) }
                }
                if (which > 0) {
                    adapter.notifyItemRangeChanged(0, adapter.itemCount)
                    showCurrent()
                }
            }
            .show()
    }

    // ---- rows

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>() {
        override fun getItemCount() = rowCount

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RowHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_guide_row, parent, false))

        override fun onBindViewHolder(h: RowHolder, position: Int) {
            if (onDemand) return bindEpisode(h, episodes[position])
            val ch = channels[position]
            val nowMs = System.currentTimeMillis()
            ImageLoader.load(h.logo, ch.logo, Format.dp(this@GuideActivity, 76), placeholder = R.drawable.ic_tv)
            h.name.text = listOfNotNull("★".takeIf { LiveTv.isFavorite(ch) }, ch.name).joinToString(" ")
            val now = Schedule.now(ch.url, nowMs)
            if (now != null) {
                val next = Schedule.next(ch.url, nowMs)
                h.nowCell.visibility = View.VISIBLE
                h.next.visibility = View.VISIBLE
                h.wide.visibility = View.GONE
                h.now.text = now.title + (now.episode?.let { "  ·  $it" } ?: "")
                h.progress.progress = (now.progress(nowMs) * 1000).toInt()
                h.next.text = next?.let { "${it.title}  ·  ${Format.timeOfDay(it.start)}" } ?: ""
            } else {
                h.nowCell.visibility = View.GONE
                h.next.visibility = View.GONE
                h.wide.visibility = View.VISIBLE
                h.wide.text = listOfNotNull(ch.groups.firstOrNull(), "no schedule available").joinToString("  ·  ")
            }
            h.itemView.setOnFocusChangeListener { _, has -> if (has) onRowHighlighted(h.bindingAdapterPosition) }
            h.itemView.setOnClickListener {
                index = h.bindingAdapterPosition
                enterFull()
            }
        }
    }

    /** Episode row: picture | S1E2 | title (with how far you got) | length or watched. */
    private fun bindEpisode(h: RowHolder, ep: PlutoEpisode) {
        ImageLoader.load(h.logo, ep.thumb, Format.dp(this, 76), placeholder = R.drawable.ic_tv)
        val watched = Playback.isWatched(ep.key)
        val resume = Playback.resume(ep.key)
        h.name.text = listOfNotNull("✓".takeIf { watched }, Format.episodeCode(ep.season, ep.number)).joinToString(" ")
        h.nowCell.visibility = View.VISIBLE
        h.next.visibility = View.VISIBLE
        h.wide.visibility = View.GONE
        h.now.text = ep.name
        h.progress.progress = ((resume?.fraction ?: 0f) * 1000).toInt()
        h.next.text = Format.status(ep.key) ?: Format.minutes(((ep.durationMs + 30_000) / 60_000).toInt()) ?: ""
        h.itemView.setOnFocusChangeListener { _, has -> if (has) onRowHighlighted(h.bindingAdapterPosition) }
        h.itemView.setOnClickListener {
            index = h.bindingAdapterPosition
            enterFull()
        }
    }

    private class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
        val logo: ImageView = view.findViewById(R.id.g_logo)
        val name: TextView = view.findViewById(R.id.g_name)
        val nowCell: View = view.findViewById(R.id.g_now_cell)
        val now: TextView = view.findViewById(R.id.g_now)
        val progress: ProgressBar = view.findViewById(R.id.g_progress)
        val next: TextView = view.findViewById(R.id.g_next)
        val wide: TextView = view.findViewById(R.id.g_wide)
    }

    companion object {
        private const val STATE_KIND = "kind"
        private const val TUNE_DELAY_MS = 500L
    }
}

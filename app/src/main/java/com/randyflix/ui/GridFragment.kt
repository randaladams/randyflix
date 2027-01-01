package com.randyflix.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.leanback.widget.BrowseFrameLayout
import androidx.leanback.widget.TitleViewAdapter
import androidx.core.os.bundleOf
import androidx.leanback.app.VerticalGridSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.FocusHighlight
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.leanback.widget.VerticalGridPresenter
import androidx.leanback.widget.VerticalGridView
import com.randyflix.R
import com.randyflix.data.Channel
import com.randyflix.data.Library
import com.randyflix.data.LiveTv
import com.randyflix.data.Movie

/** A poster grid: all movies, all shows, a collection, or search results. */
class GridFragment : VerticalGridSupportFragment() {
    private val items = ArrayObjectAdapter(CardPresenter())
    private var selected: Any? = null
    private var grid: VerticalGridView? = null
    private var letters: LetterBar? = null
    private var columns = 6

    /** The ☰ button: favorites menu on a channel tile. Returns true if handled. */
    fun onMenuKey(): Boolean {
        val ch = selected as? Channel ?: return Nav.itemMenu(   // movies and shows
            requireActivity(), selected,
            changed = { if (isMovieGrid()) reload() else items.notifyArrayItemRangeChanged(0, items.size()) },
            deleted = { selected?.let { gone -> items.remove(gone); updateLetters() } },   // off the grid
            sort = if (isMovieGrid()) ({
                reload()
                val g = Library.activeGenres()
                val shown = if (g.isEmpty()) "all movies" else "${items.size()} movies (" + g.sorted().joinToString(", ") + ")"
                android.widget.Toast.makeText(requireContext(), "Showing $shown · ${com.randyflix.data.MovieSort.currentLabel}", android.widget.Toast.LENGTH_LONG).show()
            }) else null,
        )
        Nav.channelMenu(requireActivity(), ch, LiveTv.LIST_ALL)
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = arguments?.getString(ARG_MODE) ?: MODE_MOVIES
        title = arguments?.getString(ARG_TITLE) ?: getString(R.string.app_name)
        // Channel tiles are wide, so fewer per row.
        val presenter = object : VerticalGridPresenter(FocusHighlight.ZOOM_FACTOR_SMALL) {
            override fun initializeGridViewHolder(vh: VerticalGridPresenter.ViewHolder) {
                super.initializeGridViewHolder(vh)
                grid = vh.gridView
                TouchGrid.attach(vh.gridView, lockSideways = true)
                vh.gridView.setOnKeyInterceptListener { event -> onGridKey(vh.gridView, event) }
            }
        }
        columns = if (mode == MODE_CHANNELS) 3 else 6
        presenter.numberOfColumns = columns
        gridPresenter = presenter
        adapter = items
        onItemViewClickedListener = OnItemViewClickedListener { _, item, _, _ -> Nav.open(requireActivity(), item) }
        setOnItemViewSelectedListener { _, item, _, _ -> selected = item }
        when {
            mode == MODE_CHANNELS -> setItems(LiveTv.all())
            mode == MODE_MOVIES -> setItems(Library.sortedMovies())
            mode == MODE_SHOWS -> setItems(Library.data.shows.sortedBy { it.sortTitle })
            mode.startsWith(MODE_COLLECTION) -> setItems(Library.collection(mode.removePrefix(MODE_COLLECTION)))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!isMovieGrid()) return
        val root = view as? ViewGroup ?: return
        val ctx = view.context
        letters = LetterBar(ctx, jump = ::jumpTo, enterGrid = { grid?.requestFocus() }).also {
            root.addView(it, android.widget.FrameLayout.LayoutParams(
                Format.dp(ctx, LetterBar.WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT, android.view.Gravity.START,
            ).apply {
                marginStart = Format.dp(ctx, 14)
                topMargin = Format.dp(ctx, TopBar.HEIGHT_DP + 6)
                bottomMargin = Format.dp(ctx, 10)
            })
        }
        updateLetters()
    }

    override fun onDestroyView() {
        letters = null
        super.onDestroyView()
    }

    /** The alphabet, when the movies are in title order (in any other order letters mean nothing). */
    private fun updateLetters() {
        val byTitle = com.randyflix.data.MovieSort.current == com.randyflix.data.MovieSort.TITLE
        letters?.show(if (byTitle) items.unmodifiableList<Any>().map { (it as? Movie)?.sortTitle ?: "" } else null)
    }

    private fun jumpTo(position: Int) {
        val g = grid ?: return
        if (position !in 0 until items.size()) return
        TouchGrid.reset(g)
        g.selectedPosition = position
    }

    /**
     * Down with nothing straight below, in a last row that isn't full: Leanback stays put, so the rest
     * of the last row could only be reached from further left. Go to its last tile instead.
     * Right from the last column goes on to the start of the next row. Left from the first column goes
     * to the alphabet.
     */
    private fun onGridKey(g: VerticalGridView, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val at = g.selectedPosition
        val last = items.size() - 1
        if (at !in 0..last) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (at + columns <= last || at / columns == last / columns) return false
                g.setSelectedPositionSmooth(last)
                g.playSoundEffect(android.view.SoundEffectConstants.NAVIGATION_DOWN)
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (at % columns != columns - 1 || at == last) return false
                g.setSelectedPositionSmooth(at + 1)
                g.playSoundEffect(android.view.SoundEffectConstants.NAVIGATION_RIGHT)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT ->
                at % columns == 0 && letters?.focusLetter((items.get(at) as? Movie)?.sortTitle) == true
            else -> false
        }
    }

    /** No Leanback title: the screen's top bar shows where you are. */
    override fun onInflateTitleView(inflater: LayoutInflater, parent: ViewGroup, savedInstanceState: Bundle?): View =
        NoTitle(inflater.context)

    override fun onStart() {
        super.onStart()
        // Leanback sends Up to its (empty) title; let it go to the top bar instead.
        view?.findViewById<BrowseFrameLayout>(androidx.leanback.R.id.grid_frame)?.setOnFocusSearchListener(null)
    }

    override fun onResume() {
        super.onResume()
        if (arguments?.getString(ARG_MODE) == MODE_CHANNELS) {
            // Re-sort: "most watched" order may have changed after watching.
            val list = LiveTv.all()
            if (list != items.unmodifiableList<Any>()) setItems(list)
        } else if (items.size() > 0) {
            items.notifyArrayItemRangeChanged(0, items.size()) // refresh watched marks
        }
    }

    private fun isMovieGrid() = arguments?.getString(ARG_MODE) == MODE_MOVIES

    /** The Movies grid again, in the current order (after sorting or rating). */
    private fun reload() {
        if (isMovieGrid()) setItems(Library.sortedMovies())
    }

    fun setItems(list: List<Any>) {
        TouchGrid.reset(grid)   // a new order starts from Leanback's own position
        items.clear()
        items.addAll(0, list)
        updateLetters()
    }

    companion object {
        const val ARG_MODE = "mode"
        const val ARG_TITLE = "title"
        const val MODE_MOVIES = "movies"
        const val MODE_SHOWS = "shows"
        const val MODE_SEARCH = "search"
        const val MODE_CHANNELS = "channels"
        const val MODE_COLLECTION = "collection:"

        fun newInstance(mode: String, title: String) = GridFragment().apply {
            arguments = bundleOf(ARG_MODE to mode, ARG_TITLE to title)
        }
    }
}

class GridActivity : TvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_container)
        if (savedInstanceState == null) {
            val mode = intent.getStringExtra(GridFragment.ARG_MODE) ?: GridFragment.MODE_MOVIES
            val title = intent.getStringExtra(GridFragment.ARG_TITLE) ?: ""
            supportFragmentManager.beginTransaction()
                .replace(R.id.container, GridFragment.newInstance(mode, title))
                .commit()
        }
        Screen.background(this)
        val mode = intent.getStringExtra(GridFragment.ARG_MODE) ?: GridFragment.MODE_MOVIES
        when {
            mode == GridFragment.MODE_MOVIES -> Screen.topBar(this, Tab.MOVIES)
            mode == GridFragment.MODE_SHOWS -> Screen.topBar(this, Tab.SHOWS)
            mode == GridFragment.MODE_CHANNELS -> Screen.topBar(this, Tab.LIVE, isTabRoot = false)
            else -> Screen.topBar(this, Tab.MOVIES, isTabRoot = false)   // a collection
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            val grid = supportFragmentManager.findFragmentById(R.id.container) as? GridFragment
            if (grid?.onMenuKey() == true) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        fun intent(context: Context, mode: String, title: String): Intent =
            Intent(context, GridActivity::class.java)
                .putExtra(GridFragment.ARG_MODE, mode)
                .putExtra(GridFragment.ARG_TITLE, title)
    }
}

/** An empty stand-in for the Leanback grid's title (the grid needs one to exist). */
@android.annotation.SuppressLint("ViewConstructor")
private class NoTitle(context: Context) : View(context), TitleViewAdapter.Provider {
    private val adapter = object : TitleViewAdapter() {
        override fun getSearchAffordanceView(): View? = null
    }

    init {
        id = androidx.leanback.R.id.browse_title_group
        isFocusable = false
    }

    override fun getTitleViewAdapter(): TitleViewAdapter = adapter
}

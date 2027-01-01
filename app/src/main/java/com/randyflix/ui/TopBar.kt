package com.randyflix.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.randyflix.R

/** The places in the top bar, left to right. */
enum class Tab(val label: String, private val section: String? = null) {
    HOME("Home"), MOVIES("Movies", "movies"), SHOWS("TV Shows", "tv"), MUSIC("Music", "music"),
    LIVE("Live TV", "live"), SEARCH("Search"), FINDER("Movie Finder", "movies"), SETTINGS("Settings");

    /** Hidden in Settings → Sections (Home, Search and Settings never are). */
    val shown: Boolean get() = section == null || com.randyflix.Settings.sectionShown(section)
}

/**
 * The bar across the top of every menu screen: the tabs on the left (the current one marked)
 * and the time, large, on the right. It stays put while the screen scrolls under it.
 *
 * Up from the top of a screen lands on the current tab (not whichever tab is nearest), Left/Right
 * move between tabs and wrap around at the ends, and Down goes back into the screen.
 */
@SuppressLint("ViewConstructor")
class TopBar(
    private val activity: FragmentActivity,
    private val current: Tab,
    /** True when this screen *is* the tab (e.g. the Movies grid), so selecting it does nothing. */
    private val isTabRoot: Boolean,
) : LinearLayout(activity) {
    val clock = ClockView(activity, withDate = false)
    private val tabs = LinkedHashMap<Tab, TextView>()
    private var pressed: Tab? = null

    /** Opens whichever tab is highlighted, if it's not this screen's. */
    private val openFocused = Runnable {
        val tab = tabs.entries.firstOrNull { it.value.isFocused }?.key
        if (tab != null && tab != current) go(tab, focusBar = true)
    }

    private fun isConfirm(keyCode: Int) = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
        keyCode == KeyEvent.KEYCODE_BUTTON_A

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.topbar_bg)
        val side = Format.dp(activity, 40)
        setPadding(side, 0, side, 0)
        descendantFocusability = FOCUS_AFTER_DESCENDANTS

        val shown = Tab.values().filter { it.shown || it == current }
        val tight = shown.size > 7   // with Music too, the tabs need to be closer to leave room for the time
        for (tab in shown) {
            val view = TextView(activity).apply {
                text = tab.label
                textSize = if (tight) 16f else 17f
                setTextColor(ContextCompat.getColorStateList(activity, R.color.tab_text))
                setBackgroundResource(R.drawable.tab_bg)
                val h = Format.dp(activity, if (tight) 9 else 13)
                val v = Format.dp(activity, 6)
                setPadding(h, v, h, v)
                isFocusable = true
                isActivated = tab == current
                if (tab == current) setTypeface(typeface, Typeface.BOLD)
                // Moving onto another tab opens it after a short pause (so holding Right can skip
                // past tabs). The current tab is where you land coming up from the screen, so
                // landing there never opens anything.
                setOnFocusChangeListener { _, has ->
                    removeCallbacks(openFocused)
                    if (has && tab != current) postDelayed(openFocused, OPEN_DELAY_MS)
                }
                // A tap opens it (phones and tablets).
                setOnClickListener { go(tab) }
                // Select opens a tab straight away (only a whole press, down and up, on this tab).
                setOnKeyListener { _, keyCode, event ->
                    if (wrap(tab, keyCode, event)) return@setOnKeyListener true
                    if (!isConfirm(keyCode)) return@setOnKeyListener false
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) pressed = tab
                        KeyEvent.ACTION_UP -> {
                            if (pressed == tab && !event.isCanceled) go(tab)
                            pressed = null
                        }
                    }
                    true
                }
            }
            tabs[tab] = view
            addView(view, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = Format.dp(activity, if (tight) 3 else 6) })
        }
        // At the ends Left/Right wrap around (see wrap), never into the screen below.
        val views = tabs.values.toList()
        views.forEach { it.id = View.generateViewId() }
        views.first().nextFocusLeftId = views.first().id
        views.last().nextFocusRightId = views.last().id

        addView(View(activity), LayoutParams(0, 1, 1f))   // pushes the clock to the right

        // Phone app: a ☰ button for screens whose menu is about the whole screen (a movie or
        // show page, Music, Now playing). On poster grids a long-press on the poster does it.
        if (com.randyflix.Device.isPhone && ((!isTabRoot && activity !is GridActivity) || current == Tab.MUSIC)) {
            val size = Format.dp(activity, 48)
            addView(com.randyflix.Device.menuButton(activity), LayoutParams(size, size).apply {
                marginEnd = Format.dp(activity, 20)
            })
        }
        clock.apply {
            background = null
            textSize = 34f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setPadding(0, 0, 0, 0)
        }
        addView(clock, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /**
     * Left on the first tab goes to the last, Right on the last to the first. Only on a new press:
     * holding the button still stops at the end, so it's easy to run to Home or Settings.
     */
    private fun wrap(tab: Tab, keyCode: Int, event: KeyEvent): Boolean {
        val to = when {
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT && tab == tabs.keys.first() -> tabs.values.last()
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && tab == tabs.keys.last() -> tabs.values.first()
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && to.requestFocus()) {
            playSoundEffect(
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) android.view.SoundEffectConstants.NAVIGATION_LEFT
                else android.view.SoundEffectConstants.NAVIGATION_RIGHT
            )
        }
        return true
    }

    /** Down from any tab goes straight to [view] (e.g. the search field), not the nearest thing below. */
    fun downTo(view: View) {
        tabs.values.forEach { it.nextFocusDownId = view.id }
    }

    /**
     * Moves the highlight to this screen's tab. Returns false when that isn't possible: on a
     * touchscreen there is no highlight, so callers then do the normal thing (leave the screen).
     */
    fun focusCurrent(): Boolean = tabs[current]?.requestFocus() == true

    /** Coming from the screen below, only the current tab can take focus. */
    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        if (hasFocus()) super.addFocusables(views, direction, focusableMode)
        else tabs[current]?.takeIf { it.isShown }?.let { views += it }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(openFocused)
        super.onDetachedFromWindow()
    }

    /** [focusBar]: the new screen starts with the highlight on its tab, so you can keep moving along the bar. */
    private fun go(tab: Tab, focusBar: Boolean = false) {
        if (tab == current && isTabRoot) return
        if (activity is MainActivity) {
            MainActivity.openTab(activity, tab, focusBar)
        } else {
            // Every tab sits directly on top of Home, so Back from any of them goes Home.
            activity.startActivity(
                Intent(activity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_TAB, tab.name)
                    .putExtra(EXTRA_FOCUS_BAR, focusBar)
            )
            activity.overridePendingTransition(0, 0)
        }
    }

    companion object {
        /** Height of the bar; screens keep their content below this. */
        const val HEIGHT_DP = 72
        const val EXTRA_FOCUS_BAR = "focus_bar"
        private const val OPEN_DELAY_MS = 450L

        fun add(activity: FragmentActivity, current: Tab, isTabRoot: Boolean): TopBar {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val bar = TopBar(activity, current, isTabRoot)
            // On a tab's own screen (Movies, TV Shows, Live TV, Search, Settings), Back goes up to
            // the bar first. Home has its own version (Back there asks to exit).
            if (isTabRoot && activity is TvActivity && activity !is MainActivity) activity.backToTopBar(bar)
            root.addView(bar, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Format.dp(activity, HEIGHT_DP), Gravity.TOP,
            ))
            // Opened by moving along the bar: keep the highlight on the bar. A short wait lets
            // the screen finish putting its own first highlight in place.
            if (activity.intent.getBooleanExtra(EXTRA_FOCUS_BAR, false)) {
                activity.intent.removeExtra(EXTRA_FOCUS_BAR)
                bar.postDelayed({ bar.focusCurrent() }, 150)
            }
            return bar
        }

        fun intentFor(context: Context, tab: Tab): Intent? = when (tab) {
            Tab.HOME -> null
            Tab.MOVIES -> GridActivity.intent(context, GridFragment.MODE_MOVIES, "Movies")
            Tab.SHOWS -> GridActivity.intent(context, GridFragment.MODE_SHOWS, "TV Shows")
            Tab.MUSIC -> Intent(context, MusicActivity::class.java)
            Tab.LIVE -> Intent(context, GuideActivity::class.java)
            Tab.SEARCH -> Intent(context, SearchActivity::class.java)
            Tab.FINDER -> Intent(context, FinderActivity::class.java)
            Tab.SETTINGS -> Intent(context, SettingsActivity::class.java)
        }
    }
}

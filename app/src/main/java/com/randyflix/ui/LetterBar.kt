package com.randyflix.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.randyflix.R

/**
 * The alphabet down the left side of the Movies grid: "#" (titles starting with a number) and each
 * letter some movie starts with. Left from the first column lands on the current movie's letter;
 * Up/Down there bring that letter's movies into view, and Select or Right goes into the grid. On the
 * phone, tap a letter or slide a finger along them.
 */
@SuppressLint("ViewConstructor")
class LetterBar(
    context: Context,
    /** Bring the item at this position into view. */
    private val jump: (Int) -> Unit,
    /** Put the highlight in the grid. */
    private val enterGrid: () -> Unit,
) : LinearLayout(context) {
    private class Letter(val char: Char, val position: Int, val view: TextView)

    private var letters: List<Letter> = emptyList()
    private var pending: Letter? = null
    private var touched: Letter? = null
    private val jumpNow = Runnable {
        pending?.let { jump(it.position) }
        pending = null
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        visibility = View.GONE
    }

    /** [sortTitles] in the order shown; null hides the bar (the grid isn't in title order). */
    fun show(sortTitles: List<String>?) {
        removeCallbacks(jumpNow)
        pending = null
        touched = null
        removeAllViews()
        val first = LinkedHashMap<Char, Int>()
        sortTitles?.forEachIndexed { i, t -> letterOf(t).let { if (it !in first) first[it] = i } }
        letters = if (first.size < 2) emptyList() else first.map { (c, i) -> Letter(c, i, letterView(c)) }
        letters.forEach { l ->
            addView(l.view, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            l.view.setOnFocusChangeListener { _, has ->
                // A short wait, so holding Up or Down runs along the letters smoothly.
                if (has) {
                    pending = l
                    removeCallbacks(jumpNow)
                    postDelayed(jumpNow, 200)
                }
            }
            l.view.setOnKeyListener { _, key, event -> onLetterKey(key, event) }
        }
        visibility = if (letters.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Highlights the letter of [sortTitle]. False if the bar isn't showing. */
    fun focusLetter(sortTitle: String?): Boolean {
        if (letters.isEmpty()) return false
        val c = sortTitle?.let { letterOf(it) }
        val l = letters.firstOrNull { it.char == c } ?: letters.first()
        val ok = l.view.requestFocus()
        // Already on this letter's movies: stay where we are until another letter is chosen.
        removeCallbacks(jumpNow)
        pending = null
        return ok
    }

    private fun onLetterKey(key: Int, event: KeyEvent): Boolean {
        when (key) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                // On the way up, so the movie doesn't get the rest of the press and open.
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) enter()
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.action == KeyEvent.ACTION_DOWN) enter()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> return true
            // Up from the first letter goes on to the top bar; Down stops at the last.
            KeyEvent.KEYCODE_DPAD_DOWN -> return letters.last().view.isFocused
        }
        return false
    }

    private fun enter() {
        removeCallbacks(jumpNow)
        jumpNow.run()
        enterGrid()
    }

    private fun letterView(c: Char) = TextView(context).apply {
        text = c.toString()
        textSize = 13f
        includeFontPadding = false
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(ContextCompat.getColorStateList(context, R.color.tab_text))
        setBackgroundResource(R.drawable.tab_bg)
        contentDescription = if (c == '#') "Numbers" else c.toString()
        isFocusable = true
    }

    // The highlight only gets here by way of focusLetter, never by being the nearest thing.
    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        if (hasFocus()) super.addFocusables(views, direction, focusableMode)
    }

    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean = false

    // ---- touch

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val l = letters.firstOrNull { event.y < it.view.bottom } ?: letters.lastOrNull() ?: return true
                if (l !== touched) {
                    touched?.view?.isActivated = false
                    touched = l
                    l.view.isActivated = true
                    jump(l.position)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touched?.view?.isActivated = false
                touched = null
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(jumpNow)
        super.onDetachedFromWindow()
    }

    companion object {
        const val WIDTH_DP = 34

        /** Sort titles are lowercase without accents or a leading "the" (Scanner.sortKey). */
        private fun letterOf(sortTitle: String): Char =
            sortTitle.firstOrNull()?.uppercaseChar()?.takeIf { it in 'A'..'Z' } ?: '#'
    }
}

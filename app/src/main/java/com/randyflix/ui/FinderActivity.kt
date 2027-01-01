package com.randyflix.ui

import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.randyflix.R
import com.randyflix.data.Movie
import com.randyflix.data.MovieFinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Movie Finder tab: a few questions ([MovieFinder]), one screen each, then the movies that fit.
 * Select answers and goes straight on; the default is already highlighted, so pressing Select over
 * and over is enough. Back goes to the question before.
 */
class FinderActivity : TvActivity() {
    private lateinit var bar: TopBar
    private lateinit var grid: GridFragment
    private lateinit var asking: View
    private lateinit var found: View
    private var finder: MovieFinder? = null
    /** The question showing; questions.size = the results. */
    private var step = 0
    private var results: List<Movie> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_finder)
        val existing = supportFragmentManager.findFragmentById(R.id.container) as? GridFragment
        grid = existing ?: GridFragment.newInstance(GridFragment.MODE_SEARCH, "Results").also {
            supportFragmentManager.beginTransaction().replace(R.id.container, it).commitNow()
        }
        Screen.background(this)
        // Opened by moving along the top bar: the highlight stays there until Down is pressed.
        val fromBar = intent.getBooleanExtra(TopBar.EXTRA_FOCUS_BAR, false)
        bar = Screen.topBar(this, Tab.FINDER)
        Screen.noFocusOnScrollers(this)

        asking = findViewById(R.id.asking)
        found = findViewById(R.id.found)
        findViewById<View>(R.id.pick).setOnClickListener { results.randomOrNull()?.let { Nav.open(this, it) } }
        findViewById<View>(R.id.restart).setOnClickListener { start(focus = true) }
        start(focus = !fromBar)
    }

    /** From the first question, with no answers. The library is read again, so watched marks are current. */
    private fun start(focus: Boolean) {
        lifecycleScope.launch {
            finder = withContext(Dispatchers.Default) { MovieFinder.load() }
            show(0, focus)
        }
    }

    private fun show(to: Int, focus: Boolean = true) {
        val f = finder ?: return
        step = to.coerceIn(0, f.questions.size)
        val done = step == f.questions.size
        if (done) showResults(f) else showQuestion(f, focus)
    }

    private fun showQuestion(f: MovieFinder, focus: Boolean) {
        val q = f.questions[step]
        found.visibility = View.GONE
        asking.visibility = View.VISIBLE
        findViewById<TextView>(R.id.step).text =
            if (f.isEmpty) "There are no movies in the library yet." else "Question ${step + 1} of ${f.questions.size}"
        findViewById<TextView>(R.id.question).text = q.title

        val counts = f.counts(step)
        val buttons = q.choices.mapIndexed { i, c ->
            choiceButton("${c.label}  (${counts[i]})", counts[i] > 0).apply {
                isActivated = i == f.answers[step]   // the answer given before, when coming back
                setOnClickListener {
                    f.answers[step] = i
                    show(step + 1)
                }
            }
        }
        val box = findViewById<LinearLayout>(R.id.choices)
        box.removeAllViews()
        buttons.chunked(PER_ROW).forEach { part ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in 0 until PER_ROW) {
                val view = part.getOrNull(k) ?: View(this)   // keeps a short row's buttons the same width
                row.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = Format.dp(this@FinderActivity, 12)
                    bottomMargin = Format.dp(this@FinderActivity, 10)
                })
            }
            box.addView(row)
        }
        findViewById<View>(R.id.scroller).scrollTo(0, 0)
        // The highlight starts on the answer given before, or else the default (the first choice).
        val target = buttons.firstOrNull { it.isActivated && it.isEnabled } ?: buttons.firstOrNull { it.isEnabled }
        if (target != null) {
            target.id = View.generateViewId()
            bar.downTo(target)   // from the top bar too, not the button nearest the tab
        }
        if (focus && target?.requestFocus() != true) bar.focusCurrent()
    }

    private fun choiceButton(label: String, possible: Boolean) = Button(this, null, 0, R.style.TvButton).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        isSingleLine = true
        val side = Format.dp(context, 8)
        setPadding(side, Format.dp(context, 9), side, Format.dp(context, 9))
        setBackgroundResource(R.drawable.finder_choice_bg)
        isEnabled = possible
        isFocusable = possible
        if (!possible) alpha = 0.35f
    }

    private fun showResults(f: MovieFinder) {
        results = f.results()
        asking.visibility = View.GONE
        found.visibility = View.VISIBLE
        val n = if (results.size == 1) "1 movie" else "${results.size} movies"
        findViewById<TextView>(R.id.summary).text = listOf(n, f.summary()).filter { it.isNotEmpty() }.joinToString("  ·  ")
        findViewById<View>(R.id.pick).requestFocus()   // until the posters are there
        grid.setItems(results)
        found.post { if (results.isNotEmpty() && found.visibility == View.VISIBLE) grid.view?.requestFocus() }
    }

    private var backDown = false

    /** Back goes to the question before; on the first one, up to the top bar like every tab. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && step > 0 && !bar.hasFocus() && !screenSaverShowing()) {
            saverPoke()
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) backDown = true
            if (event.action == KeyEvent.ACTION_UP) {
                if (backDown && !event.isCanceled) show(step - 1)
                backDown = false
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** ☰ on a result: the movie's menu. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU && found.visibility == View.VISIBLE && grid.onMenuKey()) return true
        return super.onKeyDown(keyCode, event)
    }

    private companion object {
        const val PER_ROW = 4
    }
}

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
 * Every question can be skipped, and Back goes to the one before.
 */
class FinderActivity : TvActivity() {
    private lateinit var bar: TopBar
    private lateinit var grid: GridFragment
    private lateinit var asking: View
    private lateinit var found: View
    private lateinit var count: TextView
    private lateinit var next: Button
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
        count = findViewById(R.id.count)
        next = findViewById(R.id.next)
        next.setOnClickListener { show(step + 1) }
        findViewById<View>(R.id.any).setOnClickListener {
            finder?.answers?.get(step)?.clear()
            show(step + 1)
        }
        findViewById<View>(R.id.previous).setOnClickListener { show(step - 1) }
        findViewById<View>(R.id.surprise).setOnClickListener { results.randomOrNull()?.let { Nav.open(this, it) } }
        findViewById<View>(R.id.change).setOnClickListener { show(0) }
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
        val picked = f.answers[step]
        found.visibility = View.GONE
        asking.visibility = View.VISIBLE
        findViewById<TextView>(R.id.step).text = "Question ${step + 1} of ${f.questions.size}"
        findViewById<TextView>(R.id.question).text = q.title
        findViewById<TextView>(R.id.hint).text =
            if (f.isEmpty) "There are no movies in the library yet." else q.hint
        findViewById<View>(R.id.previous).visibility = if (step > 0) View.VISIBLE else View.GONE
        next.visibility = if (q.several) View.VISIBLE else View.GONE
        val counts = f.counts(step)

        val box = findViewById<LinearLayout>(R.id.choices)
        box.removeAllViews()
        val buttons = q.choices.mapIndexed { i, c -> choiceButton("${c.label}  (${counts[i]})", counts[i] > 0) }
        fun update() {
            buttons.forEachIndexed { i, b -> b.isActivated = i in picked }
            next.isEnabled = picked.isNotEmpty()
            next.isFocusable = picked.isNotEmpty()
            next.alpha = if (picked.isNotEmpty()) 1f else 0.4f
            val n = f.matches(step)
            count.text = if (n == 1) "1 movie matches" else "$n movies match"
        }
        buttons.forEachIndexed { i, b ->
            b.setOnClickListener {
                if (q.several) {
                    if (!picked.remove(i)) picked.add(i)
                    update()
                } else {
                    picked.clear()
                    picked.add(i)
                    show(step + 1)
                }
            }
        }
        update()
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
        if (focus) {
            val target = buttons.firstOrNull { it.isActivated } ?: buttons.firstOrNull { it.isEnabled }
            (target ?: findViewById<View>(R.id.any)).requestFocus()
        }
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
        findViewById<View>(R.id.surprise).requestFocus()   // until the posters are there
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

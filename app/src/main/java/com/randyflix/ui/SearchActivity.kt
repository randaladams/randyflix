package com.randyflix.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import com.randyflix.R
import androidx.lifecycle.lifecycleScope
import com.randyflix.Settings
import com.randyflix.data.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchActivity : TvActivity() {
    private lateinit var grid: GridFragment
    private var searchJob: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        val existing = supportFragmentManager.findFragmentById(R.id.container) as? GridFragment
        grid = existing ?: GridFragment.newInstance(GridFragment.MODE_SEARCH, "Results").also {
            supportFragmentManager.beginTransaction().replace(R.id.container, it).commitNow()
        }

        Screen.background(this)
        val bar = Screen.topBar(this, Tab.SEARCH)

        val query = findViewById<EditText>(R.id.query)
        bar.downTo(query)
        noResults(true)
        val note = findViewById<android.widget.TextView>(R.id.search_note)
        val names = findViewById<android.widget.Button>(R.id.names_toggle)
        fun showNames() {
            names.text = if (Settings.searchPeople) "Names: On" else "Names: Off"
            note.text = if (Settings.searchPeople) "Searches titles, people (cast, directors, writers) and music."
            else "Searches titles and music only (faster)."
        }
        showNames()
        names.setOnClickListener {
            Settings.searchPeople = !Settings.searchPeople
            showNames()
        }
        // Down from the field goes to the switch, Up from the switch back to the field.
        findViewById<EditText>(R.id.query).nextFocusDownId = R.id.names_toggle
        names.nextFocusUpId = R.id.query
        // Landing on the field opens the keyboard (no need to press Select first).
        query.setOnFocusChangeListener { v, has ->
            if (has) v.postDelayed({
                if (v.hasFocus()) (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(v, 0)
            }, 200)
        }
        // Search only when Enter/Search is pressed; querying on every keystroke is too slow on the stick.
        query.setOnEditorActionListener { v, actionId, event ->
            val enterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER || event?.keyCode == KeyEvent.KEYCODE_DPAD_CENTER
            if (enterKey && event?.action != KeyEvent.ACTION_DOWN) return@setOnEditorActionListener true
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enterKey) {
                val text = v.text.toString()
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                note.text = "Searching…"
                // Off the main thread, so the screen never freezes while it looks.
                searchJob?.cancel()
                searchJob = lifecycleScope.launch {
                    val results = withContext(Dispatchers.Default) { Library.search(text) }
                    grid.setItems(results)
                    noResults(results.isEmpty())
                    note.text = if (results.isEmpty()) "Nothing found for \"$text\"." else "${results.size} found for \"$text\"."
                    if (results.isNotEmpty()) grid.view?.requestFocus()
                }
                true
            } else false
        }
        query.requestFocus()
    }

    /** ☰ on a result: IMDb info. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU && grid.onMenuKey()) return true
        return super.onKeyDown(keyCode, event)
    }

    /**
     * With no results the (empty) grid could take the highlight with nothing to show for it, and
     * the field above would seem unreachable. It only takes the highlight when it has results.
     */
    private fun noResults(empty: Boolean) {
        val root = grid.view as? ViewGroup ?: return
        root.descendantFocusability = if (empty) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        root.findViewById<View>(androidx.leanback.R.id.grid_frame)?.isFocusable = !empty
    }
}

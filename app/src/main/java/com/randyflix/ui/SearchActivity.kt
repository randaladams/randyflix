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
        // Opened from a name on the IMDb page: Back then returns to that page.
        val person = intent.getStringExtra(EXTRA_PERSON)
        val bar = Screen.topBar(this, Tab.SEARCH, isTabRoot = person == null)

        val query = findViewById<EditText>(R.id.query)
        noResults(true)
        val note = findViewById<android.widget.TextView>(R.id.search_note)
        val names = findViewById<android.widget.Button>(R.id.names_toggle)
        bar.downTo(names)   // choose Names on or off first; Down again is the field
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
        // The switch is above the field: Up from the field goes to it, Down from it back to the field.
        query.nextFocusUpId = R.id.names_toggle
        names.nextFocusDownId = R.id.query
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
        // The switch comes first, not the field (landing on the field opens the keyboard).
        names.requestFocus()
        if (person != null) {
            query.setText(person)
            note.text = "Searching…"
            searchJob = lifecycleScope.launch {
                val results = withContext(Dispatchers.Default) { Library.withPerson(person) }
                grid.setItems(results)
                noResults(results.isEmpty())
                note.text = when (results.size) {
                    0 -> "Nothing found with $person."
                    1 -> "1 title with $person."
                    else -> "${results.size} titles with $person."
                }
                if (results.isNotEmpty()) grid.view?.requestFocus()
            }
        }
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

    companion object {
        private const val EXTRA_PERSON = "person"

        /** Everything in the library with this actor, director or writer. */
        fun personIntent(context: android.content.Context, name: String) =
            android.content.Intent(context, SearchActivity::class.java).putExtra(EXTRA_PERSON, name)
    }
}

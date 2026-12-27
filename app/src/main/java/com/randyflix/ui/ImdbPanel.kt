package com.randyflix.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.randyflix.Device
import com.randyflix.R
import com.randyflix.data.ContinueItem
import com.randyflix.data.EpisodeRef
import com.randyflix.data.Imdb
import com.randyflix.data.Movie
import com.randyflix.data.Show
import java.net.URLEncoder
import java.text.NumberFormat

/**
 * ☰ → IMDb info: rating, votes, genres, runtime, director, writers and cast from IMDb's datasets
 * (imdb.json, made on the Pi), with a QR code to the IMDb page to open on a phone. A title the Pi
 * couldn't match gets a QR code to an IMDb search for it instead.
 */
object ImdbPanel {
    /** For a movie, show, episode or Continue Watching tile. Returns false for anything else. */
    fun showFor(activity: Activity, item: Any?): Boolean {
        when (item) {
            is Movie -> show(activity, item.title, item.year, Imdb.movie(item), null, item.poster, item.plot)
            is Show -> show(activity, item.title, item.year, Imdb.show(item), null, item.poster, item.plot)
            is EpisodeRef -> show(activity, item.show.title, item.show.year, Imdb.show(item.show),
                "${Format.episodeCode(item.episode.season, item.episode.episode)} · ${item.episode.title}",
                item.show.poster, item.episode.plot ?: item.show.plot)
            is ContinueItem -> return showFor(activity, item.target)
            else -> return false
        }
        return true
    }

    /**
     * Fills the whole screen: poster and QR code on the left, everything else to the right of them,
     * the cast in two columns. If it still doesn't fit, Up/Down scroll it. Select on a name
     * searches for that person; Back closes the page.
     */
    private fun show(
        activity: Activity, title: String, year: Int?, info: Imdb.Info?, episode: String?, poster: String?, plot: String?,
    ) {
        val dp = { v: Int -> Format.dp(activity, v) }
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val body = Color.rgb(0xDD, 0xDD, 0xE2)
        val dim = Color.rgb(0xBB, 0xC2, 0xCC)
        fun textView(s: CharSequence, size: Float, bold: Boolean = false, color: Int = body) = TextView(activity).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val text = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        var firstName: View? = null
        /** A name that opens Search with everything that person is in. Back returns to this page. */
        fun nameView(name: String): TextView = textView(name, 14f).apply {
            setTextColor(ContextCompat.getColorStateList(activity, R.color.btn_text))
            setBackgroundResource(R.drawable.tab_bg)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            isFocusable = true
            defaultFocusHighlightOff(this)
            setOnClickListener {
                activity.startActivity(SearchActivity.personIntent(activity, name))
                // The player starts again on return; it shouldn't play behind this page.
                if (activity is PlayerActivity) dialog.dismiss()
            }
            if (firstName == null) firstName = this
        }
        /** "Directed by" and the names, three to a line. */
        fun credits(label: String, names: List<String>, top: Int) = names.chunked(3).forEachIndexed { i, part ->
            text.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(if (i == 0) top else 1), 0, 0)
                addView(textView(if (i == 0) label else "", 14f, color = dim), LinearLayout.LayoutParams(dp(82), wrap))
                part.forEach { addView(nameView(it)) }
            })
        }
        fun line(s: String, size: Float = 15f, bold: Boolean = false, top: Int = 5, color: Int = body): TextView =
            textView(s, size, bold, color).also {
                it.setPadding(0, dp(top), 0, 0)
                text.addView(it)
            }

        val heading = (info?.title ?: title) + ((info?.year ?: year)?.let { " ($it)" } ?: "")
        line(heading, 26f, bold = true, top = 0, color = Color.WHITE)
        episode?.let { line(it, 16f, top = 2) }
        if (info != null) {
            val nf = NumberFormat.getIntegerInstance()
            info.rating?.let { r ->
                line("★ %.1f / 10".format(r) + (info.votes?.let { "   ·   ${nf.format(it)} votes on IMDb" } ?: ""),
                    18f, color = Color.rgb(0xF5, 0xC5, 0x18))
            }
            val facts = listOfNotNull(
                typeLabel(info.type),
                info.genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
                info.runtime?.let { if (it >= 60) "${it / 60} hr ${it % 60} min" else "$it min" },
            )
            if (facts.isNotEmpty()) line(facts.joinToString("   ·   "))
        }
        plot?.takeIf { it.isNotBlank() }?.let { line(it.trim(), 14f, top = 8) }
        if (info == null) {
            line("Not matched on IMDb yet.", 16f, top = 14)
            line("The Pi's weekly IMDb update adds titles it can match by the IMDb ID in the .nfo or the folder's name and year. Scan the code to search IMDb for it now.", 14f)
        } else {
            credits("Directed by", info.directors, 8)
            credits("Written by", info.writers, 2)
            if (info.cast.isNotEmpty()) {
                line("Cast", 16f, bold = true, top = 8, color = Color.WHITE)
                line("Select any name to see what else they're in.", 12f, top = 0, color = dim)
                // Two columns, read down the first and then the second.
                val rows = (info.cast.size + 1) / 2
                val columns = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                info.cast.chunked(rows).forEach { part ->
                    val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                    for ((name, role) in part) {
                        column.addView(LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(2), dp(12), 0)
                            addView(nameView(name))
                            addView(textView(role, 13f, color = dim).apply { setPadding(dp(4), 0, 0, 0) },
                                LinearLayout.LayoutParams(0, wrap, 1f))
                        })
                    }
                    columns.addView(column, LinearLayout.LayoutParams(0, wrap, 1f))
                }
                text.addView(columns, LinearLayout.LayoutParams(match, wrap))
            }
        }

        val link = info?.url
            ?: "https://www.imdb.com/find/?q=" + URLEncoder.encode(title + (year?.let { " $it" } ?: ""), "UTF-8")
        val qrSize = dp(130)
        val left = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            if (!poster.isNullOrEmpty()) {
                val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                addView(image, LinearLayout.LayoutParams(dp(180), dp(270)).apply { bottomMargin = dp(12) })
                ImageLoader.load(image, poster, dp(180))
            }
            addView(ImageView(activity).apply {
                setImageBitmap(qrCode(link, qrSize))
                setBackgroundColor(Color.WHITE)
                setPadding(dp(7), dp(7), dp(7), dp(7))
            }, LinearLayout.LayoutParams(qrSize + dp(14), qrSize + dp(14)))
            addView(textView(if (info != null) "Scan with your phone\nfor the IMDb page" else "Scan with your phone\nto search IMDb", 12f, color = dim).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(5), 0, 0)
            })
        }

        val scroll = ScrollView(activity).apply {
            // The highlight is on the names; with none, the page itself has it, so Up/Down still scroll.
            isFocusable = firstName == null
            isFocusableInTouchMode = firstName == null
            defaultFocusHighlightOff(this)
            addView(text, ViewGroup.LayoutParams(match, wrap))
            setOnKeyListener { _, key, event ->
                val select = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                if (select && event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.dismiss()
                select
            }
        }
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(40), dp(26), dp(32), dp(22))
            addView(left, LinearLayout.LayoutParams(dp(180), wrap))
            addView(scroll, LinearLayout.LayoutParams(0, match, 1f).apply { marginStart = dp(30) })
        }
        val close = textView(if (Device.isPhone) "✕" else "Back to close", if (Device.isPhone) 24f else 12f, color = dim).apply {
            setPadding(dp(16), dp(10), dp(24), dp(16))
            if (Device.isPhone) setOnClickListener { dialog.dismiss() }
            isFocusable = false
        }
        dialog.setContentView(FrameLayout(activity).apply {
            setBackgroundColor(Color.rgb(0x10, 0x13, 0x18))
            addView(page, FrameLayout.LayoutParams(match, match))
            addView(close, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END))
        })
        dialog.show()
        dialog.window?.let { w ->
            w.setLayout(match, match)
            if (Device.isPhone) WindowCompat.getInsetsController(w, w.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
        (firstName ?: scroll).requestFocus()
    }

    /** Newer Android tints a focused view; the page isn't something to highlight. */
    private fun defaultFocusHighlightOff(v: View) {
        if (Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false
    }

    private fun typeLabel(t: String?) = when (t) {
        "movie" -> "Movie"
        "tvMovie" -> "TV movie"
        "tvSeries" -> "TV series"
        "tvMiniSeries" -> "Mini-series"
        "tvSpecial" -> "TV special"
        "video" -> "Video"
        "short" -> "Short"
        else -> null
    }

    /** Black-on-white QR code for [text], [size] pixels square. */
    private fun qrCode(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}

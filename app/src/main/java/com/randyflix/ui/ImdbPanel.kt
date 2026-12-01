package com.randyflix.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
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
            is Movie -> show(activity, item.title, item.year, Imdb.movie(item), null)
            is Show -> show(activity, item.title, item.year, Imdb.show(item), null)
            is EpisodeRef -> show(activity, item.show.title, item.show.year, Imdb.show(item.show),
                "${Format.episodeCode(item.episode.season, item.episode.episode)} · ${item.episode.title}")
            is ContinueItem -> return showFor(activity, item.target)
            else -> return false
        }
        return true
    }

    private fun show(activity: Activity, title: String, year: Int?, info: Imdb.Info?, episode: String?) {
        val dp = { v: Int -> Format.dp(activity, v) }
        val text = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun line(s: String, size: Float = 15f, bold: Boolean = false, top: Int = 6, color: Int = Color.rgb(0xDD, 0xDD, 0xE2)) {
            text.addView(TextView(activity).apply {
                this.text = s
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(top), 0, 0)
            })
        }
        val heading = (info?.title ?: title) + ((info?.year ?: year)?.let { " ($it)" } ?: "")
        line(heading, 22f, bold = true, top = 0, color = Color.WHITE)
        episode?.let { line(it, 15f, top = 2) }
        if (info == null) {
            line("Not matched on IMDb yet.", 16f, top = 14)
            line("The Pi's weekly IMDb update adds titles it can match by the IMDb ID in the .nfo or the folder's name and year. Scan the code to search IMDb for it now.", 14f)
        } else {
            val nf = NumberFormat.getIntegerInstance()
            info.rating?.let { r ->
                line("★ %.1f / 10".format(r) + (info.votes?.let { "   ·   ${nf.format(it)} votes on IMDb" } ?: ""), 18f, top = 12, color = Color.rgb(0xF5, 0xC5, 0x18))
            }
            val facts = listOfNotNull(
                typeLabel(info.type),
                info.genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
                info.runtime?.let { if (it >= 60) "${it / 60} hr ${it % 60} min" else "$it min" },
            )
            if (facts.isNotEmpty()) line(facts.joinToString("   ·   "))
            if (info.directors.isNotEmpty()) line("Directed by " + info.directors.joinToString(", "), top = 12)
            if (info.writers.isNotEmpty()) line("Written by " + info.writers.joinToString(", "))
            if (info.cast.isNotEmpty()) {
                line("Cast", 15f, bold = true, top = 12, color = Color.WHITE)
                for ((name, role) in info.cast) line(if (role.isBlank()) name else "$name  —  $role", 14f, top = 2)
            }
        }

        val link = info?.url
            ?: "https://www.imdb.com/find/?q=" + URLEncoder.encode(title + (year?.let { " $it" } ?: ""), "UTF-8")
        val qrSize = dp(200)
        val qr = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(activity).apply {
                setImageBitmap(qrCode(link, qrSize))
                setBackgroundColor(Color.WHITE)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }, LinearLayout.LayoutParams(qrSize + dp(16), qrSize + dp(16)))
            addView(TextView(activity).apply {
                this.text = if (info != null) "Scan with your phone\nfor the IMDb page" else "Scan with your phone\nto search IMDb"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(0xBB, 0xC2, 0xCC))
                setPadding(0, dp(8), 0, 0)
            })
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(28), dp(24), dp(28), dp(8))
            addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(qr, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = dp(28) })
        }
        val dialog = AlertDialog.Builder(activity)
            .setView(root)
            .setPositiveButton("Close", null)
            .create()
        dialog.show()
        dialog.window?.setLayout(dp(860), ViewGroup.LayoutParams.WRAP_CONTENT)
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

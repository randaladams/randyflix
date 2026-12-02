package com.randyflix.data

import android.content.Context
import com.randyflix.Settings
import com.randyflix.smb.Smb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * TV schedules for the live channels, from guide.json in the RandyFlix folder. The Pi makes that
 * file every 6 hours from free program listings (pi/guide_update.py), keyed by each channel's
 * stream address. Kept on the Firestick too, so it's there before the share has been read.
 */
object Schedule {
    class Program(val start: Long, val stop: Long, val title: String, val episode: String?, val description: String?) {
        /** How far through it is at [now], 0..1. */
        fun progress(now: Long): Float = if (stop > start) ((now - start).toFloat() / (stop - start)).coerceIn(0f, 1f) else 0f
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var cache: File
    @Volatile private var byUrl: Map<String, List<Program>> = emptyMap()
    @Volatile private var lastRead = 0L      // last successful read from the share
    @Volatile private var lastTry = 0L
    @Volatile private var reading = false

    /** Why the last read failed (for Settings → About), or null. */
    @Volatile var error: String? = null
        private set

    /** When the Pi last made guide.json ("2026-12-01T18:26"), or null. */
    @Volatile var updated: String? = null
        private set

    /** Channels with a schedule. */
    val count: Int get() = byUrl.size

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    fun load(context: Context) {
        cache = File(context.filesDir, "guide.json")
        scope.launch { runCatching { if (cache.exists()) parse(cache.readText()) } }
    }

    /**
     * Re-reads guide.json from the share: after half an hour since the last good read, or [force].
     * A failed read is tried again on the next call (at most once a minute), not half an hour later.
     */
    fun refresh(force: Boolean = false) {
        val folder = Settings.appFolder
        if (folder.isBlank() || reading) return
        val now = System.currentTimeMillis()
        if (!force && now - lastRead < 30 * 60_000) return
        if (now - lastTry < 60_000) return
        lastTry = now
        reading = true
        scope.launch {
            try {
                val text = Smb.readBytes("$folder/guide.json").toString(Charsets.UTF_8)
                parse(text)
                lastRead = System.currentTimeMillis()
                error = null
                runCatching { cache.writeText(text) }
            } catch (e: Throwable) {
                error = "guide.json in $folder: " + if (e is Exception) Scanner.describe(e) else e.toString()
            } finally {
                reading = false
            }
        }
    }

    fun has(url: String): Boolean = byUrl[url]?.isNotEmpty() == true

    /** What's on now, or null (no schedule, or a gap in it). */
    fun now(url: String, at: Long = System.currentTimeMillis()): Program? =
        byUrl[url]?.firstOrNull { it.start <= at && at < it.stop }

    /** What's on after the current program. */
    fun next(url: String, at: Long = System.currentTimeMillis()): Program? =
        byUrl[url]?.firstOrNull { it.start >= (now(url, at)?.stop ?: at) }

    private fun parse(text: String) {
        val root = JSONObject(text)
        val chans = root.optJSONObject("channels") ?: return
        updated = root.optString("updated").ifEmpty { null }
        val out = HashMap<String, List<Program>>(chans.length() * 2)
        for (url in chans.keys()) {
            val a = chans.getJSONArray(url)
            out[url] = (0 until a.length()).map { i ->
                val p = a.getJSONArray(i)
                Program(
                    start = p.getLong(0) * 1000, stop = p.getLong(1) * 1000, title = p.optString(2),
                    episode = if (p.isNull(3)) null else p.optString(3).takeIf { it.isNotBlank() },
                    description = if (p.isNull(4)) null else p.optString(4).takeIf { it.isNotBlank() },
                )
            }
        }
        byUrl = out
        _version.update { it + 1 }
    }
}

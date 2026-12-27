package com.randyflix

import android.content.Context
import android.content.SharedPreferences

/** Connection settings for the Pi's Samba shares, plus a few display preferences. */
object Settings {
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    private fun str(key: String, def: String) = prefs.getString(key, def) ?: def
    private fun put(key: String, value: String) = prefs.edit().putString(key, value.trim()).apply()

    var host: String
        get() = str("host", "adamsnas")
        set(v) = put("host", v)

    /**
     * Phone app: the server's address away from home (its Tailscale address, 100.x.y.z). Blank =
     * always use [host]. When set, [host] is tried first (quickly) and this one if that fails.
     */
    var awayHost: String
        get() = str("away_host", "")
        set(v) = put("away_host", v)

    /** Movies location: share name plus optional subfolder, e.g. "movies" or "media/movies". */
    var moviesPath: String
        get() = str("movies", "movies")
        set(v) = put("movies", v.trim('/', '\\', ' '))

    var tvPath: String
        get() = str("tv", "tv")
        set(v) = put("tv", v.trim('/', '\\', ' '))

    /** Play the intro clip when the app starts. */
    var showIntro: Boolean
        get() = prefs.getBoolean("intro", true)
        set(v) = prefs.edit().putBoolean("intro", v).apply()

    /**
     * The app's own folder on the share, holding channels.m3u (Live TV) and backgrounds/
     * (menu background images). Blank turns both off.
     */
    /** Music folder (share name, optionally /subfolder). Blank = no music. */
    var musicPath: String
        get() = str("music", "")
        set(v) = put("music", v.trim('/', '\\', ' ').replace('\\', '/'))

    var appFolder: String
        get() = str("appfolder", "movies/_randyflix")
        set(v) = put("appfolder", v.trim('/', '\\', ' ').replace('\\', '/'))

    val livePlaylist: String get() = appFolder.takeIf { it.isNotBlank() }?.let { "$it/channels.m3u" } ?: ""
    val catalogPath: String get() = appFolder.takeIf { it.isNotBlank() }?.let { "$it/catalog.m3u" } ?: ""
    val backgroundsFolder: String get() = appFolder.takeIf { it.isNotBlank() }?.let { "$it/backgrounds" } ?: ""

    /** Clock on the menus: 24-hour instead of 12-hour. */
    var clock24: Boolean
        get() = prefs.getBoolean("clock24", false)
        set(v) = prefs.edit().putBoolean("clock24", v).apply()

    /** Minutes without a button press before the screen saver starts; 0 = never. */
    var screenSaverMinutes: Int
        get() = prefs.getInt("saver_min", 10)
        set(v) = prefs.edit().putInt("saver_min", v).apply()

    /** All channels list order: most watched first instead of by name. */
    var channelsByUse: Boolean
        get() = prefs.getBoolean("chsort_use", false)
        set(v) = prefs.edit().putBoolean("chsort_use", v).apply()

    /** Start the next episode automatically when one ends. */
    /** The click the Fire TV plays as the highlight moves and on Select. */
    var keyClicks: Boolean
        get() = prefs.getBoolean("keyclicks", true)
        set(v) = prefs.edit().putBoolean("keyclicks", v).apply()

    /** ☰ → Picture for one movie, show or channel ([key]): NORMAL, STRETCH, WIDE_ZOOM or ZOOM. */
    fun pictureSizeFor(key: String): String = str("picture:$key", "NORMAL")

    fun setPictureSizeFor(key: String, mode: String) {
        if (mode == "NORMAL") prefs.edit().remove("picture:$key").apply() else put("picture:$key", mode)
    }

    /** Live TV: the last channel watched (stream address) and the list it was in, to start there. */
    var lastChannel: String
        get() = str("live_last", "")
        set(v) = prefs.edit().putString("live_last", v).apply()

    var lastChannelList: String
        get() = str("live_list", "every")
        set(v) = prefs.edit().putString("live_list", v).apply()

    /**
     * Sections that can be hidden (Settings → Sections): "movies", "tv", "music", "live".
     * A hidden one has no tab or home rows, isn't searched, and the library scan skips it.
     * Settings and Search can't be hidden.
     */
    fun sectionShown(key: String): Boolean = key !in (prefs.getStringSet("hidden_sections", null) ?: emptySet())

    fun setSectionShown(key: String, shown: Boolean) {
        val now = (prefs.getStringSet("hidden_sections", null) ?: emptySet()).toMutableSet()
        if (shown) now -= key else now += key
        prefs.edit().putStringSet("hidden_sections", now).apply()
    }

    /** Changes whenever a section is hidden or shown, so open screens can rebuild their tabs. */
    val hiddenSections: String get() = (prefs.getStringSet("hidden_sections", null) ?: emptySet()).sorted().joinToString(",")

    // ---- Deleting (Settings → Deleting): off until a 4-digit PIN is set; only its hash is kept.

    val deletingOn: Boolean get() = prefs.contains("delete_pin")

    fun setDeletePin(pin: String?) {
        if (pin == null) prefs.edit().remove("delete_pin").apply() else prefs.edit().putString("delete_pin", pinHash(pin)).apply()
    }

    fun deletePinMatches(pin: String): Boolean = prefs.getString("delete_pin", null) == pinHash(pin)

    private fun pinHash(pin: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest("randyflix-delete:$pin".toByteArray())
            .joinToString("") { "%02x".format(it) }

    /** Search: also match people (cast, directors, writers). The Names button on the Search screen. */
    var searchPeople: Boolean
        get() = prefs.getBoolean("search_people", true)
        set(v) = prefs.edit().putBoolean("search_people", v).apply()

    /** Movies grid order (☰ → Sort movies by…): a [com.randyflix.data.MovieSort] name. */
    var movieSort: String
        get() = str("movie_sort", "TITLE")
        set(v) = prefs.edit().putString("movie_sort", v).apply()

    /** Movies grid: reverse the order (Z to A, newest first, best first, latest first). */
    var movieSortDescending: Boolean
        get() = prefs.getBoolean("movie_sort_desc", false)
        set(v) = prefs.edit().putBoolean("movie_sort_desc", v).apply()

    /** Movies grid: only these genres (empty = every movie). */
    var movieGenres: Set<String>
        get() = prefs.getStringSet("movie_genres", null)?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("movie_genres", v).apply()

    /** Settings → Library → Reset lists: back to showing everything, in the usual order. */
    fun resetLists() = prefs.edit()
        .remove("movie_genres").remove("movie_sort").remove("movie_sort_desc")
        .remove("search_people").remove("live_list")
        .apply()

    var autoPlayNext: Boolean
        get() = prefs.getBoolean("autoplay", true)
        set(v) = prefs.edit().putBoolean("autoplay", v).apply()

    val isConfigured: Boolean get() = prefs.contains("host")
}

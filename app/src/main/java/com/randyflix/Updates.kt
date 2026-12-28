package com.randyflix

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Settings → About → Check for updates: compares this build with the newest one GitHub Actions
 * published, downloads it, and hands it to Android's installer (which asks before installing).
 *
 * The address is fixed on purpose: it decides what gets installed. Android also refuses an update
 * that isn't signed with the same key as the installed app.
 */
object Updates {
    private const val RELEASES = "https://api.github.com/repos/randaladams/randyflix/releases/tags/"
    private val tag get() = if (Device.isPhone) "mobile-latest" else "latest"
    private val apkName get() = if (Device.isPhone) "randyflix-mobile.apk" else "randyflix.apk"

    class Release(val build: Long, val url: String, val size: Long, val sha256: String?) {
        val version get() = "0.1.$build"
    }

    fun installedBuild(context: Context): Long =
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    /** The newest published build for this kind of device. */
    suspend fun latest(): Release = withContext(Dispatchers.IO) {
        val c = open(RELEASES + tag)
        try {
            // The release is replaced at the end of every build, so it's missing for a moment.
            if (c.responseCode == 404) throw IOException("A new version is being published right now. Try again in a minute.")
            if (c.responseCode != 200) throw IOException("GitHub answered HTTP ${c.responseCode}. Try again later.")
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            // Named "RandyFlix build 81" by .github/workflows/build.yml.
            val build = Regex("""build (\d+)""").find(o.optString("name"))?.groupValues?.get(1)?.toLongOrNull()
                ?: throw IOException("Couldn't read the version on GitHub (\"${o.optString("name")}\").")
            val assets = o.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name") == apkName }
                ?: throw IOException("A new version is being published right now. Try again in a minute.")
            Release(
                build = build,
                url = apk.getString("browser_download_url"),
                size = apk.optLong("size"),
                sha256 = apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
            )
        } finally {
            c.disconnect()
        }
    }

    /** Downloads [release] and checks that it arrived whole. [progress] gets 0–100, on the main thread. */
    suspend fun download(context: Context, release: Release, progress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, apkName)
        val sha = MessageDigest.getInstance("SHA-256")
        val c = open(release.url)
        try {
            if (c.responseCode != 200) throw IOException("The download failed (HTTP ${c.responseCode}). Try again in a minute.")
            var done = 0L
            var shown = -1
            c.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()   // stops when the screen is left
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        sha.update(buffer, 0, n)
                        done += n
                        val percent = if (release.size > 0) (done * 100 / release.size).toInt().coerceAtMost(100) else 0
                        if (percent != shown) {
                            shown = percent
                            withContext(Dispatchers.Main) { progress(percent) }
                        }
                    }
                }
            }
            val got = sha.digest().joinToString("") { "%02x".format(it) }
            val whole = (release.size <= 0 || done == release.size) && (release.sha256 == null || got == release.sha256)
            if (!whole) {
                file.delete()
                throw IOException("The download didn't arrive in one piece. Try again.")
            }
        } finally {
            c.disconnect()
        }
        file
    }

    /**
     * False when Android first needs the person to allow RandyFlix to install apps (Android 8 and
     * later; older ones, like Fire OS 6, use the "Apps from Unknown Sources" switch for everything).
     */
    fun mayInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Opens the page with that switch. False if this device doesn't have it. */
    fun askToAllow(activity: Activity): Boolean = Build.VERSION.SDK_INT >= 26 && runCatching {
        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
    }.isSuccess

    /** Android's own installer, which asks before it replaces the app. */
    fun install(activity: Activity, apk: File) {
        val uri = if (Build.VERSION.SDK_INT >= 24) {
            FileProvider.getUriForFile(activity, activity.packageName + ".files", apk)
        } else {
            // Android 5 and 6 installers can only read a plain file others may open.
            val copy = File(activity.externalCacheDir ?: throw IOException("There's no storage for the update."), apk.name)
            Uri.fromFile(apk.copyTo(copy, overwrite = true))
        }
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        useCaches = false
        setRequestProperty("User-Agent", "RandyFlix")
    }
}

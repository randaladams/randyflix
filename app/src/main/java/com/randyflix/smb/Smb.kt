package com.randyflix.smb

import android.net.Uri
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.randyflix.Settings
import java.io.IOException
import java.util.EnumSet
import java.util.concurrent.TimeUnit

data class SmbEntry(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val created: Long,
    val changed: Long,
)

/**
 * One shared SMB connection to the Pi. Paths everywhere in the app look like
 * "share/sub/dir/file.ext" (forward slashes, share name first).
 *
 * A connection can go stale without anyone noticing (the Firestick slept, Wi-Fi dropped, the Pi
 * restarted). Requests on it then wait for the timeout and fail; the first failure drops the
 * connection and the request is retried on a fresh one. Dropping is a hard disconnect: politely
 * logging off a dead connection would wait out the timeout again for every share and session,
 * while holding the lock that every other request (posters, lists, video) is queued behind.
 */
object Smb {
    private val lock = Any()
    private var client: SMBClient? = null
    private var connection: Connection? = null
    private var session: Session? = null
    private val shares = HashMap<String, DiskShare>()

    /** Bumped on every new connection, so a failure only drops the connection it happened on. */
    @Volatile
    private var generation = 0

    /**
     * The largest single read the server agreed to, capped at 1 MB (64 KB before connecting or if
     * unknown). Big reads matter away from home, where every read waits a full round trip.
     */
    fun maxReadSize(): Int = try {
        (connection?.negotiatedProtocol?.maxReadSize ?: SMALL_READ).coerceIn(SMALL_READ, 1 shl 20)
    } catch (_: Throwable) {
        SMALL_READ
    }

    /** Every SMB2 server accepts reads this size. */
    const val SMALL_READ = 64 * 1024

    /** Drops the connection (e.g. the server setting changed); the next request reconnects. */
    fun reset() {
        synchronized(lock) { disconnect() }
    }

    /** Drops the connection only if it's still the one that [gen] refers to. */
    private fun resetIf(gen: Int) {
        synchronized(lock) { if (generation == gen) disconnect() }
    }

    private fun disconnect() {
        val conn = connection
        shares.clear()
        session = null
        connection = null
        generation++
        // Hard close: no logoff round trips that would wait out the timeout on a dead link.
        if (conn != null) runCatching { conn.close(true) }
    }

    private fun ensureSession(): Session {
        val conn = connection
        val sess = session
        if (conn != null && conn.isConnected && sess != null) return sess
        disconnect()
        val c = client ?: SMBClient(
            SmbConfig.builder()
                .withSecurityProvider(BCSecurityProvider())
                .withMultiProtocolNegotiate(true)
                // Long enough for the Pi's disk to spin up, short enough that a dead link is noticed.
                .withTimeout(20, TimeUnit.SECONDS)
                .withSoTimeout(25, TimeUnit.SECONDS)
                .build()
        ).also { client = it }
        // By name when the network can look it up, otherwise the address the server itself gives.
        val newConn = connect(c)
        // Shares are open: guest first, anonymous as a fallback.
        val newSess = try {
            newConn.authenticate(AuthenticationContext.guest())
        } catch (e: Exception) {
            newConn.authenticate(AuthenticationContext.anonymous())
        }
        connection = newConn
        session = newSess
        return newSess
    }

    /** How the current connection was made, for Settings ("Connected … (home network)"). */
    @Volatile
    var connectedVia: String? = null
        private set

    /**
     * Connects to the home server, or (phone app, away address set) to the home server if it
     * answers within moments and otherwise to the away address (Tailscale). At home that means no
     * VPN is needed; away, the home address simply doesn't answer. Re-chosen on every reconnect,
     * so moving between Wi-Fi and mobile data switches over by itself.
     */
    private fun connect(c: SMBClient): Connection {
        val home = Settings.host
        val away = Settings.awayHost
        if (away.isBlank() || away.equals(home, ignoreCase = true)) {
            return c.connect(NameLookup.resolve(home)).also { connectedVia = "Connected to $home" }
        }
        val homeIp = try { NameLookup.resolve(home) } catch (_: Exception) { null }
        if (homeIp != null && answers(homeIp)) {
            try {
                return c.connect(homeIp).also { connectedVia = "Connected to $home (home network)" }
            } catch (_: Exception) {
                // fall through to the away address
            }
        }
        return c.connect(NameLookup.resolve(away)).also { connectedVia = "Connected to $away (away from home, through Tailscale)" }
    }

    /** True if something takes connections on the SMB port at [ip] within 1.5 seconds. */
    private fun answers(ip: String): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, 445), 1500) }
        true
    } catch (_: Exception) {
        false
    }

    private fun share(name: String): DiskShare {
        synchronized(lock) {
            val existing = shares[name]
            if (existing != null && existing.isConnected) return existing
            val s = ensureSession().connectShare(name) as? DiskShare
                ?: throw IOException("'$name' is not a disk share")
            shares[name] = s
            return s
        }
    }

    private fun split(path: String): Pair<String, String> {
        val clean = path.replace('\\', '/').trim('/')
        val shareName = clean.substringBefore('/')
        val rest = if (clean.contains('/')) clean.substringAfter('/') else ""
        return shareName to rest.replace('/', '\\')
    }

    /** Runs [block]; on a connection-level failure reconnects once and retries. */
    private fun <T> retry(block: () -> T): T {
        val gen = generation
        return try {
            block()
        } catch (e: SMBApiException) {
            throw e // e.g. file not found / access denied: retrying won't help
        } catch (e: Exception) {
            // Another request may already have replaced the connection; don't drop its new one.
            resetIf(gen)
            block()
        }
    }

    fun list(path: String): List<SmbEntry> = retry {
        val (shareName, sub) = split(path)
        share(shareName).list(sub)
            .filter { it.fileName != "." && it.fileName != ".." }
            .map { info ->
                SmbEntry(
                    name = info.fileName,
                    isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L,
                    size = info.endOfFile,
                    modified = info.lastWriteTime.toEpochMillis(),
                    created = info.creationTime.toEpochMillis(),
                    changed = info.changeTime.toEpochMillis(),
                )
            }
    }

    /**
     * Moves a file or folder into "_deleted" at the top of its share, keeping its folders
     * ("movies/Jaws (1975)" -> "movies/_deleted/Jaws (1975)"); " (2)" etc. is added if that name
     * is taken. Nothing is erased. Returns where it went.
     */
    fun moveToDeleted(path: String): String = retry {
        val (shareName, sub) = split(path)
        require(sub.isNotEmpty() && !sub.startsWith("_deleted")) { "Can't delete $path" }
        val s = share(shareName)
        var folder = ""
        for (part in ("_deleted\\$sub").split('\\').dropLast(1)) {
            folder = if (folder.isEmpty()) part else "$folder\\$part"
            if (!s.folderExists(folder)) s.mkdir(folder)
        }
        var target = "_deleted\\$sub"
        var n = 2
        while (s.fileExists(target) || s.folderExists(target)) target = "_deleted\\$sub (${n++})"
        val access = EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES, AccessMask.SYNCHRONIZE)
        val entry = if (s.folderExists(sub)) {
            s.openDirectory(sub, access, EnumSet.noneOf(FileAttributes::class.java), SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, EnumSet.noneOf(SMB2CreateOptions::class.java))
        } else {
            s.openFile(sub, access, EnumSet.noneOf(FileAttributes::class.java), SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, EnumSet.noneOf(SMB2CreateOptions::class.java))
        }
        entry.use { it.rename(target, false) }
        "$shareName/" + target.replace('\\', '/')
    }

    fun open(path: String): File = retry {
        val (shareName, sub) = split(path)
        share(shareName).openFile(
            sub,
            EnumSet.of(AccessMask.GENERIC_READ),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            EnumSet.noneOf(SMB2CreateOptions::class.java),
        )
    }

    /** Creates or replaces a file on the share (used for the crash log). */
    fun writeBytes(path: String, bytes: ByteArray) = retry {
        val (shareName, sub) = split(path)
        share(shareName).openFile(
            sub,
            EnumSet.of(AccessMask.GENERIC_WRITE),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF,
            EnumSet.noneOf(SMB2CreateOptions::class.java),
        ).use { it.write(bytes, 0L) }
    }

    fun readBytes(path: String): ByteArray = open(path).use { f ->
        f.inputStream.use { it.readBytes() }
    }

    /** smb://host/share/dir/file for the player. */
    fun uri(path: String): Uri {
        val b = Uri.Builder().scheme("smb").authority(Settings.host)
        path.replace('\\', '/').trim('/').split('/').forEach { b.appendPath(it) }
        return b.build()
    }

    fun pathFromUri(uri: Uri): String = uri.pathSegments.joinToString("/")
}

package com.randyflix.smb

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import kotlin.random.Random

/**
 * Finds the server by name the way Windows does on a home network. Android 7 (Fire OS) looks
 * names up only through the router's DNS, which usually doesn't know "adamsnas". Samba on the Pi
 * answers Windows-style NetBIOS name queries, so when the normal lookup fails we broadcast
 * "who is ADAMSNAS?" on the local network and use the address that answers.
 */
object NameLookup {
    @Volatile private var cache: Pair<String, String>? = null   // name -> IP address

    /** An address smbj can connect to for [host]: the host itself if it's an IP or DNS works, else the NetBIOS answer. */
    fun resolve(host: String): String {
        val h = host.trim()
        if (h.isEmpty() || Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(h)) return h
        try {
            return InetAddress.getByName(h).hostAddress ?: h
        } catch (e: Exception) {
            // fall through to NetBIOS
        }
        cache?.let { (name, ip) -> if (name.equals(h, true)) return ip }
        val ip = netbios(h.removeSuffix(".local").substringBefore('.'))
            ?: throw java.net.UnknownHostException("Can't find \"$h\" on the network")
        cache = h to ip
        return ip
    }

    /** A NetBIOS name query broadcast on the local network (UDP 137). */
    private fun netbios(name: String): String? {
        if (name.isEmpty() || name.length > 15) return null
        val id = Random.nextInt(0, 0xFFFF)
        val q = ByteArray(50)
        q[0] = (id shr 8).toByte(); q[1] = id.toByte()
        q[2] = 0x01; q[3] = 0x10            // recursion desired, broadcast
        q[5] = 1                            // one question
        q[12] = 0x20                        // 32-byte encoded name
        val padded = name.uppercase().padEnd(15, ' ') + '\u0000'
        for (i in 0 until 16) {
            val c = padded[i].code
            q[13 + i * 2] = ('A'.code + (c shr 4)).toByte()
            q[14 + i * 2] = ('A'.code + (c and 0x0F)).toByte()
        }
        q[45] = 0                           // end of name
        q[47] = 0x20                        // type NB
        q[49] = 0x01                        // class IN
        val targets = broadcastAddresses() + InetAddress.getByName("255.255.255.255")
        DatagramSocket().use { s ->
            s.broadcast = true
            s.soTimeout = 1200
            repeat(2) {
                for (t in targets) runCatching { s.send(DatagramPacket(q, q.size, InetSocketAddress(t, 137))) }
                val buf = ByteArray(576)
                val end = System.currentTimeMillis() + 1200
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(p)
                    } catch (e: SocketTimeoutException) {
                        break
                    }
                    parse(buf, p.length, id)?.let { return it }
                }
            }
        }
        return null
    }

    /** The IPv4 address in a positive answer to our query, or null. */
    private fun parse(b: ByteArray, len: Int, id: Int): String? {
        if (len < 12) return null
        val u = { i: Int -> b[i].toInt() and 0xFF }
        if ((u(0) shl 8 or u(1)) != id) return null
        if (u(2) and 0x80 == 0 || u(3) and 0x0F != 0) return null    // not a response, or an error
        if ((u(6) shl 8 or u(7)) == 0) return null                    // no answers
        var i = 12
        if (u(i) and 0xC0 == 0xC0) i += 2 else {
            while (i < len && u(i) != 0) i += u(i) + 1
            i++
        }
        i += 2 + 2 + 4                                                // type, class, TTL
        if (i + 2 > len) return null
        val rdLen = u(i) shl 8 or u(i + 1)
        i += 2
        if (rdLen < 6 || i + 6 > len) return null
        return "${u(i + 2)}.${u(i + 3)}.${u(i + 4)}.${u(i + 5)}"      // after 2 bytes of flags
    }

    private fun broadcastAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }
            .filter { it.address is Inet4Address }
            .mapNotNull { it.broadcast }
    }.getOrDefault(emptyList())
}

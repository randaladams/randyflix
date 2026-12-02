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
 * Finds the server by name the way computers do on a home network. Android 7 (Fire OS) looks
 * names up only through the router's DNS, which usually doesn't know "adamsnas". When that fails:
 * - "adamsnas.local": an mDNS query (what Macs, iPhones and Windows do; the Pi's Avahi answers),
 * - "adamsnas": a NetBIOS name query (what Windows does; Samba on the Pi answers),
 * each falling back to the other, and the address that answers is used.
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
        val base = h.removeSuffix(".").removeSuffix(".local").substringBefore('.')
        val ip = (if (h.endsWith(".local", true)) mdns("$base.local") ?: netbios(base)
        else netbios(base) ?: mdns("$base.local"))
            ?: throw java.net.UnknownHostException("Can't find \"$h\" on the network")
        cache = h to ip
        return ip
    }

    /**
     * An mDNS query for [host] ("adamsnas.local") sent to the local multicast group. Sent from an
     * ordinary port, so the answer comes straight back to us (no multicast listening needed).
     */
    private fun mdns(host: String): String? {
        val id = Random.nextInt(1, 0xFFFF)
        val q = java.io.ByteArrayOutputStream()
        q.write(byteArrayOf((id shr 8).toByte(), id.toByte(), 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in host.split('.').filter { it.isNotEmpty() }) {
            val b = label.toByteArray(Charsets.UTF_8)
            q.write(b.size)
            q.write(b)
        }
        q.write(byteArrayOf(0, 0, 1, 0x80.toByte(), 1))   // end of name, type A, class IN (unicast reply)
        val packet = q.toByteArray()
        DatagramSocket().use { s ->
            s.soTimeout = 1200
            repeat(2) {
                runCatching { s.send(DatagramPacket(packet, packet.size, InetSocketAddress(InetAddress.getByName("224.0.0.251"), 5353))) }
                val buf = ByteArray(1500)
                val end = System.currentTimeMillis() + 1200
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(p)
                    } catch (e: SocketTimeoutException) {
                        break
                    }
                    runCatching { mdnsAnswer(buf, p.length) }.getOrNull()?.let { return it }
                }
            }
        }
        return null
    }

    /** The first IPv4 (A record) answer in an mDNS response, or null. */
    private fun mdnsAnswer(b: ByteArray, len: Int): String? {
        val u = { i: Int -> b[i].toInt() and 0xFF }
        if (len < 12 || u(2) and 0x80 == 0) return null
        val questions = u(4) shl 8 or u(5)
        val answers = u(6) shl 8 or u(7)
        fun skipName(start: Int): Int {
            var i = start
            while (i < len) {
                val l = u(i)
                if (l == 0) return i + 1
                if (l and 0xC0 == 0xC0) return i + 2
                i += l + 1
            }
            return len
        }
        var i = 12
        repeat(questions) { i = skipName(i) + 4 }
        repeat(answers) {
            i = skipName(i)
            if (i + 10 > len) return null
            val type = u(i) shl 8 or u(i + 1)
            val rdLen = u(i + 8) shl 8 or u(i + 9)
            i += 10
            if (type == 1 && rdLen == 4 && i + 4 <= len) return "${u(i)}.${u(i + 1)}.${u(i + 2)}.${u(i + 3)}"
            i += rdLen
        }
        return null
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

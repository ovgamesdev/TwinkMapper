package app.twinkmapper.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Collections

/** Поиск лент в локальной сети: широковещательный запрос, как в оригинальном приложении. Блокирующий. */
object Discovery {

    /** Широковещательные адреса активных IPv4-интерфейсов; если не нашлось — общий 255.255.255.255. */
    fun broadcastAddresses(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        try {
            val all = NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty()
            for (ni in all) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) ia.broadcast?.let { out += it }
            }
        } catch (e: IOException) {
            // перейдём к запасному адресу
        }
        if (out.isEmpty()) out += InetAddress.getByName("255.255.255.255")
        return out.toList()
    }

    /**
     * Рассылает запрос и собирает ответы [timeoutMs] мс. Лента отвечает с задержкой (последний октет IP × 2 мс,
     * до полусекунды), чтобы ответы не сталкивались, поэтому меньше 1 с ждать нельзя.
     * Возвращает IP-адреса лент, отсортированные по адресу.
     */
    fun search(port: Int = GtProtocol.DEFAULT_PORT, timeoutMs: Int = 1200): List<String> {
        val found = LinkedHashMap<String, InetAddress>()
        DatagramSocket().use { s ->
            s.broadcast = true
            val req = GtProtocol.discover()
            for (a in broadcastAddresses()) {
                try {
                    s.send(DatagramPacket(req, req.size, a, port))
                } catch (e: IOException) {
                    // этот интерфейс недоступен, остальные попробуем
                }
            }
            val buf = ByteArray(64)
            val end = System.currentTimeMillis() + timeoutMs
            while (true) {
                val left = (end - System.currentTimeMillis()).toInt()
                if (left <= 0) break
                s.soTimeout = left
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (e: SocketTimeoutException) {
                    break
                }
                if (GtProtocol.parseDiscoveryReply(buf, p.length)) {
                    p.address?.hostAddress?.let { found[it] = p.address }
                }
            }
        }
        return found.keys.sortedWith(compareBy { ip -> ip.split('.').map { it.toIntOrNull() ?: 0 }.fold(0L) { acc, v -> acc * 256 + v } })
    }
}

package app.twinkmapper.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Collections

/** Найденная в сети лента: IP и то, что она о себе сообщила (старая прошивка — только октет, поэтому [identity] может быть неполным). */
data class Found(val ip: String, val identity: Identity)

/** Поиск лент в локальной сети: широковещательный запрос, как в оригинальном приложении. Блокирующий. */
object Discovery {

    private const val SENDS = 3
    private const val RESEND_MS = 400L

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
     * Рассылает запрос трижды (одиночный UDP-пакет часто теряется) и собирает ответы [timeoutMs] мс.
     * Адреса из [also] получают запрос ещё и напрямую: так находится лента, до которой не доходит широковещание. Лента отвечает с задержкой (последний октет IP × 2 мс,
     * до полусекунды), чтобы ответы не сталкивались, поэтому после последнего запроса нужна ещё секунда.
     * Возвращает найденные ленты, отсортированные по IP.
     */
    fun search(port: Int = GtProtocol.DEFAULT_PORT, timeoutMs: Int = 2000, also: List<String> = emptyList()): List<Found> {
        val found = LinkedHashMap<String, Identity>()
        DatagramSocket().use { s ->
            s.broadcast = true
            val req = GtProtocol.discover()
            val targets = LinkedHashSet(broadcastAddresses())
            for (h in also) {
                if (h.isBlank()) continue
                try {
                    targets += InetAddress.getByName(h)
                } catch (e: IOException) {
                    // неверный сохранённый адрес: ищем только широковещанием
                }
            }
            val buf = ByteArray(64)
            val start = System.currentTimeMillis()
            var sent = 0
            while (true) {
                var now = System.currentTimeMillis()
                if (sent < SENDS && now >= start + sent * RESEND_MS) {
                    for (a in targets) {
                        try {
                            s.send(DatagramPacket(req, req.size, a, port))
                        } catch (e: IOException) {
                            // этот интерфейс недоступен, остальные попробуем
                        }
                    }
                    sent++
                    now = System.currentTimeMillis()
                }
                if (now >= start + timeoutMs) break
                val next = if (sent < SENDS) minOf(start + sent * RESEND_MS, start + timeoutMs) else start + timeoutMs
                s.soTimeout = (next - now).toInt().coerceAtLeast(1)
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val id = GtProtocol.parseIdentity(buf, p.length)
                val ip = p.address?.hostAddress
                if (id != null && ip != null) found[ip] = id
            }
        }
        return found.map { Found(it.key, it.value) }
            .sortedWith(compareBy { f -> f.ip.split('.').map { it.toIntOrNull() ?: 0 }.fold(0L) { acc, v -> acc * 256 + v } })
    }
}

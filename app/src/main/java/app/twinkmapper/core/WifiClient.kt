package app.twinkmapper.core

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

data class WifiNet(val ssid: String, val rssi: Int, val secure: Boolean)

/** Настройка Wi-Fi ленты, когда телефон подключён к её точке (команда 8). Вызывать не из главного потока. */
object WifiClient {
    private const val HOST = "192.168.4.1"
    const val MAX_BYTES = 31

    private fun onStripSubnet() = NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .any { it.hostAddress?.startsWith("192.168.4.") == true }

    /** true, если телефон в сети ленты и прошивка отвечает на команду 8. */
    fun available(): Boolean = runCatching { onStripSubnet() && request(1, attempts = 1) != null }.getOrDefault(false)

    private fun request(sub: Int, args: ByteArray = byteArrayOf(), attempts: Int = 3): ByteArray? {
        val out = byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), 8, sub.toByte()) + args
        DatagramSocket().use { s ->
            s.soTimeout = 700
            val buf = ByteArray(64)
            repeat(attempts) {
                Thread.sleep(60) // прошивка отбрасывает пакеты чаще 50 мс
                s.send(DatagramPacket(out, out.size, InetAddress.getByName(HOST), GtProtocol.DEFAULT_PORT))
                try {
                    while (true) {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        val r = buf.copyOf(p.length)
                        if (r.size >= 4 && r[2].toInt() == 8 && r[3].toInt() == sub &&
                            (sub != 2 || r[4] == args[0])
                        ) return r
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
        }
        return null
    }

    private fun need(r: ByteArray?) = r ?: error("Лента не отвечает")

    /** Сети, которые видит лента, сильные сверху. */
    fun scan(): List<WifiNet> {
        need(request(0))
        var count = 255
        var tries = 0
        while (count == 255 && tries++ < 20) {
            Thread.sleep(500)
            count = request(1)?.let { it[4].toInt() and 0xFF } ?: 255
        }
        if (count == 255) error("Поиск сетей не завершился")
        return (0 until count).mapNotNull { i ->
            val r = request(2, byteArrayOf(i.toByte())) ?: return@mapNotNull null
            if (r.size < 8) return@mapNotNull null
            val len = minOf(r[7].toInt() and 0xFF, r.size - 8)
            WifiNet(String(r, 8, len, Charsets.UTF_8), r[5].toInt(), r[6].toInt() != 0)
        }.filter { it.ssid.isNotEmpty() }.sortedByDescending { it.rssi }.distinctBy { it.ssid }
    }

    fun save(ssid: String, pass: String) {
        val s = ssid.toByteArray()
        val p = pass.toByteArray()
        require(s.size <= MAX_BYTES && p.size <= MAX_BYTES) { "Имя и пароль — не длиннее $MAX_BYTES байт" }
        need(request(3, byteArrayOf(s.size.toByte()) + s + byteArrayOf(p.size.toByte()) + p))
    }
}

package app.twinkmapper.core

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {

    @Test
    fun findsStripWhenFirstRequestIsLost() {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { strip ->
            strip.soTimeout = 3000
            val server = thread {
                val p = DatagramPacket(ByteArray(64), 64)
                strip.receive(p) // первый запрос «теряется»
                strip.receive(p)
                val answer = byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), 0, 1, 0, 0, 0, 7, 0)
                strip.send(DatagramPacket(answer, answer.size, p.socketAddress))
            }
            val found = Discovery.search(port = strip.localPort, also = listOf("127.0.0.1"))
            server.join()
            assertTrue(found.any { it.ip == "127.0.0.1" })
        }
    }
}

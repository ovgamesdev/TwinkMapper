package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import kotlin.concurrent.thread

class UpdatesTest {
    @Test fun versionsAndAssets() {
        assertEquals(Version(1, 2, 0), Version.parse("v1.2"))
        assertNull(Version.parse("latest"))
        assert(Version(1, 10, 0) > Version(1, 9, 9))
        val r = GitHubReleases.parse(
            """{"tag_name":"v1.3.0","body":null,"assets":[
            {"name":"g-skipfirst.bin","size":1,"browser_download_url":"u1","digest":"sha256:ab"},
            {"name":"g.bin","size":2,"browser_download_url":"u2","digest":null}]}""",
        )
        assertEquals("u2", r.firmware(false)?.url)
        assertEquals("ab", r.firmware(true)?.sha256)
        assertNull(r.apk())
    }

    /** Эмулятор ArduinoOTA из ядра ESP8266: пароль, приём кусками, ответы числами и "OK". */
    private fun device(udp: DatagramSocket, password: String?, got: ByteArrayOutputStream) = thread(isDaemon = true) {
        fun receive(): Pair<String, DatagramPacket> {
            val p = DatagramPacket(ByteArray(256), 256)
            udp.receive(p)
            return String(p.data, 0, p.length) to p
        }
        fun reply(p: DatagramPacket, text: String) = udp.send(DatagramPacket(text.toByteArray(), text.length, p.socketAddress))
        val (invitation, p) = receive()
        val (_, port, size) = invitation.split(" ")
        if (password != null) {
            reply(p, "AUTH nonce")
            val (auth, p2) = receive()
            val (_, cnonce, response) = auth.trim().split(" ")
            val expected = EspOta.md5("${EspOta.md5(password.toByteArray())}:nonce:$cnonce".toByteArray())
            if (response != expected) return@thread reply(p2, "Authentication Failed")
        }
        reply(p, "OK")
        Socket(InetAddress.getLoopbackAddress(), port.toInt()).use { s ->
            val buf = ByteArray(1000)
            while (got.size() < size.toInt()) {
                val n = s.getInputStream().read(buf)
                got.write(buf, 0, n)
                s.getOutputStream().write("$n".toByteArray())
            }
            s.getOutputStream().write("OK".toByteArray())
        }
    }

    @Test fun otaUploadsWholeImage() {
        val image = ByteArray(5000) { it.toByte() }.also { it[0] = 0xE9.toByte() }
        for (password in listOf(null, "secret")) {
            val got = ByteArrayOutputStream()
            DatagramSocket(0).use { udp ->
                val t = device(udp, password, got)
                EspOta.upload("127.0.0.1", image, password, udp.localPort) {}
                t.join(5000)
            }
            assertArrayEquals(image, got.toByteArray())
        }
    }

    @Test fun imageCheck() {
        EspOta.checkImage(byteArrayOf(0xE9.toByte(), 1))
        assertThrows(IOException::class.java) { EspOta.checkImage(byteArrayOf()) }
        assertThrows(IOException::class.java) { EspOta.checkImage(byteArrayOf(0x50, 0x4B, 3, 4)) } // zip
        assertThrows(IOException::class.java) {
            EspOta.checkImage(ByteArray(EspOta.MAX_IMAGE + 1).also { it[0] = 0xE9.toByte() })
        }
    }

    @Test fun otaWrongPassword() {
        DatagramSocket(0).use { udp ->
            device(udp, "secret", ByteArrayOutputStream())
            assertThrows(EspOta.PasswordException::class.java) {
                EspOta.upload("127.0.0.1", byteArrayOf(0xE9.toByte()), "nope", udp.localPort) {}
            }
        }
    }
}

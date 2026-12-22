package app.twinkmapper.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest

/**
 * Прошивка ESP8266 по Wi-Fi, тот же протокол, что у espota.py (ArduinoOTA): приглашение по UDP, затем лента
 * сама подключается к телефону по TCP и забирает файл. Блокирующий: вызывать не из главного потока.
 */
object EspOta {
    const val PORT = 8266

    /** Больше этого в память ESP8266 с 4 МБ флеша не поместится: чужой файл отсекаем сразу. */
    const val MAX_IMAGE = 2 * 1024 * 1024

    class PasswordException(message: String) : IOException(message)

    fun upload(host: String, image: ByteArray, password: String?, port: Int = PORT, progress: (Float) -> Unit) {
        checkImage(image)
        ServerSocket(0).use { server ->
            invite(InetAddress.getByName(host), port, server.localPort, image, password)
            server.soTimeout = 10_000
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                throw IOException("Лента не подключилась к телефону. Отключите VPN и повторите")
            }
            socket.use { s ->
                s.soTimeout = 15_000
                val out = s.getOutputStream()
                val input = s.getInputStream()
                val answer = ByteArray(64)
                // в ответах только числа (принятые байты), в конце "OK" или "ERROR..."
                var tail = ""
                fun readAnswer() {
                    val n = input.read(answer)
                    if (n < 0) throw IOException("Лента разорвала соединение")
                    tail = (tail + String(answer, 0, n, Charsets.US_ASCII)).takeLast(64)
                    if ('E' in tail) throw IOException("Лента отклонила прошивку: ${tail.substring(tail.indexOf('E')).trim()}")
                }
                var offset = 0
                while (offset < image.size) {
                    val n = minOf(1460, image.size - offset)
                    out.write(image, offset, n)
                    out.flush()
                    offset += n
                    readAnswer()
                    progress(offset.toFloat() / image.size)
                }
                while ("OK" !in tail) readAnswer()
            }
        }
    }

    /** Проверка файла до отправки: для прошивки из релиза и из файла на телефоне одна и та же. */
    fun checkImage(image: ByteArray) {
        // 0xE9 - первый байт любого образа ESP8266
        if (image.isEmpty() || image[0] != 0xE9.toByte()) throw IOException("Это не файл прошивки")
        if (image.size > MAX_IMAGE) throw IOException("Файл слишком большой для прошивки ESP8266")
    }

    private fun invite(address: InetAddress, port: Int, localPort: Int, image: ByteArray, password: String?) {
        DatagramSocket().use { udp ->
            udp.soTimeout = 3_000
            fun send(text: String) {
                val b = text.toByteArray()
                udp.send(DatagramPacket(b, b.size, address, port))
            }

            fun receive(): String? = try {
                val p = DatagramPacket(ByteArray(128), 128)
                udp.receive(p)
                String(p.data, 0, p.length, Charsets.US_ASCII)
            } catch (_: SocketTimeoutException) {
                null
            }

            val invitation = "0 $localPort ${image.size} ${md5(image)}\n"
            var reply: String? = null
            var attempts = 0
            while (reply == null && attempts++ < 3) {
                send(invitation)
                reply = receive()
            }
            if (reply == null) throw IOException("Лента не отвечает на обновление по Wi-Fi")
            if (reply.startsWith("AUTH ")) {
                if (password.isNullOrEmpty()) throw PasswordException("На ленте задан пароль обновления")
                val nonce = reply.substringAfter(' ').trim()
                val cnonce = md5("$localPort:${System.nanoTime()}".toByteArray())
                val response = md5("${md5(password.toByteArray())}:$nonce:$cnonce".toByteArray())
                send("200 $cnonce $response\n")
                reply = receive() ?: throw IOException("Лента не ответила на пароль")
                if (reply.startsWith("Authentication")) throw PasswordException("Неверный пароль обновления")
            }
            if (reply != "OK") throw IOException("Лента отказалась обновляться: $reply")
        }
    }

    fun md5(data: ByteArray): String = MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }
}

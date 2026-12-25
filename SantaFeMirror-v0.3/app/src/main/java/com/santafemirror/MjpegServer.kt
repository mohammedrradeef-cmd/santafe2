package com.santafemirror

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArraySet
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * HTTPS MJPEG server. TLS protects both the page and video frames in transit.
 * The random session token is an additional unguessable URL component.
 */
class MjpegServer(
    private val port: Int,
    private val token: String,
    private val sslContext: SSLContext
) {
    @Volatile private var running = false
    @Volatile private var latestFrame: ByteArray? = null
    private var frameSequence = 0L
    private val frameLock = Object()
    private var serverSocket: SSLServerSocket? = null
    private var serverThread: Thread? = null
    private val clients = CopyOnWriteArraySet<Socket>()

    private val pagePath = "/$token/"
    private val streamPath = "/$token/stream.mjpg"

    fun start() {
        if (running) return
        val socket = sslContext.serverSocketFactory.createServerSocket(
            port,
            8,
            InetAddress.getByName("0.0.0.0")
        ) as SSLServerSocket
        socket.enabledProtocols = socket.supportedProtocols
            .filter { it == "TLSv1.3" || it == "TLSv1.2" }
            .toTypedArray()
        if (socket.enabledProtocols.isEmpty()) {
            socket.close()
            throw IllegalStateException("No supported TLS version is available on this Android build")
        }
        serverSocket = socket
        running = true

        serverThread = Thread {
            try {
                while (running) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    clients.add(client)
                    Thread({ handleClient(client) }, "SantaFeMirrorHttpsClient").apply {
                        isDaemon = true
                        start()
                    }
                }
            } finally {
                running = false
            }
        }.apply {
            name = "SantaFeMirrorHttpsServer"
            isDaemon = true
            start()
        }
    }

    fun publishFrame(jpeg: ByteArray) {
        synchronized(frameLock) {
            latestFrame = jpeg
            frameSequence += 1
            frameLock.notifyAll()
        }
    }

    fun stop() {
        running = false
        synchronized(frameLock) {
            frameLock.notifyAll()
        }
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        clients.forEach { client ->
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
        clients.clear()
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 15000
            if (client is SSLSocket) {
                client.startHandshake()
            }
            val reader = BufferedReader(
                InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII)
            )
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2 || parts[0] != "GET") {
                writeResponse(client, 405, "Method Not Allowed", "Only GET is supported.")
                return
            }

            val path = parts[1]
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            when (path) {
                pagePath -> writePage(client)
                streamPath -> streamFrames(client)
                else -> writeResponse(client, 404, "Not Found", "Unknown SantaFe Mirror URL.")
            }
        } catch (_: Exception) {
            // The browser disconnected, TLS failed, or sharing stopped.
        } finally {
            clients.remove(client)
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun writePage(client: Socket) {
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <meta name="referrer" content="no-referrer">
              <title>SantaFe Mirror v0.3</title>
              <style>
                body { margin: 0; padding: 16px; background: #111; color: #fff;
                       font-family: Arial, sans-serif; text-align: center; }
                img { width: 100%; max-width: 1100px; height: auto; object-fit: contain;
                      background: #000; }
                p { color: #bbb; }
              </style>
            </head>
            <body>
              <h2>SantaFe Mirror v0.3</h2>
              <p>Encrypted live phone screen stream</p>
              <img src="$streamPath" alt="Waiting for phone frames">
              <p>Keep both devices on the same trusted private Wi-Fi network.</p>
            </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val out = client.getOutputStream()
        out.write(
            ("HTTP/1.1 200 OK\r\n" +
             "Content-Type: text/html; charset=utf-8\r\n" +
             "Content-Length: ${html.size}\r\n" +
             "Cache-Control: no-store\r\n" +
             "X-Content-Type-Options: nosniff\r\n" +
             "Referrer-Policy: no-referrer\r\n" +
             "Connection: close\r\n\r\n").toByteArray(StandardCharsets.US_ASCII)
        )
        out.write(html)
        out.flush()
    }

    private fun streamFrames(client: Socket) {
        val out = client.getOutputStream()
        out.write(
            ("HTTP/1.1 200 OK\r\n" +
             "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
             "Pragma: no-cache\r\n" +
             "X-Content-Type-Options: nosniff\r\n" +
             "Connection: close\r\n" +
             "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n\r\n")
                .toByteArray(StandardCharsets.US_ASCII)
        )
        out.flush()

        var lastSequence = 0L
        while (running && !client.isClosed) {
            val next = awaitNextFrame(lastSequence, 2500) ?: continue
            lastSequence = next.first
            val jpeg = next.second
            out.write("--frame\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.write("Content-Type: image/jpeg\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.write("Content-Length: ${jpeg.size}\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.write(jpeg)
            out.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
        }
    }

    private fun awaitNextFrame(afterSequence: Long, timeoutMs: Long): Pair<Long, ByteArray>? {
        synchronized(frameLock) {
            if (frameSequence <= afterSequence && running) {
                try {
                    frameLock.wait(timeoutMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
            val frame = latestFrame
            return if (running && frame != null && frameSequence > afterSequence) {
                Pair(frameSequence, frame)
            } else {
                null
            }
        }
    }

    private fun writeResponse(client: Socket, status: Int, message: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val out = client.getOutputStream()
        out.write(
            ("HTTP/1.1 $status $message\r\n" +
             "Content-Type: text/plain; charset=utf-8\r\n" +
             "Content-Length: ${bytes.size}\r\n" +
             "Cache-Control: no-store\r\n" +
             "Connection: close\r\n\r\n").toByteArray(StandardCharsets.US_ASCII)
        )
        out.write(bytes)
        out.flush()
    }
}

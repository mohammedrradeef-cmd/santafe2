package com.santafemirror

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Local-network MJPEG server.
 * The random token makes the URL harder to guess, but it is not encryption.
 * Use only on a trusted private network.
 */
class MjpegServer(
    private val port: Int,
    private val token: String
) {
    @Volatile private var running = false
    @Volatile private var latestFrame: ByteArray? = null
    private var frameSequence = 0L
    private val frameLock = ReentrantLock()
    private val frameAvailable = frameLock.newCondition()
    private var serverSocket: ServerSocket? = null
    private var serverThread: Thread? = null
    private val clients = CopyOnWriteArraySet<Socket>()

    private val pagePath = "/$token/"
    private val streamPath = "/$token/stream.mjpg"

    fun start() {
        if (running) return
        running = true
        serverThread = Thread {
            try {
                ServerSocket(port).use { socket ->
                    socket.reuseAddress = true
                    serverSocket = socket
                    while (running) {
                        val client = try {
                            socket.accept()
                        } catch (_: Exception) {
                            break
                        }
                        clients.add(client)
                        Thread({ handleClient(client) }, "SantaFeMirrorClient").apply {
                            isDaemon = true
                            start()
                        }
                    }
                }
            } catch (_: Exception) {
                // The service stops the server when screen sharing ends.
            } finally {
                running = false
            }
        }.apply {
            name = "SantaFeMirrorHttp"
            isDaemon = true
            start()
        }
    }

    fun publishFrame(jpeg: ByteArray) {
        frameLock.withLock {
            latestFrame = jpeg
            frameSequence += 1
            frameAvailable.signalAll()
        }
    }

    fun stop() {
        running = false
        frameLock.withLock {
            frameAvailable.signalAll()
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
            client.soTimeout = 8000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))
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
            // Browser closed the connection or sharing stopped.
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
              <title>SantaFe Mirror</title>
              <style>
                body { margin: 0; padding: 16px; background: #111; color: #fff;
                       font-family: Arial, sans-serif; text-align: center; }
                img { width: 100%; max-width: 1100px; height: auto; object-fit: contain;
                      background: #000; }
                p { color: #bbb; }
              </style>
            </head>
            <body>
              <h2>SantaFe Mirror v0.2</h2>
              <p>Live phone screen stream</p>
              <img src="$streamPath" alt="Waiting for phone frames">
              <p>Keep the phone and this device on the same trusted Wi-Fi network.</p>
            </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val out = client.getOutputStream()
        out.write(
            ("HTTP/1.1 200 OK\r\n" +
             "Content-Type: text/html; charset=utf-8\r\n" +
             "Content-Length: ${html.size}\r\n" +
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
        return frameLock.withLock {
            if (frameSequence <= afterSequence && running) {
                try {
                    frameAvailable.await(timeoutMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@withLock null
                }
            }
            val frame = latestFrame
            if (running && frame != null && frameSequence > afterSequence) {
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
             "Connection: close\r\n\r\n").toByteArray(StandardCharsets.US_ASCII)
        )
        out.write(bytes)
        out.flush()
    }
}

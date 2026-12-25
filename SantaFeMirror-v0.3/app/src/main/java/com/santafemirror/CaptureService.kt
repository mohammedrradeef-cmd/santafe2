package com.santafemirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.net.InetAddress

class CaptureService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        const val EXTRA_TOKEN = "session_token"
        const val EXTRA_IP = "local_ip"
        const val PREFS = "santafe_mirror_state"
        const val PORT = 8443

        private const val CHANNEL = "secure_capture"
        private const val NOTIFICATION_ID = 73
        private const val MAX_DIMENSION = 960
        private const val FRAME_INTERVAL_MS = 100L
        private const val JPEG_QUALITY = 52
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var imageThread: HandlerThread? = null
    private var imageHandler: Handler? = null
    private var server: MjpegServer? = null
    @Volatile private var lastFrameAt = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        startCaptureForeground()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        val token = intent?.getStringExtra(EXTRA_TOKEN)
        val ip = intent?.getStringExtra(EXTRA_IP)

        if (data == null || token.isNullOrBlank() || ip.isNullOrBlank()) {
            storeError("Missing screen-capture data or Wi-Fi address")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startStreaming(resultCode, data, token, ip)
        } catch (error: Exception) {
            storeError(error.message ?: error.javaClass.simpleName)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun startCaptureForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startStreaming(resultCode: Int, data: Intent, token: String, ip: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .remove("last_error")
            .apply()

        val tlsMaterial = TlsCertificateManager.createServerTls(this, ip)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("ca_fingerprint", tlsMaterial.fingerprint)
            .putString("ca_filename", tlsMaterial.certificateFileName)
            .apply()

        server = MjpegServer(PORT, token, tlsMaterial.sslContext).also { it.start() }

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager)
            .defaultDisplay.getRealMetrics(metrics)

        val sourceWidth = metrics.widthPixels.coerceAtLeast(2)
        val sourceHeight = metrics.heightPixels.coerceAtLeast(2)
        val scale = MAX_DIMENSION.toFloat() / maxOf(sourceWidth, sourceHeight).toFloat()
        val width = ((sourceWidth * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val height = ((sourceHeight * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val scaledDensity = (metrics.densityDpi * scale).toInt().coerceAtLeast(120)

        imageThread = HandlerThread("SantaFeMirrorFrames").also { it.start() }
        imageHandler = Handler(imageThread!!.looper)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, Handler(mainLooper))

        imageReader?.setOnImageAvailableListener({ reader ->
            val image = try {
                reader.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener

            try {
                encodeJpegFrame(image)
            } finally {
                image.close()
            }
        }, imageHandler)

        virtualDisplay = projection?.createVirtualDisplay(
            "SantaFeMirrorSecureStream",
            width,
            height,
            scaledDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            imageHandler
        ) ?: throw IllegalStateException("Unable to create screen-capture display")
    }

    private fun encodeJpegFrame(image: Image) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameAt < FRAME_INTERVAL_MS) return
        lastFrameAt = now

        val plane = image.planes.firstOrNull() ?: return
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride < 4 || rowStride <= 0) return

        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)

        val width = image.width
        val height = image.height
        val pixels = IntArray(width * height)

        try {
            for (y in 0 until height) {
                val rowStart = y * rowStride
                for (x in 0 until width) {
                    val offset = rowStart + x * pixelStride
                    if (offset + 3 >= bytes.size) continue
                    val red = bytes[offset].toInt() and 0xFF
                    val green = bytes[offset + 1].toInt() and 0xFF
                    val blue = bytes[offset + 2].toInt() and 0xFF
                    val alpha = bytes[offset + 3].toInt() and 0xFF
                    pixels[y * width + x] =
                        (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                }
            }

            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                val output = java.io.ByteArrayOutputStream(48 * 1024)
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
                server?.publishFrame(output.toByteArray())
            } finally {
                bitmap.recycle()
            }
        } catch (_: Exception) {
            // A frame may be skipped if Android changes the display while sharing.
        }
    }

    private fun storeError(message: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("last_error", message)
            .apply()
    }

    override fun onDestroy() {
        server?.stop()
        server = null

        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        virtualDisplay = null

        imageReader?.close()
        imageReader = null

        try {
            projection?.stop()
        } catch (_: Exception) {
        }
        projection = null

        imageThread?.quitSafely()
        imageThread = null
        imageHandler = null

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .remove("ca_fingerprint")
            .apply()

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL,
                "Secure screen sharing",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("SantaFe Mirror is sharing")
            .setContentText("Encrypted screen stream is active on your local network.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }
}

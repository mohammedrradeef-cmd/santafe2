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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.ByteArrayOutputStream

class CaptureService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        const val EXTRA_TOKEN = "session_token"
        private const val CHANNEL = "capture"
        private const val NOTIFICATION_ID = 7
        private const val PORT = 8080
        private const val MAX_DIMENSION = 960
        private const val FRAME_INTERVAL_MS = 120L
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

        if (data == null || token.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startStreaming(resultCode, data, token)
        } catch (_: Exception) {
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

    private fun startStreaming(resultCode: Int, data: Intent, token: String) {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager)
            .defaultDisplay.getRealMetrics(metrics)

        val sourceWidth = metrics.widthPixels.coerceAtLeast(2)
        val sourceHeight = metrics.heightPixels.coerceAtLeast(2)
        val scale = MAX_DIMENSION.toFloat() / maxOf(sourceWidth, sourceHeight).toFloat()
        val width = ((sourceWidth * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val height = ((sourceHeight * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val density = metrics.densityDpi

        imageThread = HandlerThread("SantaFeMirrorFrames").also { it.start() }
        imageHandler = Handler(imageThread!!.looper)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)

        server = MjpegServer(PORT, token).also { it.start() }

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
            "SantaFeMirrorStream",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            imageHandler
        ) ?: throw IllegalStateException("Unable to create screen capture display")
    }

    private fun encodeJpegFrame(image: Image) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameAt < FRAME_INTERVAL_MS) return
        lastFrameAt = now

        val plane = image.planes.firstOrNull() ?: return
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || rowStride <= 0) return

        val paddedWidth = rowStride / pixelStride
        val bitmap = try {
            Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            return
        }

        try {
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)

            val cropped = if (paddedWidth != image.width) {
                Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
            } else {
                bitmap
            }

            try {
                val output = ByteArrayOutputStream(48 * 1024)
                cropped.compress(Bitmap.CompressFormat.JPEG, 55, output)
                server?.publishFrame(output.toByteArray())
            } finally {
                if (cropped !== bitmap) cropped.recycle()
            }
        } catch (_: Exception) {
            // Skip a frame if display dimensions change while capture is active.
        } finally {
            bitmap.recycle()
        }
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

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL,
                "Screen streaming",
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
            .setContentText("Your screen is being streamed on your local network.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }
}

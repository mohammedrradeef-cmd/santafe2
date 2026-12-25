package com.santafemirror

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

class MainActivity : Activity() {
    private val requestCapture = 1001
    private lateinit var status: TextView
    private lateinit var urlText: TextView
    private var sessionToken: String = UUID.randomUUID().toString().replace("-", "")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 40, 32, 32)
        }

        val heading = TextView(this).apply {
            text = "SantaFe Mirror v0.2"
            textSize = 25f
        }

        status = TextView(this).apply {
            text = "Live screen streaming over your local Wi-Fi.\n\nConnect your phone and PC to the same trusted Wi-Fi network, then start sharing."
            textSize = 16f
            setPadding(0, 24, 0, 20)
        }

        urlText = TextView(this).apply {
            text = "Stream address will appear here."
            textSize = 17f
            setPadding(0, 8, 0, 24)
        }

        val start = Button(this).apply {
            text = "Start live sharing"
            setOnClickListener {
                sessionToken = UUID.randomUUID().toString().replace("-", "")
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
            }
        }

        val stop = Button(this).apply {
            text = "Stop sharing"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                status.text = "Sharing stopped."
                urlText.text = ""
            }
        }

        layout.addView(heading)
        layout.addView(status)
        layout.addView(urlText)
        layout.addView(start)
        layout.addView(stop)
        setContentView(layout)
    }

    @Deprecated("Activity result API retained for this simple starter project")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != requestCapture) return

        if (resultCode == RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_DATA, data)
                putExtra(CaptureService.EXTRA_TOKEN, sessionToken)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(service)
            } else {
                startService(service)
            }

            val ip = findLocalIpv4Address()
            status.text = "Sharing is starting. On your PC, open a browser while it is connected to the same trusted Wi-Fi network."
            urlText.text = if (ip != null) {
                "http://$ip:8080/$sessionToken/"
            } else {
                "No local Wi-Fi address found. Connect the phone to Wi-Fi and start sharing again."
            }
        } else {
            status.text = "Screen-capture permission was not granted."
            urlText.text = ""
        }
    }

    private fun findLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) continue

                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address &&
                        !address.isLoopbackAddress &&
                        !address.isLinkLocalAddress
                    ) {
                        return address.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}

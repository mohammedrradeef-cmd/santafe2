package com.santafemirror

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

class MainActivity : Activity() {
    private val requestCapture = 1003
    private val uiHandler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var urlText: TextView
    private lateinit var fingerprintText: TextView
    private lateinit var copyButton: Button
    private var sessionToken = ""
    private var currentUrl = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
        }

        val heading = TextView(this).apply {
            text = "SantaFe Mirror v0.3"
            textSize = 25f
        }

        val explanation = TextView(this).apply {
            text = "Encrypted live screen sharing over your trusted local Wi-Fi network."
            textSize = 16f
            setPadding(0, 18, 0, 20)
        }

        status = TextView(this).apply {
            text = "Connect this phone and your PC to the same private Wi-Fi network, then start sharing."
            textSize = 15f
            setPadding(0, 0, 0, 16)
        }

        urlText = TextView(this).apply {
            text = "Secure URL will appear here."
            textSize = 16f
            setTextIsSelectable(true)
            setPadding(0, 8, 0, 12)
        }

        fingerprintText = TextView(this).apply {
            text = "PC trust-certificate fingerprint will appear here."
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(0, 4, 0, 16)
        }

        val startButton = Button(this).apply {
            text = "Start secure sharing"
            setOnClickListener {
                val ip = findLocalIpv4Address()
                if (ip == null) {
                    status.text = "No local Wi-Fi address found. Connect to Wi-Fi and try again."
                    return@setOnClickListener
                }
                sessionToken = UUID.randomUUID().toString().replace("-", "")
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
            }
        }

        val stopButton = Button(this).apply {
            text = "Stop sharing"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                status.text = "Sharing stopped."
                currentUrl = ""
                urlText.text = ""
                copyButton.isEnabled = false
            }
        }

        copyButton = Button(this).apply {
            text = "Copy secure URL"
            isEnabled = false
            setOnClickListener {
                if (currentUrl.isNotBlank()) {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("SantaFe Mirror URL", currentUrl))
                    status.text = "URL copied. Open it in your PC browser after installing the trust certificate."
                }
            }
        }

        layout.addView(heading)
        layout.addView(explanation)
        layout.addView(status)
        layout.addView(urlText)
        layout.addView(fingerprintText)
        layout.addView(startButton)
        layout.addView(copyButton)
        layout.addView(stopButton)
        setContentView(layout)
    }

    @Deprecated("Activity result API retained for this compact prototype")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != requestCapture) return

        if (resultCode != RESULT_OK || data == null) {
            status.text = "Screen-capture permission was not granted."
            return
        }

        val ip = findLocalIpv4Address()
        if (ip == null) {
            status.text = "No local Wi-Fi address found. Connect to Wi-Fi and try again."
            return
        }

        val serviceIntent = Intent(this, CaptureService::class.java).apply {
            putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(CaptureService.EXTRA_DATA, data)
            putExtra(CaptureService.EXTRA_TOKEN, sessionToken)
            putExtra(CaptureService.EXTRA_IP, ip)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }

        currentUrl = "https://$ip:${CaptureService.PORT}/$sessionToken/"
        urlText.text = "Open this URL on your PC:\n$currentUrl"
        fingerprintText.text = "Preparing the PC trust certificate…"
        status.text = "Secure stream is starting. The certificate will be saved in Downloads."
        copyButton.isEnabled = true

        // The service generates the local CA certificate and writes its fingerprint to preferences.
        refreshServiceDetails(attempt = 0)
    }

    private fun refreshServiceDetails(attempt: Int) {
        val prefs = getSharedPreferences(CaptureService.PREFS, MODE_PRIVATE)
        val error = prefs.getString("last_error", null)
        val fingerprint = prefs.getString("ca_fingerprint", null)
        val certName = prefs.getString("ca_filename", null)

        when {
            !error.isNullOrBlank() -> {
                status.text = "Could not start secure sharing: $error"
            }
            !fingerprint.isNullOrBlank() -> {
                status.text = "Secure sharing started. Install the matching certificate on your own PC before opening the URL."
                fingerprintText.text =
                    "SHA-256 certificate fingerprint:\n$fingerprint\n\nCertificate file in Downloads:\n${certName ?: "SantaFeMirror-RootCA.cer"}"
            }
            attempt < 16 -> {
                uiHandler.postDelayed({ refreshServiceDetails(attempt + 1) }, 500L)
            }
            else -> {
                fingerprintText.text = "Certificate is taking longer than expected. Check Downloads and the sharing notification."
            }
        }
    }

    private fun findLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallback: String? = null
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress &&
                        !address.isLinkLocalAddress && address.isSiteLocalAddress
                    ) {
                        val value = address.hostAddress ?: continue
                        if (networkInterface.name.startsWith("wlan") ||
                            networkInterface.name.startsWith("wifi") ||
                            networkInterface.name.startsWith("eth")
                        ) return value
                        if (fallback == null) fallback = value
                    }
                }
            }
            fallback
        } catch (_: Exception) {
            null
        }
    }
}

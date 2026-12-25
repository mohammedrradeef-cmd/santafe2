# SantaFe Mirror v0.3

## What's new
- HTTPS/TLS 1.2+ for the browser page and video stream.
- A private local root certificate is created inside the app's private storage.
- The public root certificate is saved to the phone's Downloads folder.
- The app displays the SHA-256 fingerprint and a one-tap Copy URL button.
- Capture is capped at 960px and approximately 10 frames per second to reduce load.

## Build
This repository folder is `SantaFeMirror-v0.3`. Open it in Android Studio, or use the supplied GitHub Actions workflow under `.github/workflows/build-v03.yml`.

## Test on a private Wi-Fi network
1. Install the v0.3 APK on the phone.
2. Connect the phone and PC to the same trusted private Wi-Fi network.
3. Open SantaFe Mirror and tap **Start secure sharing**.
4. Approve Android's screen-capture prompt.
5. The app shows an `https://` URL and the certificate SHA-256 fingerprint.
6. Transfer the `SantaFeMirror-RootCA-...cer` file from the phone's Downloads folder to your own Windows PC.
7. On Windows, double-click that certificate, choose **Current User**, choose **Place all certificates in the following store**, select **Trusted Root Certification Authorities**, and finish.
8. Restart the browser, then open the exact HTTPS URL shown in the app.
9. Tap **Stop sharing** when finished.

Only install this root certificate on your own PC and only when its SHA-256 fingerprint matches the fingerprint displayed by your phone. Do not install certificates sent by other people. You can remove this test certificate later from the Current User Trusted Root Certification Authorities store.

## Security notes
- The browser page and MJPEG video frames are carried inside TLS, so their network traffic is encrypted.
- The URL also contains a random session token. Keep the URL private.
- The root CA private key stays in the app's private storage; only its public certificate is exported.
- This is a local-network prototype, not a public internet server.
- Use a trusted private Wi-Fi network. Stop sharing when finished.
- No audio, touch-back control, H.264, or direct VehiConn DA4 support is implemented yet.
- A browser will show a certificate warning until you install and trust the matching certificate on your own PC.
- Do not interact with a mirrored display while driving.

## Compatibility
- Android 10 or later (minSdk 29).
- Compiles against Android SDK 36.
- Java/Kotlin JVM target 17.

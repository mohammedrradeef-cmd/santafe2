# SantaFe Mirror v0.2

## What this version does
- Requests Android screen-capture permission.
- Captures the screen with MediaProjection.
- Converts captured frames to JPEG and streams them as MJPEG over local Wi-Fi.
- Hosts a simple viewing page on the phone at port 8080.
- Uses a random session token in the URL.

## Test
1. Install the debug APK on the phone.
2. Connect the phone and a PC to the same trusted private Wi-Fi network.
3. Open SantaFe Mirror and tap **Start live sharing**.
4. Approve Android's screen-capture prompt.
5. Open the URL shown in the app on the PC browser.
6. Tap **Stop sharing** when finished.

## Important limitations
- This is a local-network browser receiver test, not direct VehiConn DA4 integration.
- It sends video only: no audio and no touch-back control.
- MJPEG is intentionally simple for a first end-to-end streaming test; it can use significant Wi-Fi bandwidth and battery.
- Any device on the same network that obtains the session URL may view the stream. Use a trusted private network, do not share the URL, and stop sharing when finished.
- Some apps protect their content from screen capture and may appear black.
- Do not use or interact with a mirrored display while driving.

## Build
Use Android Studio or a GitHub Actions workflow. The project compiles against Android SDK 36 and targets SDK 35.

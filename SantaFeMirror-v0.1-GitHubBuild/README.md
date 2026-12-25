# SantaFe Mirror v0.1 (starter source)

This is an Android Studio starter project for the phone-side screen-capture prototype.

## What it does
- Requests Android's system screen-capture consent.
- Starts a foreground media-projection service.
- Creates an H.264 encoder and feeds it from a virtual display.

## What it does NOT do yet
- It does not send video to the VehiConn DA4.
- It does not implement a car-side receiver.
- It does not provide remote touch control.
- DA4 compatibility is unknown until the dongle can be inspected/tested.

## Build
Open this folder in a recent Android Studio with Android SDK 36 installed, then build the `app` module.

The project targets SDK 35 for broad compatibility while compiling against SDK 36. Android requires fresh user consent for each MediaProjection session. Test only while parked; do not interact with a mirrored screen while driving.

# AAOS Remote Lab

An early Android Automotive edge-AI lab prototype. One Android app has **Remote control** and **IVI display** modes. The first intended remote is the Samsung Galaxy M17e 5G; the first map integration is Google Maps. A Qualcomm IVI target has not been selected, so this project does not access vehicle signals or claim board-specific AI acceleration.

## What works in the current code

- The phone can host a token-paired HTTP relay while the app is open. The Mac/IVI emulator and phone need to be on the same reachable private Wi-Fi network.
- Phone Remote shows a QR code containing the current phone relay address and pairing code. The Mac preview can scan it with the Mac camera; manual copy/paste remains available.
- Phone Remote queues typed requests locally for the paired IVI, accepts a place name such as `Chennai`, and supports Android speech recognition that sends recognized text. Speech recognition may use an installed online service; `EXTRA_PREFER_OFFLINE` is a preference, not a guarantee of on-device recognition.
- Phone Remote includes a directional pad plus Home, Apps, Maps, Spotify, and Back controls. The Mac preview reflects these actions and lists incoming requests in its live activity panel. The phone app is the remote; the separate IVI display belongs on the car or in the Mac preview.
- The Mac preview displays an in-page map centered on browser location and can draw a driving route after driver confirmation. **Open in Google Maps** hands the destination and current coordinates to Google Maps in another tab; turn-by-turn availability depends on the device and Maps app. Spotify content loads through supported in-page embeds when a Spotify item link is provided. These are browser-preview integrations; Android IVI behavior is separate.
- The Mac map uses OpenStreetMap data and public geocoding/routing services for development. Those shared public services are not sized or guaranteed for production-scale traffic. The assistant does not provide live traffic or vehicle navigation.
- Android's Storage Access Framework lets the phone select an EVM folder. The IVI UI can list its top-level entries. The phone relay has a token-protected document-download endpoint, but the IVI UI does not yet provide file selection or download controls. Recorded M4A files and per-event JSON snapshots are written under `Storage/voice` and `Storage/logs/events` on the selected drive.
- A SQLite event queue and voice clips received without a selected drive stay in app-private phone storage. The event queue is not yet reconstructed from USB after reinstall. Select and keep the EVM connected if you want recording and event snapshots exported there.
- The optional Mac Python relay remains a development fallback and stores data under `.runtime/`.

This is a development prototype, not a production or safety-certified in-vehicle system. It has no vehicle-HAL/CAN access, wake-word service, robust offline speech stack, custom NPU integration, background relay service, encrypted transport, production pairing, or automotive distraction-optimized UI. Do not use it while driving; evaluate it while parked.

## Run the phone-to-IVI flow

1. Build and install the APK on the phone and an AAOS emulator/device.
2. On the phone, choose **Remote control**, connect the EVM, tap **Select EVM folder**, and select the `AAOS_LAB` root (or another writable folder). Grant the requested access.
3. Tap **Start phone relay**, then **Copy pairing info**. Keep the app open.
4. On the Mac preview, paste the copied line and tap **Connect phone**. For the Android IVI app, use its **IVI display** mode and enter the phone relay address and pairing code there.
5. Try a typed command such as `navigate to Chennai`, or tap **Speak request** on the phone. The IVI displays the parsed destination and asks for confirmation; confirm to show the route in the in-page map. Test route phrases such as `avoid tolls` only while parked.
6. Voice recording uses explicit **Start voice recording** and **Stop and send recording** actions. The recording is archived on the selected EVM. It is separate from **Speak request**, which uses Android SpeechRecognizer and sends text. The IVI does not transcribe uploaded M4A clips yet.

The built-in relay is development-only: it uses cleartext HTTP on the local network, and the token is a prototype pairing mechanism rather than production authentication. Use only a trusted private network.

## Build status and next setup

The app builds successfully as a debug APK using the included Gradle 8.7 wrapper (JDK 17 required). The APK is installed on the Galaxy M17e and the app opens. This Mac still has Android Studio 2020.3, too old for the configured Android Gradle Plugin/Kotlin versions. An Android 35 Automotive ARM64 Play Store image and SDK tools are installed on the EVM, and an AVD was created there. Its first boot stalled in storage I/O on exFAT and never appeared in ADB. The Galaxy's Android version and actual OTG folder access still need confirmation on the device.

## Show the IVI on the Mac screen

The Android 35 AAOS image is on the EVM, but the emulator has not booted it successfully. For a Mac-screen phone-to-IVI demo, use the browser preview, which connects to the same phone relay:

1. Keep the phone app in **Remote control** mode and tap **Start phone relay**, then **Copy pairing info**.
2. On the Mac, open Terminal at the project root, load the local model path, and run:

   ```sh
   source scripts/load-local-model-env.sh
   python3 scripts/ivi-screen.py
   ```

3. Open `http://127.0.0.1:8766` in Safari or Chrome. Paste the copied pairing info and tap **Connect phone**. Keep both devices on the same private Wi-Fi network.
4. From the phone, type a question or instruction in the multiline request field, or use **Speak a request** to transcribe speech. The Mac preview runs the request through the local GGUF model with llama.cpp. The model can reply, open Maps or Spotify, change a supported route option, or suggest a destination; the IVI asks for confirmation before opening directions. The reply also appears in the phone activity feed.

This browser screen is a development preview, not an AAOS emulator. Speech input comes from the phone; browser text-to-speech speaks the IVI reply. The local model runs only on the Mac and its GGUF path comes from `AAOS_LAB_GGUF_PATH`. The pairing token stays in Mac process memory and is not saved by the preview.

See [USER_MANUAL.md](USER_MANUAL.md) for phone installation, EVM folder selection, the full Mac/phone connection steps, and troubleshooting.

The Mac-hosted relay can be started from the repository root with:

```sh
python3 relay/server.py
```

For the Android emulator, the Mac host is reachable at `http://10.0.2.2:8765`.

## EVM drive

The 64 GB EVM drive is exFAT and named `AAOS_LAB`. The current source snapshot and debug APK are on the drive. Android SDK tools, the Android 35 Automotive ARM64 image, and an AVD are installed there; the AVD has not booted successfully from exFAT yet. AI models and a Python environment are not installed. `Tools/scripts/load-aaos-env.sh` checks the enrolled volume UUID and filesystem and then exports drive-based paths; source it after mounting the drive:

```sh
. /Volumes/AAOS_LAB/Tools/scripts/load-aaos-env.sh
```

The script discovers the current disk identifier at runtime. Drive UUID metadata is intentionally kept off the public repository. Android access to the drive uses the phone's folder picker, not the Mac path.


start with the ESP32-S3-BOX-3 for experimenting with voice, then shape the design into a handheld remote. Use Wi‑Fi to carry recorded voice and BLE for pairing or button controls. The current phone app and Mac preview don’t support either device yet, so buying one starts the hardware prototype phase; it won’t work with the IVI immediately.

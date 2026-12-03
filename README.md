# AAOS Remote Lab

An early Android Automotive edge-AI lab prototype. One Android app has **Remote control** and **IVI display** modes. The first intended remote is the Samsung Galaxy M17e 5G; the first map integration is Google Maps. A Qualcomm IVI target has not been selected, so this project does not access vehicle signals or claim board-specific AI acceleration.

## What works in the current code

- The phone can host a token-paired HTTP relay while the app is open. The Mac/IVI emulator and phone need to be on the same reachable private Wi-Fi network.
- The remote supports typed commands, Android speech recognition that sends recognized text, and deliberate start/stop M4A recording. Speech recognition may use an installed online service; `EXTRA_PREFER_OFFLINE` is a preference, not a guarantee of on-device recognition.
- The IVI mode polls for commands, speaks prompts, recognizes a small set of destination and route-option phrases, and asks the driver to confirm a destination before handing it to Google Maps.
- Google Maps receives navigation and allowlisted route-option intents. The assistant does not calculate routes itself and cannot guarantee Maps is installed or enabled on an AAOS image.
- Android's Storage Access Framework lets the phone select an EVM folder. The IVI can list its top-level entries and download a selected document by document ID. Recorded M4A files and per-event JSON snapshots are written under `Storage/voice` and `Storage/logs/events` on the selected drive.
- A SQLite event queue and voice clips received without a selected drive stay in app-private phone storage. The event queue is not yet reconstructed from USB after reinstall. Select and keep the EVM connected if you want recording and event snapshots exported there.
- The optional Mac Python relay remains a development fallback and stores data under `.runtime/`.

This is a development prototype, not a production or safety-certified in-vehicle system. It has no vehicle-HAL/CAN access, wake-word service, robust offline speech stack, custom NPU integration, background relay service, encrypted transport, production pairing, or automotive distraction-optimized UI. Do not use it while driving; evaluate it while parked.

## Run the phone-to-IVI flow

1. Build and install the APK on the phone and an AAOS emulator/device.
2. On the phone, choose **Remote control**, connect the EVM, tap **Select EVM folder**, and select the `AAOS_LAB` root (or another writable folder). Grant the requested access.
3. Tap **Start phone relay**. Keep the app open and note its local IP address and pairing token.
4. On the IVI, choose **IVI display**, enter `http://<PHONE_IP>:8765` and the token, then tap **Start receiving requests**.
5. Try a typed command such as `navigate to Chennai`, or tap **Speak request** on the phone. The IVI displays the parsed destination and asks for confirmation; tap **Start Google Maps navigation** to hand it to Maps. Test route phrases such as `avoid tolls` only while parked.
6. Voice recording uses explicit **Start voice recording** and **Stop and send recording** actions. The recording is archived on the selected EVM. It is separate from **Speak request**, which uses Android SpeechRecognizer and sends text. The IVI does not transcribe uploaded M4A clips yet.

The built-in relay is development-only: it uses cleartext HTTP on the local network, and the token is a prototype pairing mechanism rather than production authentication. Use only a trusted private network.

## Build status and next setup

The app builds successfully as a debug APK using the included Gradle 8.7 wrapper (JDK 17 required). This Mac still has Android Studio 2020.3, too old for the configured Android Gradle Plugin/Kotlin versions. An Android 35 Automotive ARM64 Play Store image and SDK tools are installed on the EVM, and an AVD was created there. Its first boot stalled in storage I/O on exFAT and never appeared in ADB. The APK has not been installed on a handset or emulator. The Galaxy's Android version and actual OTG behavior still need confirmation on the device.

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

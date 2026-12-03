# AAOS Remote Lab prototype

This first code slice connects a Samsung phone controller to an IVI display through a local relay running on the Mac. The same Android APK has two modes: **Remote control** and **IVI display**.

## Current scope

- Text requests are queued on the Mac and displayed by the IVI client.
- The phone can record a push-to-talk M4A clip and upload it to the Mac relay.
- Events and uploaded clips persist under `.runtime/` by default. Set `AAOS_DATA_ROOT` later to place runtime data on the enrolled EVM drive.
- The IVI currently displays received text/audio events. It does not transcribe audio, start navigation, access vehicle signals, or control a vehicle.

## Local relay

From the repository root:

```sh
python3 relay/server.py
```

The relay prints a random pairing token and stores data in `.runtime/`. Keep the terminal open. This development relay uses unencrypted HTTP; use it only on a trusted private network. It is not a production transport.

Find the Mac's Wi-Fi IP address in **System Settings → Wi-Fi → Details**. The phone and Mac must be on the same trusted Wi-Fi network. If macOS asks whether Python may accept incoming connections, allow it for this private-network test. On the Samsung phone, open the app and select **Remote control**, then enter:

- Relay address: `http://<MAC_WIFI_IP>:8765`
- Pairing token: the token printed by the relay

The IVI emulator uses `http://10.0.2.2:8765` to reach a server on the Mac host. Enter the same token and select **IVI display**.

## Android project status

Open `android/` in a current Android Studio to build/install the app. This Mac currently has Android Studio 2020.3 and no AAOS system image installed. Upgrade Android Studio before Gradle sync, then install an AAOS ARM64 emulator image in SDK Manager and create an Automotive AVD. The drive-first target is to place the SDK, AVD, build caches, models, and persistent data on the EVM drive; that relocation is not implemented yet. For the first app build, the already installed SDK remains on the Mac until the EVM volume is safely identified and prepared.

The app includes development-only cleartext HTTP so it can reach the local relay. Do not use this manifest setting for a released app. Audio is recorded only after tapping **Start voice recording**, and it is uploaded only after tapping **Stop and send recording**.

## EVM drive

The EVM drive is not needed for this first local-network prototype. Do not format it yet. We will connect it when implementing drive discovery with `diskutil`, USB file selection/serving from the phone, and relocation of persistent lab data/tooling. At that point we must first verify the mounted volume, UUID, filesystem, backup status, and free capacity. The intended portable layout and launcher behavior are documented in `docs/portable-evm-architecture.md`.

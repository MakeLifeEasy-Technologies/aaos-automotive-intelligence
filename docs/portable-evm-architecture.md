# EVM Drive-First AAOS Lab — Requirements and Architecture

**Purpose:** Record the requested portable setup before implementing drive setup scripts.  
**Host:** MacBook Air M1, 16 GB RAM  
**Drive:** EVM 64 GB USB-C  
**Status:** Requirements captured; disk format and device identity must be verified before setup.

## What I understood

The EVM pendrive should be the persistent home of the AAOS Edge AI lab. When it is connected to the Mac, the lab should:

- Keep the project source, configuration, Android SDK packages, AAOS emulator/AVD data, AI models, Python environment, datasets, database, logs, APKs, and scripts on the EVM drive wherever the host operating system permits.
- Use `diskutil` at launch to identify and validate the mounted EVM volume. Environment variables should be populated from the currently mounted volume, rather than relying on a hard-coded `/dev/diskN` identifier.
- Provide a simple, repeatable launcher that checks the drive and required components, sets paths, and starts the lab. In this project, “plug and play” means **connect the drive, launch one entry point, and receive clear diagnostics**.
- Preserve data between sessions and avoid formatting or deleting anything automatically.

The Mac still supplies macOS, CPU/GPU, USB drivers, and any host applications that cannot safely or practically run from removable storage. This is a drive-first setup, not a claim that the USB drive alone is a bootable Mac or Android development computer.

## Runtime environment discovery

The launcher will use the stable volume name `AAOS_LAB` as the mount point (`/Volumes/AAOS_LAB`) and `diskutil info` to obtain the current device and volume metadata. It must validate the expected volume UUID after initial enrollment. The device identifier, such as `disk4s1`, is discovered on each launch and is never persisted as the drive's identity because macOS can assign a different identifier after reconnecting.

Environment variables to populate after validation:

| Variable | Purpose |
|---|---|
| `AAOS_LAB_ROOT` | Validated mount point, normally `/Volumes/AAOS_LAB` |
| `AAOS_LAB_VOLUME_UUID` | Volume UUID returned by `diskutil info` |
| `AAOS_LAB_DEVICE_IDENTIFIER` | Current device identifier returned by `diskutil info`; informational/runtime only |
| `AAOS_LAB_FILESYSTEM` | Detected filesystem, such as APFS or exFAT |
| `ANDROID_HOME` / `ANDROID_SDK_ROOT` | Android SDK rooted on the drive |
| `ANDROID_USER_HOME` | Android user configuration rooted on the drive |
| `ANDROID_AVD_HOME` | Emulator virtual-device data rooted on the drive |
| `GRADLE_USER_HOME` | Gradle caches and downloaded build dependencies on the drive |
| `OLLAMA_MODELS` | Local model storage on the drive, if using Ollama on the Mac |
| `AAOS_DATA_ROOT` | Databases, logs, datasets, and exports on the drive |
| `AAOS_PYTHON_ENV` | Python environment path on the drive, if validated for the chosen filesystem/runtime |

The setup script may run read-only inventory commands such as `diskutil list external physical` and `diskutil info /Volumes/AAOS_LAB`. It must stop if the expected volume is missing, the UUID does not match, or the detected filesystem is not the configured one. It must never infer a disk to erase from a sample device number.

## Proposed drive layout

```text
AAOS_LAB/
├── config/                  # machine-specific enrollment and lab configuration
├── android-sdk/             # SDK packages and command-line tools
├── android-user/            # Android configuration and AVD data
├── gradle/                  # Gradle caches
├── workspace/
│   ├── android/              # Kotlin AAOS application source
│   ├── ai-service/           # Mac-local prototype service source
│   └── docs/                 # architecture and setup docs
├── AI/
│   ├── models/               # selected vision, sensor, and LLM models
│   ├── datasets/             # curated, documented test inputs
│   └── logs/                 # inference logs with sensitive data excluded
├── Storage/
│   ├── database/             # persistent lab database and backups
│   ├── telemetry/            # simulated or explicitly imported test data
│   └── exports/              # APKs and portable reports
├── Tools/
│   ├── scripts/              # validate, initialize, launch, stop, eject guidance
│   └── python-env/            # Python environment, if filesystem allows
└── Documentation/
```

The 64 GB capacity is a hard limit. Actual usable capacity is lower, and Android SDK/AAOS images, Python packages, and model files compete for it. The launcher and setup process must report free space and refuse a download or installation that would leave the configured reserve. Start with one AAOS image, compact fixtures, and one small model per task; add large models or datasets only after checking free space.

## Remote-control concept: voice plus USB drive

The product goal also includes a handheld remote that can accept the EVM drive through USB-C, capture a deliberate voice command, and communicate with the IVI over a local wireless network. The controller is a separate product component from the Mac development lab.

The wireless-mouse analogy is useful for the interaction: pair a handheld controller with an IVI receiver, then use it without internet. A normal EVM pendrive is passive storage, though; unlike a mouse receiver, it has no radio, processor, pairing logic, or firmware. Wireless behavior must come from the phone or from a purpose-built active USB-C device.

```mermaid
flowchart LR
    Drive["EVM USB-C drive\nmedia, selected data"]
    Remote["Handheld controller\nUSB host, push-to-talk mic, pairing"]
    Net["Private local Wi-Fi link\nno internet required"]
    IVI["AAOS IVI\nvoice assistant, navigation/media adapters"]
    Drive <--> Remote
    Remote <--> Net
    Net <--> IVI
```

### First prototype

- Use an Android phone as both the handheld remote and wireless bridge before designing custom hardware. Plug the EVM drive into the Samsung phone using its USB-C host/OTG capability; the app uses Android's document/storage APIs to select files. The phone captures push-to-talk audio and connects to the IVI over a private local network.
- Pair the phone and IVI on a private local link. For the first lab demonstration, use a dedicated local Wi-Fi access point or a phone hotspot if the IVI/emulator can join it reliably. Wi-Fi Direct is an alternative only after confirming support on both devices. Keep the transport behind an interface so the link can change later. Use Wi-Fi for audio/media transfer; BLE can be evaluated for discovery or simple pairing controls.
- The controller app provides an explicit push-to-talk control and visible recording state. It records only while the user holds/taps the control, then sends the short audio clip to the IVI over the local link. The IVI performs recognition and assistant routing locally when that capability is available. A later version may send a transcript instead if voice processing runs on the controller.
- The IVI sends an allowlisted request for a selected media file; the controller serves only that selected file or approved folder. Do not expose the entire USB volume as an unauthenticated network share, and do not allow both devices to modify the same file concurrently.
- Begin with typed commands and a test audio clip before live recording. Then validate push-to-talk capture, transfer interruption/retry, file access, pairing, and operation with internet disconnected.

The current code uses a Mac-hosted relay because it is the simplest way to test both app modes while the IVI runs in an emulator. That relay is a development broker, not the final phone-to-IVI topology. After the app flow works, move the relay/file-serving role to the Samsung phone and test the IVI connecting directly over the phone's local Wi-Fi network.

### Link and privacy requirements

- Use explicit pairing and an authenticated encrypted application protocol for a real device implementation. A Wi-Fi hotspot provides connectivity; it does not by itself authenticate the controller or protect application data.
- Keep the controller API limited to the paired IVI, selected media, and defined assistant requests. Apply message size/time limits and reject unknown actions.
- Do not capture continuously or upload ambient audio. Show when recording is active, let the user cancel, and define whether audio is discarded after transcription or saved by explicit choice.
- Treat a wireless remote as an input/accessory, not as a safety authority. Navigation actions still pass through the IVI's validated adapter and the applicable driving UI rules.

### Dedicated remote is a later hardware milestone

A custom remote can replace the phone after the interaction and wireless protocol are validated. It would need a USB-C host/data role for the pendrive, microphone and audio capture path, physical push-to-talk/stop controls, a local wireless radio, pairing/security support, and a power design.

A direct-plug receiver/dongle is another possible product shape, but it must be an **active** device containing a processor, wireless radio, firmware, and either its own storage or a USB storage interface. The phone app would pair to that receiver and send commands/files to it; the receiver would communicate with the IVI over USB and/or a local wireless link. If the IVI and phone can both write to shared storage, a single-writer/locking design is required to prevent filesystem corruption. USB device roles, AAOS driver support, and mount permissions must be validated on the actual IVI before selecting this design. A passive pendrive alone cannot act as the wireless receiver.

The exact hardware and operating system should be selected only after testing the phone-based prototype and confirming the IVI's USB and wireless interfaces.

## Filesystem and portability tradeoff

There is no single filesystem choice that makes the complete development runtime equally portable across macOS, Windows, and Android:

- **APFS** is the preferred choice for a Mac-only drive-first lab, especially for executable tools, virtual environments, caches, and databases. Other platforms may not read/write it natively.
- **exFAT** is useful for exchanging files across platforms, but executable tools, Python virtual environments, permissions, symlinks, and active database workloads can behave differently from a Mac filesystem. A full Android SDK/emulator toolchain on exFAT must be validated before treating it as supported.
- Android applications that access a USB drive must use Android's supported storage access APIs and device permissions; they cannot assume the Mac path `/Volumes/AAOS_LAB` or direct POSIX access.

For the stated Mac development lab, the default implementation target is **APFS and Mac-only operation**. If direct Android/Windows access to the same drive is a requirement, that is a different supported configuration and must be verified before formatting. The EVM drive must be backed up first; any formatting action is manual and must use the device identifier verified from the user's own `diskutil` output.

## What “plug and play” can mean on macOS

macOS can mount the drive when connected, but it does not safely run arbitrary programs from a USB device automatically. Therefore the intended workflow is:

1. Connect the EVM drive.
2. Open/run the lab launcher from the drive (or a small launcher installed on the Mac).
3. The launcher validates the volume UUID, filesystem, free space, and required files; exports the environment variables above; and checks the Android SDK, emulator, AI service, and model state.
4. It starts only the requested components and prints actionable errors if something is missing.
5. A stop/eject command stops processes that use the drive and tells the user when it is safe to eject.

No background auto-run, silent disk formatting, or silent dependency/model downloads are part of this design.

## Host applications and runtime caveats

- Android Studio itself is a macOS application normally installed on the Mac. The SDK, AVD, Gradle data, source, and lab data can be directed to the EVM drive, but the IDE and macOS system frameworks remain host dependencies.
- Android SDK tools and emulator images are not guaranteed to be portable between different Macs or host OS versions. The first target is this M1 Mac only.
- Python virtual environments can contain host- and path-specific launchers. The setup script must create/repair the environment at the validated stable mount path and verify it after a fresh mount; it must not promise cross-computer portability.
- An Ollama server launched as a macOS app may not inherit variables from a shell launcher. The runbook must configure and verify `OLLAMA_MODELS` for the actual server process, or launch the server in a controlled process with that environment.
- Running the emulator, local vision inference, and an LLM concurrently may exceed practical memory or storage limits. The launcher should support separate profiles (emulator only, AI only, combined) and the combined profile should be measured before it is treated as supported.

## Application and AI boundary

- The AAOS client is a Kotlin application. Its assistant, navigation, media, AI, and vehicle-signal integrations use replaceable interfaces.
- The first AI integration runs locally on the Mac and communicates with the emulator over a loopback development connection. This is a local development prototype, not proof of in-vehicle inference.
- The eventual IVI deployment requires the exact Qualcomm board/SoC, vendor AAOS build, drivers, model runtime/delegate, and OEM APIs. Any on-device/NPU claims must be measured on that hardware.
- Start navigation with a mock adapter; connect a selected provider only after its supported intents/API are known. Start vehicle signals with fixtures/emulator simulation; do not write vehicle controls.
- LLM output may propose an allowlisted navigation or media action. Deterministic validation controls whether the app executes it. The LLM is not an authority for vehicle control or safety-critical diagnostics.

## Implementation sequence

1. Read-only host and drive inventory: macOS version, internal/USB free space, `diskutil list external physical`, and `diskutil info` for the mounted EVM volume.
2. Confirm volume identity, backup status, and filesystem choice. Do not format until these are known.
3. Create a non-destructive initializer that makes the directory layout and writes a config manifest with the enrolled volume UUID.
4. Build and verify the dynamic environment loader using `diskutil info`; verify it refuses a wrong or absent volume.
5. Install SDK components and one AAOS emulator image onto the drive; boot and relaunch the emulator after unplug/reconnect.
6. Add the Kotlin application, local AI service, selected model(s), and persistent database one component at a time, checking free space at each step.
7. Add a one-entry launch/stop workflow, offline run, database persistence, and safe-eject verification.

## Not yet verified

- The EVM drive is not currently identified by this environment. A previous `diskutil` attempt failed because the DiskManagement framework was unavailable, so no mount state, UUID, filesystem, or free-space value is known here.
- No capacity estimate in this document guarantees that all desired SDK packages, emulator images, Python packages, vision weights, and a local LLM fit on the drive. Inventory actual package/model sizes before downloading.
- This file records the intended behavior. It does not format the EVM drive or claim a working plug-and-play launcher exists yet.
- The remote-control concept is an architecture proposal; no phone controller, wireless protocol, voice capture, or custom remote has been implemented or validated yet.

# AAOS Edge AI Lab — Final Architecture

**Status:** Baseline architecture for the development lab  
**Target lab host:** MacBook Air M1, 16 GB RAM  
**Portable storage:** EVM 64 GB USB-C drive  
**Target platform:** Android Automotive OS (AAOS); eventual Qualcomm IVI hardware is not yet specified

> **Storage decision update:** The user has since specified a drive-first portable lab and a Samsung phone as the first remote. For the current EVM layout, UUID discovery, environment variables, and launch flow, `docs/portable-evm-architecture.md` is the authoritative update and supersedes the internal-SSD storage recommendations below. Runtime migration is not implemented yet.

## 1. Purpose and boundary

This project builds an offline-capable AAOS development and demonstration lab. The first milestone runs an AAOS emulator on the Mac and runs local AI services on the Mac. It demonstrates application integration and persistent data handling. It does **not** demonstrate AI inference on a vehicle Qualcomm NPU, real vehicle signal access, production navigation, or production vehicle readiness.

The eventual vehicle deployment is a separate target. It requires the exact Qualcomm board/SoC, its vendor BSP and drivers, AAOS version, supported model runtime, vehicle HAL configuration, and the OEM's navigation and safety interfaces.

## 2. Final component architecture

```mermaid
flowchart LR
    USB["EVM USB drive\nsource, selected models, datasets, exports"]
    Mac["MacBook Air M1\nAndroid Studio, SDK, emulator, local AI services"]
    AAOS["AAOS ARM64 emulator\nKotlin IVI application"]
    App["Assistant application\nvoice UI, dialog, policy, adapters"]
    AI["Local AI service\nvision, sensor analysis, LLM adapter"]
    DB["SQLite working database\nMac internal storage"]
    Nav["Navigation provider adapter\nmock first; selected provider later"]
    VHAL["Vehicle signal adapter\nemulator data first; VHAL/OEM later"]
    USB <--> Mac
    Mac --> AAOS
    AAOS --> App
    App <--> AI
    App <--> Nav
    App <--> VHAL
    AI --> DB
    DB --> Mac
```

### Development host and storage

- **Mac internal SSD:** macOS, Android Studio, host runtime, and active build/AVD state when exFAT limitations or performance make removable execution unreliable.
- **EVM drive:** primary source workspace, portable Android SDK/AAOS image/AVD where validated, selected model files, datasets, logs, and exports. Keep substantial free space; do not plan around the advertised 64 GB as fully usable capacity.
- **Filesystem choice:** use **exFAT** if the same drive must move between macOS and Windows/Android devices. Use **APFS** only if it is Mac-only. Formatting erases the drive, so identify it in Disk Utility/`diskutil list` and back up its contents before any format operation. The project setup must never guess a disk number or format automatically.
- Treat the USB drive as removable storage: stop processes using it and eject it cleanly. Never remove it while the emulator, SDK manager, or a database is writing. Keep an active SQLite database on the phone/Mac and export closed backups or JSONL/CSV snapshots to USB; validate package and AVD behavior on exFAT before relying on drive execution.

### AAOS app

- Implement the IVI application in **Kotlin** as an Android Studio project.
- Separate UI, conversation state, policy/action validation, and platform integrations. Keep navigation, media, AI, and vehicle-signal interfaces behind adapters so a mock/emulator implementation can be replaced for the real board.
- Use Android for Cars App Library templates when building a supported driver-facing navigation or media app. A custom OEM-level assistant surface or privileged IVI integration may require platform/vendor permissions and OEM support; a regular app cannot assume access to privileged car APIs.
- The first emulator target is an **AAOS ARM64 system image** compatible with the M1 host, selected from the system images actually offered by the installed Android Studio. Android's emulator guide currently lists ARM64 AAOS images, including API 35 Extension 15. An emulator image validates app behavior, not the eventual board's vendor stack.

### Voice assistant and navigation

- The Kotlin app owns the conversation and orchestration. Speech recognition and text-to-speech sit behind interfaces so the first version can use available Android services, while an offline speech engine can be evaluated separately if the target device requires it.
- Model output is treated as a **request proposal**, not as an executable command. A deterministic allowlist validates each requested action and its parameters before the app invokes navigation or media adapters. Unsupported, ambiguous, or safety-sensitive requests receive a clarification or refusal.
- The first navigation adapter targets Google Maps using its documented Automotive intents for destinations and allowlisted route changes. The app asks the driver to confirm a parsed destination before opening Maps. Maps availability and intent behavior still need validation on the selected AAOS image and eventual Qualcomm board. If this project becomes a navigation app itself, implement the applicable Car App Library navigation service/templates and navigation-intent support; that is a larger product scope than a voice UI prototype.
- Voice features should be hands-free, brief, interruptible, and limited while driving. Do not expose unrestricted text entry or distracting conversational flows while moving. Follow the applicable AAOS/OEM distraction and audio-focus rules.

### AI services and the meaning of “edge” in each phase

**Phase 1 — Mac-local integration prototype:**

- Run a local Python service on the Mac for image inference, sensor-data analysis, and a local LLM adapter. Keep it bound to loopback and connect the emulator with ADB reverse forwarding during development.
- Use a small vision model and curated recorded images. Start sensor anomaly detection with synthetic/recorded signals and explicit units/ranges; do not describe statistical outliers as validated vehicle fault diagnosis.
- Use a small quantized local language model only if it fits available storage and memory. The model is optional for command routing; fixed intents and deterministic validation must remain usable offline without it.
- In this phase, AI is local to the **development host**, not running inside AAOS. It exercises the app/service boundary and offline flow, but does not prove in-vehicle edge acceleration.

**Phase 2 — Android/IVI on-device inference:**

- Move suitable vision and sensor models into the Android process using LiteRT where the model operators and target runtime support it. Evaluate the LLM runtime separately against the actual target hardware, model format, memory budget, and vendor support.
- Only claim Qualcomm CPU/GPU/NPU acceleration after measuring on the actual Qualcomm board with its production-intended drivers and runtime. A Mac M1 or emulator result is not evidence of Qualcomm NPU support.

Official LiteRT materials describe it as an on-device runtime, but specific accelerator support is hardware/delegate-dependent; qualify the exact target before committing to it.

### Vehicle signals

- Phase 1 uses a `VehicleSignalSource` interface backed by fixture files or emulator-supported simulated values. The app labels these as simulated data.
- Real AAOS vehicle properties come through the Vehicle HAL and car service with property availability and permissions determined by the system/vendor build. Android's VHAL guidance says new VHAL implementations use AIDL; this lab does not implement or replace a production VHAL.
- Do not connect the prototype to vehicle control signals. Predictive-maintenance output is advisory research until trained, validated, and reviewed against representative data and the target vehicle requirements.

### Persistence and data flow

- The app/service exchange versioned JSON over a local HTTP interface in the prototype. Keep the interface transport replaceable; do not ship debug cleartext networking as a production configuration.
- Store active event history in SQLite on the Mac internal SSD during development. Store model files and inputs as files, with metadata describing model version, source, checksum, units, and dataset provenance.
- Export closed database backups and append-only test results to the EVM drive. When the Android app runs on a real device, Android app data remains on that device unless the app explicitly exports it through Android's Storage Access Framework or an OEM-approved storage interface; it cannot assume a Mac USB path.
- Do not log microphone audio, raw navigation history, or user prompts by default. Make any research capture explicit, bounded, and removable.

## 3. Deployment and connectivity modes

| Mode | Components available | Expected behavior |
|---|---|---|
| Online setup | Mac internet access | Install SDK/dependencies and download explicitly selected model files and test data. |
| Offline lab | Mac, emulator, cached dependencies/models | Run the app and local AI modules without cloud requests; navigation uses a mock/offline provider unless map data is available. |
| Eventual IVI target | Qualcomm IVI board, vendor image and supported runtimes | Validate app, speech, map provider, signals, resource usage, and acceleration on the actual device. This is not supplied by the Mac emulator. |

The app must display or internally track whether a capability is online, local, simulated, or unavailable. Do not silently imply that an unavailable map/LLM service is operating offline.

## 4. Project structure

```text
aaos-edge-lab/
├── android/                 # Kotlin AAOS application
├── ai-service/              # Mac-local prototype API and model adapters
├── data/
│   ├── fixtures/            # synthetic/recorded test inputs with provenance
│   └── schemas/             # versioned API and event schemas
├── docs/                    # architecture and setup documentation
├── scripts/                 # non-destructive setup and launch helpers
└── exports/                 # generated artifacts; not treated as source
```

The EVM drive is the intended primary portable workspace for source and artifacts. SDK/AVD execution is being attempted there; if exFAT causes runtime or performance problems, keep active runtime state on the Mac and sync durable source and data to the drive.

## 5. Delivery sequence and acceptance gates

1. **Host/storage inventory:** confirm macOS version, available internal SSD space, Android Studio/SDK status, and identify the external drive read-only. Decide APFS vs exFAT before formatting; format only after backup and explicit confirmation of the identified device.
2. **AAOS shell app:** create Kotlin project, boot one compatible AAOS emulator, and verify app launch, lifecycle, landscape layout, and logging.
3. **Assistant interaction:** implement typed destination/command input first, then speech input/output behind interfaces. Verify clarifications and allowlist behavior with mock actions.
4. **Local AI service:** add the host service, health/version endpoint, sensor fixture analysis, image inference, and optional local LLM. Verify offline behavior after setup downloads are complete.
5. **Navigation adapter:** use the selected Google Maps intents, then verify destination and route-change behavior on the AAOS image and actual target board.
6. **Persistence/export:** verify event schema migrations, SQLite checkpoint/backup, USB export, safe removal, and recovery after relaunch.
7. **Target-board qualification:** obtain Qualcomm board/SoC, AAOS/vendor image, SDK/API, NPU runtime/delegate, navigation provider, and OEM VHAL contract. Re-run functional and performance validation on that target before describing the system as in-vehicle edge AI.

## 6. Explicit non-goals for this lab baseline

- Building a production AAOS system image or replacing OEM HALs.
- Direct CAN-bus access or writing vehicle controls.
- Claiming that the Mac-hosted prototype runs on the IVI NPU.
- Building a full navigation/map engine before a provider and data source are selected.
- Treating model-generated text as a trusted diagnostic or vehicle-control decision.

## 7. Platform references

- [Test using the Android Automotive OS emulator](https://developer.android.com/training/cars/testing/emulator)
- [Android for Cars App Library](https://developer.android.com/training/cars/apps/library)
- [Build a navigation app](https://developer.android.com/training/cars/apps/navigation)
- [Vehicle HAL overview](https://source.android.com/docs/automotive/vhal)
- [Vehicle HAL reference implementation](https://source.android.com/docs/automotive/vhal/reference-implementation)
- [LiteRT documentation](https://ai.google.dev/edge/litert)
- [LiteRT-LM mobile actions guide](https://ai.google.dev/gemma/docs/mobile-actions)

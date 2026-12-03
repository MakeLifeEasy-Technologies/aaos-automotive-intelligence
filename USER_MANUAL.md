# AAOS Remote Lab — User Manual

This manual covers the Galaxy phone remote, the EVM USB drive, and the Mac IVI browser preview. The preview is a development screen, not an AAOS emulator. It receives phone requests, speaks prompts using the Mac browser, and opens Google Maps in a browser tab after confirmation.

## 1. Install or update the phone app

The latest debug APK is stored on the EVM at:

```text
Applications/apk/aaos-remote-lab-debug.apk
```

1. In Finder, eject `AAOS_LAB` from the Mac.
2. Connect the EVM to the Galaxy M17e with its USB-C port.
3. Open **My Files → USB storage / AAOS_LAB → Applications → apk**.
4. Tap `aaos-remote-lab-debug.apk`, then tap **Install** or **Update**.
5. If Android blocks it, open the prompt’s **Settings**, allow **My Files** to install unknown apps, return to the APK, and retry.

## 2. Give the app access to the EVM

1. Open **AAOS Remote Lab → Remote control**.
2. Tap **Select EVM folder**.
3. Choose the `AAOS_LAB` root if Android allows it, then tap **Use this folder → Allow**.
4. If Android does not allow the drive root, choose a writable folder on the EVM, such as `workspace/aaos-edge-lab`.
5. Confirm the app displays the selected folder. Recorded clips and event snapshots are written below that folder under `Storage/voice` and `Storage/logs/events`.

The first microphone request appears when you use **Speak request** or start recording. Allow microphone access for those features.

## 3. Start the phone relay

1. Connect the phone and Mac to the same private Wi‑Fi network. A phone hotspot is also suitable if both devices are connected to it.
2. In the phone app’s **Remote control** screen, tap **Start phone relay**.
3. Keep the app open. It displays one or more relay addresses and a short pairing code formatted like `8KFD-4M3Q-7W2V`.
4. Use an address shown by the phone in the form `http://PHONE_IP:8765`. Do not use `127.0.0.1`, `10.0.2.2`, or the Mac’s address.

The latest app uses a 12-character code with unambiguous letters and digits. Type it with or without hyphens; the Mac preview ignores spaces and hyphens. Older APKs show a longer token—install the current APK from the EVM to get the short code.

## 4. Open the IVI screen on the Mac

1. In Terminal, go to the project folder and start the screen:

   ```sh
   cd "/Users/aravindhraam/Desktop/Projects MakeLifeEasy/aaos"
   python3 scripts/ivi-screen.py
   ```

2. Open **http://127.0.0.1:8766** in Safari or Chrome.
3. Enter the phone relay address and short pairing code, then select **Connect phone**.
4. Wait for the screen to show **PHONE CONNECTED**.

Keep the Terminal process running while you use the preview. The pairing code is held in memory and is not saved by the Mac preview.

## 5. Send a destination or route change

From the phone’s **Remote control** screen:

- For text, enter `navigate to Chennai` and tap **Send request**.
- For speech, tap **Speak request**, say `navigate to Chennai`, and wait for the recognized text to be sent.
- Route options include `avoid tolls`, `allow tolls`, `avoid highways`, `allow highways`, `avoid ferries`, and `allow ferries`.

The Mac screen speaks the prompt and asks you to confirm a destination. Select **Confirm & open Maps** to open Google Maps directions in a browser tab. Route choices are kept on the preview screen and included with the next directions request.

Voice input uses Android’s installed speech service; offline operation depends on the service and language data on the phone. **Speak request** sends recognized text. The separate **Start voice recording → Stop and send recording** flow archives an M4A clip; the Mac preview does not transcribe uploaded recordings.

## 6. Stop and safely remove the EVM

1. In the phone app, tap **Stop phone relay**.
2. Finish any active recording and wait for its save/upload message.
3. Use Android’s USB notification or storage screen to eject the EVM, then unplug it.
4. To stop the Mac preview, focus its Terminal and press **Ctrl+C**.
5. When reconnecting the EVM to the Mac, eject it from Finder before moving it back to the phone.

Do not unplug the EVM while a recording or file write is in progress.

## Troubleshooting

### “Connection refused” on the Mac

- Confirm the phone says **Phone relay listening on port 8765**.
- Re-enter an exact address shown by the phone, including `http://` and `:8765`.
- Confirm both devices are on the same Wi‑Fi and the phone app remains open.
- A phone address can change when Wi‑Fi changes; restart the relay and use the newly displayed address.

### Pairing code is rejected

- Enter the code shown after tapping **Start phone relay**; starting it again creates a new code.
- Hyphens and spaces are optional. The code is case-insensitive.
- Confirm the address and code came from the same phone relay session.

### EVM folder is unavailable

- Reconnect the drive to the phone and select its folder again.
- If Android reports the old folder permission is unavailable, use **Select EVM folder** and grant access again.
- The Mac path `/Volumes/AAOS_LAB` is not an Android storage permission; the phone uses Android’s folder picker.

### What is and is not running

- The Mac browser preview is the current screen for the phone-to-IVI demo.
- The Android 35 AAOS image is stored on the EVM, but its emulator did not boot successfully from exFAT. The preview does not replace eventual AAOS emulator and vehicle-board validation.
- The phone relay and Mac preview use development-only HTTP on a trusted local network. Do not use this prototype on public Wi‑Fi or while driving.

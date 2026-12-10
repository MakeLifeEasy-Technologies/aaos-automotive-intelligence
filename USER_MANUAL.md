# AAOS Remote Lab — User Manual

This guide covers installing AAOS Remote from the AAOS_LAB USB drive and pairing it with the Mac IVI preview. The Mac page is a development preview, not an in-car production interface. Maps and Spotify appear inside the same page; the map uses browser location and OpenStreetMap-based routing, while Spotify content loads through supported embeds.

## 1. Install the refreshed phone app

The APK is stored on the EVM at `AAOS_LAB/Applications/apk/aaos-remote-lab-debug.apk`.

1. On the phone, stop the phone relay if it is running.
2. Open **Settings → Apps → AAOS Remote Lab → Uninstall** and remove the older app.
3. Safely eject **AAOS_LAB** from the Mac, then connect the USB-C drive to the phone.
4. On the phone, open **My Files → USB storage → AAOS_LAB → Applications → apk**.
5. Tap `aaos-remote-lab-debug.apk`, choose **Install**, and approve the prompt. If Android blocks it, open the prompt’s **Settings**, allow **My Files** to install unknown apps, return to the APK, and retry.
6. Open **AAOS Remote**. The app is the phone remote; it no longer asks you to choose an IVI role.

If Android says the app cannot be installed, check that the old app was uninstalled and that the APK finished copying to the EVM before ejecting it.

## 2. Optional: enable EVM recording storage

The EVM is only needed to export recorded audio and event snapshots. It is not needed for Wi-Fi pairing or text requests.

1. Open **AAOS Remote → Open Phone Remote**.
2. Tap **Select EVM folder**.
3. Choose the `AAOS_LAB` root if Android allows it, then tap **Use this folder → Allow**.
4. If Android does not allow the drive root, choose a writable folder on the EVM, such as `workspace/aaos-edge-lab`.
5. Confirm the app displays the selected folder. Recorded clips and event snapshots are written below that folder under `Storage/voice` and `Storage/logs/events`.

The first microphone request appears when you use **Speak request** or start recording. Allow microphone access for those features.

## 3. Start the phone relay

1. Connect the phone and Mac to the same private Wi‑Fi network. For a demo, turn on the phone hotspot and connect the Mac to it; the Mac can use the phone’s mobile data.
2. In the phone app’s **Remote control** screen, tap **Start phone relay**.
3. Tap **Show pairing QR**. Keep the relay screen open. The QR contains the phone’s current relay address and pairing code.
4. On the Mac IVI preview page, choose **Scan QR with Mac camera**, allow camera access, and point the Mac camera at the phone’s QR. If scanning is unavailable, tap **Copy details** on the phone and paste the line into the Mac page instead.

The latest app uses a 12-character code with unambiguous letters and digits. Older APKs do not have the copy button; install the current APK from the EVM to get it.

## 4. Open the IVI screen on the Mac

1. In Terminal, go to the project folder and start the screen:

   ```sh
   cd "/Users/raam./Public/Drop Box/projects/aaos-automotive-intelligence"
   source scripts/load-local-model-env.sh
   python3 scripts/ivi-screen.py
   ```

2. Open **http://127.0.0.1:8766** in Safari or Chrome.
3. Scan the QR shown on the phone, or paste the copied pairing info, then select **Connect phone**.
4. Wait for the screen to show **PHONE CONNECTED**.

Keep the Terminal process running while you use the preview. The pairing code is held in memory and is not saved by the Mac preview.

The preview clock uses 12-hour time. Select **Camera** in the top bar and allow camera access to take a snapshot; images are saved on the Mac under `camera/images/` in the project folder. Camera access works from `http://127.0.0.1:8766` in a supported browser.

## 5. Send a destination or route change

From the phone’s **Remote control** screen, tap **Start phone relay**, then tap **Copy pairing info** and paste that line into the IVI. Keep the phone app open and awake while using this development relay; locking the phone may pause it. Type a question, destination, or instruction into the multiline field and tap **Send to IVI**, or use **Speak a request** to transcribe speech. The request is sent through the phone relay to the Mac’s local llama.cpp model. Its response appears in the IVI preview and phone activity feed.

You can also use **Speak a request** to recognize and send words. In the phone’s **IVI controls** pad, use the directional buttons and **Select** to navigate the IVI app screen. **Home**, **Apps**, **Google Maps**, **Spotify**, and **Back** send matching controls to the connected IVI. In the Mac preview, Maps or Spotify fills the app panel in the same page. In Maps, **Show route here** draws a route in the preview, while **Open in Google Maps** hands the destination and current coordinates to Google Maps in another tab. Turn-by-turn availability depends on the device and Maps app; on desktop this may only show directions. Phone Home or Back closes the opened Google Maps tab and returns to the IVI preview. The map and route require location permission and internet access. To use Spotify in-page, paste a track, album, playlist, artist, show, or episode link into the Spotify panel and select **Load player**. Spotify’s full website is blocked inside an iframe. On Android IVI, Maps and Spotify behavior depends on installed apps and vehicle permissions.

The local model can answer a question, select Maps or Spotify, change supported route options, or suggest a destination. The destination flow waits for confirmation on the IVI before opening directions. From the phone remote:

- For text, enter `What can you do?`, `Open Spotify`, or `Navigate to Chennai` and tap **Send to IVI**.
- For speech, tap **Speak a request**, say `navigate to Chennai`, and wait for the recognized text to be sent.
- Route options include `avoid tolls`, `allow tolls`, `avoid highways`, `allow highways`, `avoid ferries`, and `allow ferries`.

The Mac screen speaks the prompt and asks you to confirm a destination. Select **Confirm & show route** to calculate and display the destination route in the in-page map. Route choices are shown on the preview screen. The public OpenStreetMap geocoding and routing services are suitable for this development preview only; production use at large scale needs dedicated service capacity and operational guarantees.

Voice input uses Android’s installed speech service; offline operation depends on the service and language data on the phone. **Speak a request** sends recognized text through the same local agent as typed prompts. The separate **Record audio → Stop & save** flow archives an M4A clip; it does not transcribe uploaded recordings. The model path is controlled by `AAOS_LAB_GGUF_PATH`; `scripts/load-local-model-env.sh` selects the default GGUF under `~/Downloads`.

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

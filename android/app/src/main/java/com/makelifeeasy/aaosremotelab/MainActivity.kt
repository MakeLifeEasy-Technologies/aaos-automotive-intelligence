package com.makelifeeasy.aaosremotelab

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.graphics.Color
import android.graphics.Bitmap
import android.content.res.ColorStateList
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter

class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var recordingFile: File? = null
    private var phoneRelayServer: PhoneRelayServer? = null
    private var selectedDriveUri: Uri? = null
    private var recordingRequested = false
    private var speechRequested = false
    private var speechReady = false
    private var pendingSpeech: String? = null
    private var polling = false
    private var lastEventId = 0
    private var logView: TextView? = null
    private var endpointField: EditText? = null
    private var tokenField: EditText? = null
    private var savedRelayAddress = "http://10.0.2.2:8765"
    private var savedPairingCode = ""
    private var stopRelayButton: Button? = null
    private var copyPairingButton: Button? = null
    private var qrPairingButton: Button? = null
    private var pairingInfoView: TextView? = null
    private var pairingInfo = ""
    private var commandField: EditText? = null
    private var destinationField: EditText? = null
    private var mapsAdapter: GoogleMapsAdapter? = null
    private var relayStatusView: TextView? = null
    private var startRelayButton: Button? = null
    private var sendRequestButton: Button? = null
    private var speakRequestButton: Button? = null
    private var requestControls: View? = null
    private var controlPanelContent: View? = null
    private var requestSending = false
    private val statusMessages = mutableListOf<String>()
    private val relayStatusTicker = object : Runnable {
        override fun run() {
            updateRelayUi()
            mainHandler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(11, 18, 29)
        window.navigationBarColor = Color.rgb(11, 18, 29)
        selectedDriveUri = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .getString(KEY_DRIVE_TREE_URI, null)?.let(Uri::parse)
        showPhoneRemoteScreen()
    }

    override fun onDestroy() {
        polling = false
        phoneRelayServer?.stop()
        phoneRelayServer = null
        speechRecognizer?.destroy()
        speechRecognizer = null
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        stopRecorder(deleteFile = true)
        mainHandler.removeCallbacks(relayStatusTicker)
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun showHome() {
        showPhoneRemoteScreen()
    }

    private fun showConnection(role: Role) {
        if (role == Role.REMOTE) {
            showPhoneRemoteScreen()
            return
        }
        polling = false
        val root = column()
        root.addView(body(if (role == Role.REMOTE) "STEP 1 OF 2  ·  PHONE SETUP" else "STEP 2 OF 2  ·  IVI RECEIVER").apply { setTextColor(Color.rgb(73, 202, 173)); textSize = 12f })
        root.addView(title(if (role == Role.REMOTE) "Phone remote" else "IVI display"))
        root.addView(body(if (role == Role.REMOTE) {
            "Keep this screen open while connected. Start the relay, copy the pairing line, then send a place or route change. The IVI will ask before opening directions."
        } else {
            "Paste the pairing line from the phone. Both devices must be on the same private Wi-Fi. Requests appear here and need confirmation before Maps opens."
        }))

        endpointField = null
        tokenField = null
        if (role == Role.IVI) {
            endpointField = editText("Phone relay address", savedRelayAddress)
            root.addView(endpointField)
            tokenField = editText("Phone pairing code", savedPairingCode)
            root.addView(tokenField)
        }

        if (role == Role.REMOTE) {
            root.addView(body("1  Start relay   →   2  Copy pairing info   →   3  Send request"))
            root.addView(button("Select EVM folder") { selectUsbFolder() })
            root.addView(body(selectedDriveDescription()))
            root.addView(button("1 · Start phone relay") { startPhoneRelay() })
            copyPairingButton = button("Copy pairing info") { copyPairingInfo() }.apply {
                isEnabled = pairingInfo.isNotBlank()
            }
            root.addView(copyPairingButton)
            stopRelayButton = button("Stop phone relay") { stopPhoneRelay() }.apply {
                isEnabled = phoneRelayServer != null
            }
            root.addView(stopRelayButton)
            commandField = editText("Type a place, e.g. Chennai, or ‘avoid tolls’", "")
            root.addView(commandField)
            root.addView(button("3 · Send destination or route change") { sendTextCommand() })
            root.addView(button("Speak a request") { requestSpeechPermissionAndStart() })
            root.addView(body("IVI CONTROLS  ·  Navigate the in-car screen"))
            root.addView(remoteControlPad())
            root.addView(button("HOME") { sendControlAction("home") })
            root.addView(button("APPS") { sendControlAction("apps") })
            root.addView(button("GOOGLE MAPS") { sendControlAction("maps") })
            root.addView(button("SPOTIFY") { sendControlAction("spotify") })
            root.addView(button("BACK") { sendControlAction("back") })
            root.addView(button("Record and archive audio") { requestRecordingPermissionAndStart() })
            root.addView(button("Stop recording and send") { finishRecordingAndUpload() })
        } else {
            mapsAdapter = GoogleMapsAdapter(this)
            root.addView(button("Ask where to go") { speak("Where would you like to go today?") })
            destinationField = editText("Confirm destination before navigating", "")
            root.addView(destinationField)
            root.addView(button("Start Google Maps navigation") { navigateToConfirmedDestination() })
            root.addView(button("Start receiving phone requests") { startPolling() })
            root.addView(button("Apps · Google Maps and Spotify") { showAppsScreen() })
            root.addView(button("List files from remote USB") { listRemoteFiles() })
        }
        root.addView(button("Back") { polling = false; showHome() })
        root.addView(body("Status appears below. Keep the phone and Mac on the same trusted local Wi-Fi network."))
        logView = TextView(this).apply {
            textSize = 15f
            setPadding(12, 12, 12, 12)
            text = "Not connected"
        }
        val scroll = ScrollView(this)
        scroll.addView(logView)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setScreen(root)
    }

    private fun showPhoneRemoteScreen() {
        polling = false
        val root = column().apply { setPadding(dp(18), dp(18), dp(18), dp(24)) }
        root.addView(body("AAOS REMOTE  ·  PHONE COMPANION").apply {
            setTextColor(Color.rgb(95, 218, 188)); textSize = 12f; letterSpacing = .14f
        })
        root.addView(title("Your IVI,\nwithin reach."))
        root.addView(body("Connect on the same Wi‑Fi, then ask the IVI to do something."))

        val pairing = panel("CONNECT TO YOUR IVI", "Start the preview on your Mac, then keep both devices on the same Wi‑Fi.")
        relayStatusView = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.rgb(190, 211, 219))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.rgb(14, 24, 37), Color.rgb(43, 61, 78), 12)
        }
        pairing.addView(relayStatusView)
        startRelayButton = button("Start phone relay") { startPhoneRelay() }
        pairing.addView(startRelayButton)
        pairingInfoView = TextView(this).apply {
            text = if (pairingInfo.isBlank()) "Pairing details appear here when the relay starts." else pairingInfo
            textSize = 13f
            setTextColor(Color.rgb(190, 211, 219))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(Color.rgb(14, 24, 37), Color.rgb(43, 61, 78), 12)
        }
        pairing.addView(pairingInfoView)
        copyPairingButton = compactButton("Copy pairing info") { copyPairingInfo() }.apply { isEnabled = pairingInfo.isNotBlank() }
        qrPairingButton = compactButton("Show QR") { showPairingQr() }.apply { isEnabled = pairingInfo.isNotBlank() }
        pairing.addView(buttonRow(copyPairingButton!!, qrPairingButton!!))
        stopRelayButton = compactButton("Stop relay") { stopPhoneRelay() }.apply { isEnabled = phoneRelayServer != null }
        pairing.addView(stopRelayButton)
        root.addView(pairing)

        val request = panel("ASK THE IVI", "Type a question or instruction, or speak it. The IVI confirms before opening directions.")
        commandField = editText("Type a question or instruction…", "").apply {
            setSingleLine(false)
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NONE
        }
        request.addView(commandField)
        sendRequestButton = button("Send request  →") { sendTextCommand() }
        speakRequestButton = compactButton("Speak a request", "🎙") { requestSpeechPermissionAndStart() }
        request.addView(buttonRow(sendRequestButton!!, speakRequestButton!!))
        request.addView(body("Try: “Navigate to Chennai”, “Open Spotify”, or “Avoid tolls”.").apply {
            textSize = 12f
            setPadding(dp(2), dp(8), dp(2), 0)
        })
        requestControls = request
        root.addView(request)

        val controls = panel("IVI CONTROLS", "Use the remote buttons to navigate the IVI screen or open an app.")
        val controlsToggle = compactButton("Show controls", "⌄") { }
        val controlsContent = column().apply {
            setPadding(0, dp(4), 0, 0)
            setBackgroundColor(Color.TRANSPARENT)
            addView(remoteControlPad())
            addView(actionGrid())
        }
        controlsContent.visibility = View.GONE
        controlsToggle.setOnClickListener {
            val expanded = controlsContent.visibility != View.VISIBLE
            controlsContent.visibility = if (expanded) View.VISIBLE else View.GONE
            controlsToggle.text = if (expanded) "Hide controls  ⌃" else "Show controls  ⌄"
        }
        controls.addView(controlsToggle)
        controls.addView(controlsContent)
        controlPanelContent = controlsContent
        root.addView(controls)

        val storage = panel("OPTIONAL STORAGE", "Choose an EVM folder only if you want to save voice recordings.")
        val storageToggle = compactButton("Show storage options", "▣") { }
        val storageContent = column().apply {
            setPadding(0, dp(4), 0, 0)
            setBackgroundColor(Color.TRANSPARENT)
            addView(compactButton("Choose EVM folder", "▣") { selectUsbFolder() })
            addView(body(selectedDriveDescription()))
        }
        storageContent.visibility = View.GONE
        val recordingRow = buttonRow(
            compactButton("Record audio", "●") { requestRecordingPermissionAndStart() },
            compactButton("Stop & save", "■") { finishRecordingAndUpload() },
        )
        storageContent.addView(recordingRow)
        storageToggle.setOnClickListener {
            val expanded = storageContent.visibility != View.VISIBLE
            storageContent.visibility = if (expanded) View.VISIBLE else View.GONE
            storageToggle.text = if (expanded) "Hide storage options" else "Show storage options  ▣"
        }
        storage.addView(storageToggle)
        storage.addView(storageContent)
        root.addView(storage)

        val activity = panel("RECENT ACTIVITY", "Replies from your IVI appear here.")
        logView = TextView(this).apply {
            text = statusMessages.take(8).joinToString("\n").ifBlank { "Start the relay, then connect this phone on the Mac preview." }
            textSize = 13f
            setTextColor(Color.rgb(178, 195, 205))
            setLineSpacing(dp(3).toFloat(), 1f)
            maxLines = 8
        }
        activity.addView(logView)
        root.addView(activity)
        setScreen(root)
        mainHandler.removeCallbacks(relayStatusTicker)
        mainHandler.post(relayStatusTicker)
        updateRelayUi()
    }

    private fun actionGrid(): LinearLayout {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        grid.addView(buttonRow(
            compactButton("HOME", "⌂") { sendControlAction("home") },
            compactButton("APPS", "▦") { sendControlAction("apps") },
        ))
        grid.addView(buttonRow(
            compactButton("MAPS", "⌖") { sendControlAction("maps") },
            compactButton("SPOTIFY", "♫") { sendControlAction("spotify") },
        ))
        grid.addView(compactButton("BACK") { sendControlAction("back") })
        return grid
    }

    private fun panel(heading: String, description: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(15), dp(16), dp(16))
        background = rounded(Color.rgb(17, 29, 44), Color.rgb(38, 56, 73), 20)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(13)
        }
        addView(body(heading).apply { setTextColor(Color.rgb(95, 218, 188)); textSize = 12f; setTypeface(null, android.graphics.Typeface.BOLD) })
        addView(body(description).apply { textSize = 14f })
    }

    private fun buttonRow(vararg buttons: Button): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        buttons.forEach { button ->
            (button.layoutParams as? LinearLayout.LayoutParams)?.apply { width = 0; weight = 1f }
            addView(button)
        }
    }

    private fun compactButton(label: String, icon: String? = null, action: () -> Unit): Button = Button(this).apply {
        text = if (icon.isNullOrBlank()) label else "$icon  $label"
        textSize = 14f
        isAllCaps = false
        setTextColor(Color.rgb(230, 241, 244))
        backgroundTintList = ColorStateList.valueOf(Color.rgb(35, 53, 69))
        minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(3), dp(4), dp(3), dp(4))
        }
        setOnClickListener { action() }
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun sendTextCommand() {
        val text = commandField?.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            appendStatus("Enter a request first.")
            return
        }
        val server = phoneRelayServer
        if (server == null || !server.isMacConnected) {
            appendStatus("Connect the Mac preview before sending a request.")
            return
        }
        if (requestSending) return
        requestSending = true
        updateRelayUi()
        appendStatus("Sending your request to the IVI…")
        executor.execute {
            try {
                val id = server.enqueueCommand(text)
                mainHandler.post {
                    commandField?.setText("")
                    requestSending = false
                    appendStatus("Request sent. Waiting for the IVI reply…")
                    updateRelayUi()
                }
            } catch (error: Exception) {
                mainHandler.post {
                    requestSending = false
                    appendStatus("Could not send the request: ${error.message ?: "storage error"}")
                    updateRelayUi()
                }
            }
        }
    }

    private fun sendControlAction(action: String) {
        val server = phoneRelayServer
        if (server == null || !server.isMacConnected) {
            appendStatus("Connect the Mac preview before sending IVI controls.")
            return
        }
        executor.execute {
            try {
                val id = server.enqueueControl(action)
                mainHandler.post { appendStatus("IVI control #$id sent: ${action.uppercase(Locale.ROOT)}") }
            } catch (error: Exception) {
                mainHandler.post { appendStatus("Could not send IVI control: ${error.message ?: "storage error"}") }
            }
        }
    }

    private fun remoteControlPad(): LinearLayout {
        val pad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        fun row(vararg cells: Pair<String, String?>) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            cells.forEach { (label, action) ->
                val key = Button(this).apply {
                    text = label
                    isAllCaps = false
                    textSize = 17f
                    setTextColor(Color.rgb(5, 26, 24))
                    backgroundTintList = ColorStateList.valueOf(Color.rgb(73, 202, 173))
                    minHeight = 56
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(5, 4, 5, 4) }
                    setOnClickListener { action?.let(::sendControlAction) }
                }
                line.addView(key)
            }
            pad.addView(line)
        }
        row("" to null, "▲ UP" to "up", "" to null)
        row("◀ LEFT" to "left", "SELECT" to "select", "RIGHT ▶" to "right")
        row("" to null, "▼ DOWN" to "down", "" to null)
        return pad
    }

    private fun selectUsbFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_USB_FOLDER)
        } catch (error: Exception) {
            appendStatus("Could not open Android's folder picker: ${error.message ?: "unknown error"}")
        }
    }

    @Deprecated("The prototype uses the platform document picker callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_USB_FOLDER || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val grantFlags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            contentResolver.takePersistableUriPermission(uri, grantFlags)
            selectedDriveUri = uri
            getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                .putString(KEY_DRIVE_TREE_URI, uri.toString())
                .apply()
            appendStatus("Selected USB folder: ${DocumentsContract.getTreeDocumentId(uri)}")
        } catch (error: Exception) {
            appendStatus("Could not keep access to that folder: ${error.message ?: "permission error"}")
        }
    }

    private fun selectedDriveDescription(): String = try {
        selectedDriveUri?.let { "Selected folder: ${DocumentsContract.getTreeDocumentId(it)}" }
            ?: "No USB folder selected. Connect the EVM drive to this phone, then choose its music/data folder."
    } catch (_: Exception) {
        "The previously selected USB folder is no longer available. Connect the drive and select it again."
    }

    private fun startPhoneRelay() {
        phoneRelayServer?.stop()
        val server = PhoneRelayServer(
            context = this,
            selectedTree = { selectedDriveUri },
            onStatus = { message -> mainHandler.post { appendStatus(message) } },
            onAgentReply = { reply -> mainHandler.post { appendStatus("IVI assistant: $reply") } },
        )
        phoneRelayServer = server
        stopRelayButton?.isEnabled = true
        server.start()
        val addresses = server.localIpv4Addresses()
        pairingInfo = addresses.firstOrNull()?.let { "http://$it:8765 | ${server.pairingToken}" }.orEmpty()
        copyPairingButton?.isEnabled = pairingInfo.isNotBlank()
        qrPairingButton?.isEnabled = pairingInfo.isNotBlank()
        pairingInfoView?.text = if (pairingInfo.isBlank()) "No local address found. Connect to a hotspot or Wi-Fi and start the relay again." else pairingInfo
        if (addresses.isEmpty()) {
            appendStatus("No local IPv4 address found. Connect the phone to the same private Wi-Fi as the IVI.")
        } else {
            appendStatus("Relay started. Copy the pairing info into the Mac preview, or scan its QR.")
        }
        updateRelayUi()
    }

    private fun copyPairingInfo() {
        if (pairingInfo.isBlank()) {
            appendStatus("Start the phone relay first to create pairing info.")
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AAOS IVI pairing info", pairingInfo))
        appendStatus("Pairing info copied. Paste it into the Mac IVI page.")
    }

    private fun showPairingQr() {
        if (pairingInfo.isBlank()) {
            appendStatus("Start the phone relay before showing its QR code.")
            return
        }
        try {
            val size = 720
            val matrix = MultiFormatWriter().encode(pairingInfo, BarcodeFormat.QR_CODE, size, size)
            val pixels = IntArray(size * size)
            for (y in 0 until size) for (x in 0 until size) {
                pixels[y * size + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
            val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
            val image = ImageView(this).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(Color.WHITE, Color.rgb(214, 224, 230), 16)
            }
            val content = column().apply {
                addView(image, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(280)))
                addView(body("On the Mac IVI preview, choose Scan QR and point the Mac camera at this code. Copy details remains available as a fallback.").apply {
                    textSize = 14f; setPadding(dp(4), dp(14), dp(4), dp(4))
                })
            }
            AlertDialog.Builder(this)
                .setTitle("Pair with your IVI")
                .setView(content)
                .setPositiveButton("Done", null)
                .setNeutralButton("Copy details") { _, _ -> copyPairingInfo() }
                .show()
        } catch (error: Exception) {
            appendStatus("Could not create pairing QR: ${error.message ?: "unknown error"}")
        }
    }

    private fun stopPhoneRelay() {
        phoneRelayServer?.stop()
        phoneRelayServer = null
        pairingInfo = ""
        copyPairingButton?.isEnabled = false
        qrPairingButton?.isEnabled = false
        pairingInfoView?.text = "Relay stopped. Start it again to create pairing info."
        stopRelayButton?.isEnabled = false
        appendStatus("Phone relay stopped.")
        updateRelayUi()
    }

    private fun listRemoteFiles() {
        runRequest("GET", "/api/files", null, null) { response ->
            try {
                val files = JSONObject(response).optJSONArray("files") ?: JSONArray()
                if (files.length() == 0) {
                    appendStatus("Remote USB folder is empty or has no direct child files.")
                    return@runRequest
                }
                for (index in 0 until files.length()) {
                    val file = files.getJSONObject(index)
                    val kind = if (file.optString("mime_type") == "vnd.android.document/directory") "folder" else "file"
                    appendStatus("$kind: ${file.optString("name")} (${file.optString("size", "size unknown")} bytes)")
                }
            } catch (error: Exception) {
                appendStatus("Could not read the USB file list: ${error.message}")
            }
        }
    }

    private fun requestRecordingPermissionAndStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            recordingRequested = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO_PERMISSION)
            return
        }
        beginRecording()
    }

    private fun requestSpeechPermissionAndStart() {
        if (phoneRelayServer?.isMacConnected != true) {
            appendStatus("Connect the Mac preview before speaking a request.")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            speechRequested = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_SPEECH_PERMISSION)
            return
        }
        startSpeechRecognition()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_AUDIO_PERMISSION && recordingRequested) {
            recordingRequested = false
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginRecording()
            else appendStatus("Microphone permission was not granted.")
        } else if (requestCode == REQUEST_SPEECH_PERMISSION && speechRequested) {
            speechRequested = false
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startSpeechRecognition()
            else appendStatus("Microphone permission was not granted.")
        }
    }

    private fun startSpeechRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            appendStatus("No speech recognition service is installed on this phone.")
            return
        }
        speechRecognizer?.destroy()
        val onDeviceAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        speechRecognizer = if (onDeviceAvailable) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        } else {
            SpeechRecognizer.createSpeechRecognizer(this)
        }
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                appendStatus(if (onDeviceAvailable) "On-device recognition is listening…" else "Speech service is listening; offline support depends on installed language data…")
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() { appendStatus("Processing speech…") }
            override fun onError(error: Int) { appendStatus("Speech recognition failed (code $error). You can type the request instead.") }
            override fun onResults(results: Bundle?) {
                val transcript = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                if (transcript.isNullOrEmpty()) {
                    appendStatus("No speech was recognized.")
                    return
                }
                commandField?.setText(transcript)
                appendStatus("Recognized: $transcript")
                sendTextCommand()
            }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a destination or route change")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (error: Exception) {
            appendStatus("Could not start speech recognition: ${error.message ?: "unknown error"}")
        }
    }

    private fun navigateToConfirmedDestination() {
        val destination = destinationField?.text?.toString()?.trim().orEmpty()
        if (destination.isBlank()) {
            appendStatus("Enter or speak a destination before starting navigation.")
            speak("Please tell me where you would like to go.")
            return
        }
        when (mapsAdapter?.navigateTo(destination)) {
            GoogleMapsAdapter.Result.LAUNCHED -> {
                appendStatus("Opened Google Maps for: $destination")
                speak("Opening Google Maps for $destination.")
            }
            GoogleMapsAdapter.Result.MAPS_UNAVAILABLE -> {
                appendStatus("Google Maps for Automotive is not available on this IVI image.")
                speak("Google Maps is not available on this screen.")
            }
            GoogleMapsAdapter.Result.INVALID_DESTINATION -> appendStatus("Destination is empty or too long.")
            else -> appendStatus("Google Maps could not be opened.")
        }
    }

    private fun handleRemoteRequest(text: String) {
        appendStatus("Remote request: $text")
        val destination = extractDestination(text)
        if (destination != null) {
            destinationField?.setText(destination)
            appendStatus("Please confirm the destination, then tap Start Google Maps navigation.")
            speak("I heard $destination. Please confirm before I start navigation.")
            return
        }

        val normalized = text.trim().lowercase(Locale.ROOT)
        val routeChange = when (normalized) {
            "avoid tolls", "avoid toll roads" -> GoogleMapsAdapter.RouteChange.AVOID_TOLLS
            "allow tolls", "allow toll roads" -> GoogleMapsAdapter.RouteChange.ALLOW_TOLLS
            "avoid highways", "avoid highway" -> GoogleMapsAdapter.RouteChange.AVOID_HIGHWAYS
            "allow highways", "allow highway" -> GoogleMapsAdapter.RouteChange.ALLOW_HIGHWAYS
            "avoid ferries", "avoid ferry" -> GoogleMapsAdapter.RouteChange.AVOID_FERRIES
            "allow ferries", "allow ferry" -> GoogleMapsAdapter.RouteChange.ALLOW_FERRIES
            "stop navigation", "end navigation" -> GoogleMapsAdapter.RouteChange.EXIT_NAVIGATION
            else -> null
        }
        if (routeChange != null) {
            when (mapsAdapter?.changeRoute(routeChange)) {
                GoogleMapsAdapter.Result.LAUNCHED -> {
                    appendStatus(routeChange.spokenConfirmation)
                    speak(routeChange.spokenConfirmation)
                }
                GoogleMapsAdapter.Result.MAPS_UNAVAILABLE -> {
                    appendStatus("Google Maps is not available for this route change.")
                    speak("Google Maps is not available right now.")
                }
                else -> appendStatus("Could not apply that route change.")
            }
        } else {
            appendStatus("This request is not supported yet. Try a destination or a route option.")
            speak("I can help with a destination or route options such as avoiding tolls.")
        }
    }

    private fun extractDestination(text: String): String? {
        val cleaned = text.trim()
        val match = Regex("^(?:navigate to|take me to|please take me to|go to|directions to|directions for|find|I want to go to)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(cleaned)
        val destination = match?.groupValues?.getOrNull(1)?.trim() ?: cleaned.takeIf {
            !it.lowercase(Locale.ROOT).matches(Regex("^(avoid|allow|stop|end|cancel|help|where|what)\\b.*"))
        }
        return destination?.takeIf { it.isNotEmpty() && it.length <= 200 }
    }

    private fun speak(text: String) {
        pendingSpeech = text
        if (textToSpeech == null) {
            textToSpeech = TextToSpeech(this) { status ->
                speechReady = status == TextToSpeech.SUCCESS
                if (speechReady) textToSpeech?.setLanguage(Locale.getDefault())
                val pending = pendingSpeech
                pendingSpeech = null
                if (speechReady && pending != null) {
                    textToSpeech?.speak(pending, TextToSpeech.QUEUE_FLUSH, null, "assistant-prompt")
                } else if (!speechReady) {
                    appendStatus("Text-to-speech is unavailable on this Android image.")
                }
            }
        } else if (speechReady) {
            textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "assistant-prompt")
        }
    }

    private fun beginRecording() {
        try {
            val output = File(cacheDir, "remote-${System.currentTimeMillis()}.m4a")
            val activeRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
            activeRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            activeRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            activeRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            activeRecorder.setAudioSamplingRate(44_100)
            activeRecorder.setAudioEncodingBitRate(96_000)
            activeRecorder.setOutputFile(output.absolutePath)
            activeRecorder.prepare()
            activeRecorder.start()
            recordingFile = output
            recorder = activeRecorder
            appendStatus("Recording is active. Tap Stop and send when finished.")
        } catch (error: Exception) {
            stopRecorder(deleteFile = true)
            appendStatus("Could not start recording: ${error.message ?: "unknown error"}")
        }
    }

    private fun finishRecordingAndUpload() {
        val file = recordingFile
        if (recorder == null || file == null) {
            appendStatus("No recording is active.")
            return
        }
        try {
            recorder?.stop()
            recorder?.release()
            recorder = null
            recordingFile = null
            if (!file.exists() || file.length() == 0L) {
                file.delete()
                appendStatus("Recording was empty; nothing was sent.")
                return
            }
            val server = phoneRelayServer
            if (server == null) {
                appendStatus("Start the phone relay before recording a clip for the IVI.")
                return
            }
            appendStatus("Saving voice clip (${file.length()} bytes)…")
            executor.execute {
                try {
                    val stored = server.archiveVoice(file.readBytes())
                    file.delete()
                    mainHandler.post { appendStatus("Voice clip archived: $stored. Use Speak a request to send recognized words to the IVI.") }
                } catch (error: Exception) {
                    mainHandler.post { appendStatus("Voice archive failed: ${error.message ?: "storage error"}") }
                }
            }
        } catch (error: Exception) {
            stopRecorder(deleteFile = true)
            appendStatus("Recording could not be finalized: ${error.message ?: "unknown error"}")
        }
    }

    private fun stopRecorder(deleteFile: Boolean) {
        try { recorder?.stop() } catch (_: Exception) { }
        try { recorder?.release() } catch (_: Exception) { }
        recorder = null
        recordingFile?.let { if (deleteFile) it.delete() }
        recordingFile = null
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        appendStatus("Listening for remote requests…")
        pollOnce()
    }

    private fun pollOnce() {
        if (!polling) return
        val encoded = URLEncoder.encode(lastEventId.toString(), "UTF-8")
        val config = try {
            relayConfig()
        } catch (error: Exception) {
            appendStatus("Relay settings error: ${error.message}")
            polling = false
            return
        }
        executor.execute {
            try {
                val response = JSONObject(request(config, "GET", "/api/events?after_id=$encoded", null, null))
                val events: JSONArray = response.optJSONArray("events") ?: JSONArray()
                val received = ArrayList<Pair<String, String>>()
                for (index in 0 until events.length()) {
                    val event = events.getJSONObject(index)
                    lastEventId = maxOf(lastEventId, event.optInt("id", lastEventId))
                    val kind = event.optString("kind", "event")
                    val content = if (kind == "voice") "Voice recording received: ${event.optString("file_name")}" else event.optString("content")
                    received.add(kind to content)
                }
                if (received.isNotEmpty()) mainHandler.post {
                    received.forEach { (kind, content) ->
                        when (kind) {
                            "text" -> handleRemoteRequest(content)
                            "control" -> handlePhoneControl(content)
                            else -> appendStatus("$kind: $content")
                        }
                    }
                }
            } catch (error: Exception) {
                mainHandler.post { appendStatus("Relay check failed: ${error.message}") }
            } finally {
                mainHandler.postDelayed({ pollOnce() }, POLL_INTERVAL_MS)
            }
        }
    }

    private fun handlePhoneControl(action: String) {
        when (action) {
            "up", "down", "left", "right" -> {
                val direction = when (action) {
                    "up" -> android.view.View.FOCUS_UP
                    "down" -> android.view.View.FOCUS_DOWN
                    "left" -> android.view.View.FOCUS_LEFT
                    else -> android.view.View.FOCUS_RIGHT
                }
                val current = currentFocus ?: window.decorView
                current.focusSearch(direction)?.requestFocus()
                appendStatus("IVI focus moved $action.")
            }
            "select" -> if (currentFocus?.performClick() == true) appendStatus("IVI selection activated.") else appendStatus("Select an item on the IVI first.")
            "home" -> try {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            } catch (_: Exception) { showHome() }
            "apps" -> showAppsScreen()
            "maps" -> launchVehicleApp("com.google.android.apps.maps", "Google Maps")
            "spotify" -> launchVehicleApp("com.spotify.music", "Spotify")
            "back" -> if (polling) showConnection(Role.IVI) else showHome()
            else -> appendStatus("Unsupported IVI control: $action")
        }
    }

    private fun showAppsScreen() {
        val root = column()
        root.addView(body("IVI APP LAUNCHER").apply { setTextColor(Color.rgb(73, 202, 173)); textSize = 12f })
        root.addView(title("Apps"))
        root.addView(body("Only apps available and approved for this vehicle can be opened while driving."))
        root.addView(button("Google Maps") { launchVehicleApp("com.google.android.apps.maps", "Google Maps") })
        root.addView(button("Spotify") { launchVehicleApp("com.spotify.music", "Spotify") })
        root.addView(button("Back to IVI") { showConnection(Role.IVI) })
        setScreen(root)
    }

    private fun launchVehicleApp(packageName: String, displayName: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            appendStatus("$displayName is not installed or not available on this IVI.")
            return
        }
        try { startActivity(launchIntent) }
        catch (error: Exception) { appendStatus("Could not open $displayName: ${error.message ?: "vehicle policy blocked launch"}") }
    }

    private fun runRequest(method: String, path: String, payload: ByteArray?, contentType: String?, onSuccess: (String) -> Unit) {
        val config = try {
            relayConfig()
        } catch (error: Exception) {
            appendStatus("Relay settings error: ${error.message}")
            return
        }
        executor.execute {
            try {
                val response = request(config, method, path, payload, contentType)
                mainHandler.post { onSuccess(response) }
            } catch (error: Exception) {
                mainHandler.post { appendStatus("Relay request failed: ${error.message}") }
            }
        }
    }

    private fun relayConfig(): RelayConfig {
        val base = endpointField?.text?.toString()?.trim()?.trimEnd('/')
            ?: throw IllegalStateException("relay address is missing")
        val token = tokenField?.text?.toString()?.trim().orEmpty()
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            throw IllegalStateException("relay address must start with http:// or https://")
        }
        if (token.isBlank()) throw IllegalStateException("pairing token is missing")
        savedRelayAddress = base
        savedPairingCode = token
        return RelayConfig(base, token)
    }

    private fun request(config: RelayConfig, method: String, path: String, payload: ByteArray?, contentType: String?): String {
        val connection = (URL(config.baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 4000
            readTimeout = 5000
            setRequestProperty("X-Lab-Token", config.token)
            if (payload != null) {
                doOutput = true
                setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                setFixedLengthStreamingMode(payload.size)
            }
        }
        try {
            if (payload != null) connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw IllegalStateException("HTTP $status: $body")
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun updateRelayUi() {
        val server = phoneRelayServer
        val relayRunning = server?.isRelayRunning == true
        val connected = server?.isMacConnected == true
        relayStatusView?.apply {
            text = when {
                !relayRunning -> "●  Relay stopped · Start to pair this phone"
                connected -> "●  Mac preview connected · Ready"
                else -> "●  Relay running · Waiting for Mac preview"
            }
            setTextColor(if (connected) Color.rgb(121, 226, 185) else Color.rgb(190, 211, 219))
        }
        startRelayButton?.text = if (relayRunning) "Restart phone relay" else "Start phone relay"
        stopRelayButton?.isEnabled = relayRunning
        copyPairingButton?.isEnabled = relayRunning && pairingInfo.isNotBlank()
        qrPairingButton?.isEnabled = relayRunning && pairingInfo.isNotBlank()
        setEnabledRecursively(requestControls, connected && !requestSending)
        setEnabledRecursively(controlPanelContent, connected)
    }

    private fun setEnabledRecursively(view: View?, enabled: Boolean) {
        if (view == null) return
        view.isEnabled = enabled
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) setEnabledRecursively(view.getChildAt(index), enabled)
        }
    }

    private fun appendStatus(message: String) {
        statusMessages.remove(message)
        statusMessages.add(0, message)
        while (statusMessages.size > 8) statusMessages.removeAt(statusMessages.lastIndex)
        logView?.text = statusMessages.joinToString("\n")
    }

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(24))
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        setBackgroundColor(Color.rgb(11, 18, 29))
    }

    private fun setScreen(content: LinearLayout) {
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.rgb(11, 18, 29))
            addView(content)
        })
    }

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 27f
        setTextColor(Color.rgb(240, 247, 249))
        setTypeface(null, android.graphics.Typeface.BOLD)
        setPadding(0, 8, 0, 18)
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTextColor(Color.rgb(174, 191, 202))
        setLineSpacing(4f, 1f)
        setPadding(0, 0, 0, 14)
    }

    private fun editText(hintText: String, initial: String) = EditText(this).apply {
        hint = hintText
        setText(initial)
        textSize = 16f
        setTextColor(Color.WHITE)
        setHintTextColor(Color.rgb(126, 145, 157))
        setSingleLine(true)
        setBackgroundTintList(ColorStateList.valueOf(Color.rgb(59, 81, 95)))
        setPadding(12, 10, 12, 10)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 8
        }
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 16f
        isAllCaps = false
        setTextColor(Color.rgb(5, 26, 24))
        backgroundTintList = ColorStateList.valueOf(Color.rgb(73, 202, 173))
        minHeight = 54
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 5
        }
    }

    private enum class Role { REMOTE, IVI }

    private data class RelayConfig(val baseUrl: String, val token: String)

    companion object {
        private const val REQUEST_AUDIO_PERMISSION = 1001
        private const val REQUEST_USB_FOLDER = 1002
        private const val REQUEST_SPEECH_PERMISSION = 1003
        private const val POLL_INTERVAL_MS = 1200L
        private const val PREFERENCES = "remote_lab"
        private const val KEY_DRIVE_TREE_URI = "drive_tree_uri"
    }
}

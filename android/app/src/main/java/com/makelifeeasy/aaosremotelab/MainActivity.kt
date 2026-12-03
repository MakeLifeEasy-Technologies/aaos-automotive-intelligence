package com.makelifeeasy.aaosremotelab

import android.Manifest
import android.app.Activity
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
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
    private var stopRelayButton: Button? = null
    private var copyPairingButton: Button? = null
    private var pairingInfo = ""
    private var commandField: EditText? = null
    private var destinationField: EditText? = null
    private var mapsAdapter: GoogleMapsAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedDriveUri = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .getString(KEY_DRIVE_TREE_URI, null)?.let(Uri::parse)
        showHome()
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
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun showHome() {
        val root = column()
        root.addView(title("AAOS Remote Lab"))
        root.addView(body("Choose the role for this device. Install this same prototype on your Samsung phone and the AAOS emulator."))
        root.addView(button("Remote control") { showConnection(role = Role.REMOTE) })
        root.addView(button("IVI display") { showConnection(role = Role.IVI) })
        setContentView(root)
    }

    private fun showConnection(role: Role) {
        polling = false
        val root = column()
        root.addView(title(if (role == Role.REMOTE) "Phone remote" else "IVI display"))
        root.addView(body(if (role == Role.REMOTE) {
            "Use typed requests or speech recognition. Start the phone relay to connect the IVI directly over local Wi-Fi."
        } else {
            "The IVI receives requests, speaks prompts, and can hand a confirmed destination to Google Maps. This prototype does not control vehicle systems."
        }))

        endpointField = editText("Relay address", if (role == Role.IVI) "http://10.0.2.2:8765" else "http://192.168.1.10:8765")
        root.addView(endpointField)
        tokenField = editText("Pairing code (4-4-4)", "")
        root.addView(tokenField)

        if (role == Role.REMOTE) {
            root.addView(button("Select EVM folder") { selectUsbFolder() })
            root.addView(body(selectedDriveDescription()))
            root.addView(button("Start phone relay") { startPhoneRelay() })
            copyPairingButton = button("Copy pairing info") { copyPairingInfo() }.apply {
                isEnabled = pairingInfo.isNotBlank()
            }
            root.addView(copyPairingButton)
            stopRelayButton = button("Stop phone relay") { stopPhoneRelay() }.apply {
                isEnabled = phoneRelayServer != null
            }
            root.addView(stopRelayButton)
            commandField = editText("Example: Where would you like to go?", "")
            root.addView(commandField)
            root.addView(button("Send request") { sendTextCommand() })
            root.addView(button("Start voice recording") { requestRecordingPermissionAndStart() })
            root.addView(button("Stop and send recording") { finishRecordingAndUpload() })
            root.addView(button("Speak request") { requestSpeechPermissionAndStart() })
        } else {
            mapsAdapter = GoogleMapsAdapter(this)
            root.addView(button("Ask where to go") { speak("Where would you like to go today?") })
            destinationField = editText("Confirm destination before navigating", "")
            root.addView(destinationField)
            root.addView(button("Start Google Maps navigation") { navigateToConfirmedDestination() })
            root.addView(button("Start receiving requests") { startPolling() })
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
        setContentView(root)
    }

    private fun sendTextCommand() {
        val text = commandField?.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            appendStatus("Enter a request first.")
            return
        }
        val payload = JSONObject().put("text", text).toString().toByteArray(Charsets.UTF_8)
        runRequest("POST", "/api/commands", payload, "application/json") { response ->
            appendStatus("Request sent: $response")
        }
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
        )
        phoneRelayServer = server
        stopRelayButton?.isEnabled = true
        endpointField?.setText("http://127.0.0.1:8765")
        tokenField?.setText(server.pairingToken)
        server.start()
        val addresses = server.localIpv4Addresses()
        pairingInfo = addresses.firstOrNull()?.let { "http://$it:8765 | ${server.pairingToken}" }.orEmpty()
        copyPairingButton?.isEnabled = pairingInfo.isNotBlank()
        appendStatus("Pairing code: ${server.pairingToken}.")
        if (addresses.isEmpty()) {
            appendStatus("No local IPv4 address found. Connect the phone to the same private Wi-Fi as the IVI.")
        } else {
            appendStatus("IVI relay address options: ${addresses.joinToString { "http://$it:8765" }}")
            appendStatus("Tap Copy pairing info, then paste the copied line into the Mac IVI page.")
        }
        appendStatus("Keep this app open. IVI requests still require confirmation in this prototype.")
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

    private fun stopPhoneRelay() {
        phoneRelayServer?.stop()
        phoneRelayServer = null
        pairingInfo = ""
        copyPairingButton?.isEnabled = false
        stopRelayButton?.isEnabled = false
        appendStatus("Phone relay stopped.")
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
        val match = Regex("^(?:navigate to|take me to|go to|directions to)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(text.trim()) ?: return null
        return match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 }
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
            appendStatus("Sending voice clip (${file.length()} bytes)…")
            val config = relayConfig()
            executor.execute {
                try {
                    val response = request(config, "POST", "/api/voice", file.readBytes(), "audio/mp4")
                    file.delete()
                    mainHandler.post { appendStatus("Voice clip sent. Transcription is not connected yet. $response") }
                } catch (error: Exception) {
                    mainHandler.post { appendStatus("Voice upload failed: ${error.message}") }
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
                        if (kind == "text") handleRemoteRequest(content) else appendStatus("$kind: $content")
                    }
                }
            } catch (error: Exception) {
                mainHandler.post { appendStatus("Relay check failed: ${error.message}") }
            } finally {
                mainHandler.postDelayed({ pollOnce() }, POLL_INTERVAL_MS)
            }
        }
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

    private fun appendStatus(message: String) {
        val current = logView?.text?.toString().orEmpty()
        logView?.text = (if (current == "Not connected") "" else "$current\n") + message
    }

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(22, 20, 22, 20)
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 27f
        setPadding(0, 8, 0, 18)
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        textSize = 16f
        setPadding(0, 0, 0, 14)
    }

    private fun editText(hintText: String, initial: String) = EditText(this).apply {
        hint = hintText
        setText(initial)
        textSize = 16f
        setSingleLine(true)
        setPadding(12, 10, 12, 10)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 8
        }
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 16f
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

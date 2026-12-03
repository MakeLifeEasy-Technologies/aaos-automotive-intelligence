package com.makelifeeasy.aaosremotelab

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordingRequested = false
    private var polling = false
    private var lastEventId = 0
    private var logView: TextView? = null
    private var endpointField: EditText? = null
    private var tokenField: EditText? = null
    private var commandField: EditText? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showHome()
    }

    override fun onDestroy() {
        polling = false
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
            "Enter the Mac relay address and pairing token. The remote sends typed requests or a push-to-talk recording."
        } else {
            "The IVI display receives requests from the paired remote. This prototype displays them; it does not start navigation or control the vehicle."
        }))

        endpointField = editText("Relay address", if (role == Role.IVI) "http://10.0.2.2:8765" else "http://192.168.1.10:8765")
        root.addView(endpointField)
        tokenField = editText("Pairing token", "")
        root.addView(tokenField)

        if (role == Role.REMOTE) {
            commandField = editText("Example: Where would you like to go?", "")
            root.addView(commandField)
            root.addView(button("Send request") { sendTextCommand() })
            root.addView(button("Start voice recording") { requestRecordingPermissionAndStart() })
            root.addView(button("Stop and send recording") { finishRecordingAndUpload() })
        } else {
            root.addView(button("Start receiving requests") { startPolling() })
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

    private fun requestRecordingPermissionAndStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            recordingRequested = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO_PERMISSION)
            return
        }
        beginRecording()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_AUDIO_PERMISSION && recordingRequested) {
            recordingRequested = false
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginRecording()
            else appendStatus("Microphone permission was not granted.")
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
                val messages = ArrayList<String>()
                for (index in 0 until events.length()) {
                    val event = events.getJSONObject(index)
                    lastEventId = maxOf(lastEventId, event.optInt("id", lastEventId))
                    val kind = event.optString("kind", "event")
                    val content = if (kind == "voice") "Voice recording received: ${event.optString("file_name")}" else event.optString("content")
                    messages.add("$kind: $content")
                }
                if (messages.isNotEmpty()) mainHandler.post { messages.forEach(::appendStatus) }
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
        singleLine = true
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
        private const val POLL_INTERVAL_MS = 1200L
    }
}

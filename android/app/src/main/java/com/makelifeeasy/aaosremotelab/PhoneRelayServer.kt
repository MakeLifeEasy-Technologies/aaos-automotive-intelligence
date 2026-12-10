package com.makelifeeasy.aaosremotelab

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Development-only phone-hosted relay. Keep the remote app in the foreground while testing. */
class PhoneRelayServer(
    context: Context,
    private val selectedTree: () -> Uri?,
    private val onStatus: (String) -> Unit,
    private val onAgentReply: (String) -> Unit,
    private val port: Int = 8765,
) {
    private val appContext = context.applicationContext
    private val database = RelayDatabase(appContext)
    private val voiceDirectory = File(appContext.filesDir, "relay/voice").apply { mkdirs() }
    private val token = newToken()
    private val clients: ExecutorService = Executors.newCachedThreadPool()
    @Volatile private var running = false
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var lastIviPollAt = 0L

    val pairingToken: String get() = token
    val isRelayRunning: Boolean get() = running
    val isMacConnected: Boolean get() = isRelayRunning && System.currentTimeMillis() - lastIviPollAt < IVI_POLL_TIMEOUT_MS

    fun enqueueCommand(text: String): Long {
        val id = database.insert("text", text, "")
        try { persistEventToUsb(id, "text", text, "") }
        catch (error: Exception) { onStatus("Request queued for the IVI, but EVM export failed: ${error.message ?: "storage error"}") }
        return id
    }

    fun enqueueControl(action: String): Long {
        require(action in setOf("up", "down", "left", "right", "select", "back", "home", "apps", "maps", "spotify"))
        val id = database.insert("control", action, "")
        try { persistEventToUsb(id, "control", action, "") }
        catch (error: Exception) { onStatus("Control sent to the IVI, but EVM export failed: ${error.message ?: "storage error"}") }
        return id
    }

    fun archiveVoice(bytes: ByteArray): String {
        require(bytes.isNotEmpty() && bytes.size <= MAX_AUDIO_BYTES)
        val fileName = "voice-${System.currentTimeMillis()}-${SecureRandom().nextInt(100000)}.m4a"
        val storedFileName = selectedTree()?.let { tree ->
            writeUsbFile(tree, "Storage/voice", fileName, "audio/mp4", bytes)
            "Storage/voice/$fileName"
        } ?: run {
            File(voiceDirectory, fileName).writeBytes(bytes)
            fileName
        }
        val id = database.insert("voice", "", storedFileName)
        try { persistEventToUsb(id, "voice", "", storedFileName) }
        catch (error: Exception) { onStatus("Voice clip saved, but EVM event export failed: ${error.message ?: "storage error"}") }
        return storedFileName
    }

    fun start() {
        if (running) return
        running = true
        thread(name = "phone-relay-accept", isDaemon = true) {
            try {
                val listener = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
                }
                socket = listener
                onStatus("Phone relay listening on port $port. Keep this app open while testing.")
                while (running) {
                    val client = listener.accept()
                    clients.execute { client.use { handleClient(it.getInputStream(), it.getOutputStream()) } }
                }
            } catch (error: Exception) {
                if (running) onStatus("Phone relay stopped: ${error.message ?: "network error"}")
            } finally {
                running = false
                socket = null
            }
        }
    }

    fun stop() {
        running = false
        lastIviPollAt = 0L
        try { socket?.close() } catch (_: Exception) { }
        clients.shutdownNow()
    }

    fun localIpv4Addresses(): List<String> {
        val addresses = LinkedHashSet<String>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
        val networks = mutableListOf<NetworkInterface>()
        while (interfaces.hasMoreElements()) {
            val network = interfaces.nextElement()
            if (network.isUp && !network.isLoopback) networks.add(network)
        }
        // Prefer Wi-Fi addresses so pairing info points at the interface the IVI can reach.
        for (network in networks.sortedBy { if (it.name.lowercase(Locale.ROOT).startsWith("wlan")) 0 else 1 }) {
            val candidates = network.inetAddresses
            while (candidates.hasMoreElements()) {
                val address = candidates.nextElement()
                if (address is Inet4Address && !address.isLoopbackAddress && !address.isLinkLocalAddress) {
                    addresses.add(address.hostAddress ?: continue)
                }
            }
        }
        return addresses.toList()
    }

    private fun handleClient(rawInput: InputStream, output: java.io.OutputStream) {
        val input = BufferedInputStream(rawInput)
        val requestLine = readLine(input, 4096) ?: return
        val parts = requestLine.split(' ', limit = 3)
        if (parts.size < 2) {
            respondJson(output, 400, JSONObject().put("error", "bad request"))
            return
        }
        val method = parts[0]
        val target = parts[1]
        val headerBytes = readHeaders(input)
        if (headerBytes == null) {
            respondJson(output, 400, JSONObject().put("error", "invalid headers"))
            return
        }
        val headers = parseHeaders(headerBytes)
        val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L
        val rawPath = target.substringBefore('?')

        if (method == "GET" && rawPath == "/health") {
            respondJson(output, 200, JSONObject().put("status", "ready").put("service", "phone-relay"))
            return
        }
        if (!authorized(headers)) {
            respondJson(output, 401, JSONObject().put("error", "pairing token is missing or incorrect"))
            return
        }

        when {
            method == "POST" && rawPath == "/api/commands" -> handleCommand(input, output, contentLength)
            method == "POST" && rawPath == "/api/agent/replies" -> handleAgentReply(input, output, contentLength)
            method == "POST" && rawPath == "/api/voice" -> handleVoice(input, output, contentLength, headers["content-type"].orEmpty())
            method == "GET" && rawPath.startsWith("/api/events") -> handleEvents(output, target)
            method == "GET" && rawPath == "/api/files" -> handleFileList(output)
            method == "GET" && rawPath.startsWith("/api/files/") -> handleFileDownload(output, rawPath.removePrefix("/api/files/"))
            method == "GET" && rawPath.startsWith("/api/voice/") -> handleVoiceDownload(output, rawPath.removePrefix("/api/voice/"))
            else -> respondJson(output, 404, JSONObject().put("error", "not found"))
        }
    }

    private fun handleAgentReply(input: InputStream, output: java.io.OutputStream, length: Long) {
        if (length !in 1..MAX_JSON_BYTES.toLong()) {
            respondJson(output, 413, JSONObject().put("error", "invalid reply size"))
            return
        }
        val bytes = readExact(input, length.toInt()) ?: run {
            respondJson(output, 400, JSONObject().put("error", "incomplete body")); return
        }
        val payload = try { JSONObject(String(bytes, StandardCharsets.UTF_8)) }
        catch (_: Exception) { respondJson(output, 400, JSONObject().put("error", "body must be JSON")); return }
        val requestId = payload.optLong("request_id", 0L)
        val reply = payload.optString("reply").trim()
        if (requestId < 1 || reply.isBlank() || reply.length > 400) {
            respondJson(output, 400, JSONObject().put("error", "invalid request id or reply")); return
        }
        database.insert("assistant", reply, "")
        onAgentReply(reply)
        respondJson(output, 201, JSONObject().put("accepted", true).put("request_id", requestId))
    }

    private fun handleCommand(input: InputStream, output: java.io.OutputStream, length: Long) {
        if (length !in 1..MAX_JSON_BYTES.toLong()) {
            respondJson(output, 413, JSONObject().put("error", "invalid command size"))
            return
        }
        val payload = readExact(input, length.toInt()) ?: run {
            respondJson(output, 400, JSONObject().put("error", "incomplete body"))
            return
        }
        val command = try { JSONObject(String(payload, StandardCharsets.UTF_8)) }
        catch (_: Exception) {
            respondJson(output, 400, JSONObject().put("error", "body must be JSON"))
            return
        }
        val kind = command.optString("kind", "text").trim()
        val text = if (kind == "control") command.optString("action").trim() else command.optString("text").trim()
        val allowedControls = setOf("up", "down", "left", "right", "select", "back", "home", "apps", "maps", "spotify")
        if (kind !in setOf("text", "control") || text.isBlank() || text.length > 2000 || (kind == "control" && text !in allowedControls)) {
            respondJson(output, 400, JSONObject().put("error", "text must contain 1 to 2000 characters"))
            return
        }
        val id = database.insert(kind, text, "")
        try { persistEventToUsb(id, kind, text, "") }
        catch (error: Exception) { onStatus("Event is queued on the phone, but EVM export failed: ${error.message ?: "storage error"}") }
        respondJson(output, 201, JSONObject().put("accepted", true).put("event_id", id))
    }

    private fun handleVoice(input: InputStream, output: java.io.OutputStream, length: Long, contentType: String) {
        if (!contentType.lowercase().startsWith("audio/mp4") && !contentType.lowercase().startsWith("audio/m4a")) {
            respondJson(output, 415, JSONObject().put("error", "expected MP4/M4A audio"))
            return
        }
        if (length !in 1..MAX_AUDIO_BYTES.toLong()) {
            respondJson(output, 413, JSONObject().put("error", "audio must be 1 byte to 15 MiB"))
            return
        }
        val fileName = "voice-${System.currentTimeMillis()}-${SecureRandom().nextInt(100000)}.m4a"
        val bytes = readExact(input, length.toInt())
        if (bytes == null) {
            respondJson(output, 400, JSONObject().put("error", "incomplete audio upload"))
            return
        }
        val storedFileName = try {
            val tree = selectedTree()
            if (tree != null) {
                writeUsbFile(tree, "Storage/voice", fileName, "audio/mp4", bytes)
                "Storage/voice/$fileName"
            } else {
                File(voiceDirectory, fileName).writeBytes(bytes)
                fileName
            }
        } catch (error: Exception) {
            respondJson(output, 507, JSONObject().put("error", "could not store audio on selected EVM: ${error.message ?: "storage error"}"))
            return
        }
        val id = database.insert("voice", "", storedFileName)
        try { persistEventToUsb(id, "voice", "", storedFileName) }
        catch (error: Exception) { onStatus("Voice clip is saved, but its event log export failed: ${error.message ?: "storage error"}") }
        respondJson(output, 201, JSONObject().put("accepted", true).put("event_id", id).put("file_name", storedFileName))
    }

    private fun handleEvents(output: java.io.OutputStream, target: String) {
        lastIviPollAt = System.currentTimeMillis()
        val afterId = target.substringAfter("after_id=", "0").substringBefore('&').toLongOrNull()
        if (afterId == null || afterId < 0) {
            respondJson(output, 400, JSONObject().put("error", "after_id must be a non-negative integer"))
            return
        }
        val rows = database.eventsAfter(afterId)
        val events = JSONArray()
        rows.forEach { event ->
            events.put(JSONObject()
                .put("id", event.id)
                .put("created_at", event.createdAt)
                .put("kind", event.kind)
                .put("content", event.content)
                .put("file_name", event.fileName))
        }
        respondJson(output, 200, JSONObject().put("events", events))
    }

    private fun handleFileList(output: java.io.OutputStream) {
        val tree = selectedTree()
        if (tree == null) {
            respondJson(output, 409, JSONObject().put("error", "select the EVM folder on the phone first"))
            return
        }
        try {
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
            val rows = JSONArray()
            appContext.contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE),
                null, null, null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    rows.put(JSONObject()
                        .put("id", id)
                        .put("name", cursor.getString(1) ?: "")
                        .put("mime_type", cursor.getString(2) ?: "application/octet-stream")
                        .put("size", if (cursor.isNull(3)) JSONObject.NULL else cursor.getLong(3)))
                }
            }
            respondJson(output, 200, JSONObject().put("files", rows))
        } catch (error: Exception) {
            respondJson(output, 403, JSONObject().put("error", "USB folder is unavailable: ${error.message ?: "permission error"}"))
        }
    }

    /** Store a copy of each event on removable storage when a USB tree has been selected. */
    private fun persistEventToUsb(id: Long, kind: String, content: String, fileName: String) {
        val tree = selectedTree() ?: return
        val event = JSONObject()
            .put("id", id)
            .put("kind", kind)
            .put("content", content)
            .put("file_name", fileName)
            .put("created_at", System.currentTimeMillis())
        val name = "event-${id}-${System.currentTimeMillis()}.json"
        writeUsbFile(tree, "Storage/logs/events", name, "application/json", event.toString().toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeUsbFile(tree: Uri, relativeDirectory: String, name: String, mimeType: String, bytes: ByteArray) {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        var parent = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        for (segment in relativeDirectory.split('/').filter { it.isNotBlank() }) {
            val parentId = DocumentsContract.getDocumentId(parent)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
            var found: Uri? = null
            appContext.contentResolver.query(childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == segment && cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        found = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
                        break
                    }
                }
            }
            parent = found ?: DocumentsContract.createDocument(appContext.contentResolver, parent,
                DocumentsContract.Document.MIME_TYPE_DIR, segment)
                ?: throw IllegalStateException("could not create $segment")
        }
        val file = DocumentsContract.createDocument(appContext.contentResolver, parent, mimeType, name)
            ?: throw IllegalStateException("could not create $name")
        appContext.contentResolver.openOutputStream(file, "w")?.use { it.write(bytes) }
            ?: throw IllegalStateException("could not open $name")
    }

    private fun handleFileDownload(output: java.io.OutputStream, encodedDocumentId: String) {
        val tree = selectedTree()
        if (tree == null) {
            respondJson(output, 409, JSONObject().put("error", "select the EVM folder on the phone first"))
            return
        }
        try {
            val documentId = URLDecoder.decode(encodedDocumentId, "UTF-8")
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
            val documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
            if (documentId != rootId && !DocumentsContract.isChildDocument(appContext.contentResolver, rootUri, documentUri)) {
                respondJson(output, 403, JSONObject().put("error", "file is outside the selected folder"))
                return
            }
            val mime = appContext.contentResolver.getType(documentUri) ?: "application/octet-stream"
            val stream = appContext.contentResolver.openInputStream(documentUri)
            if (stream == null) {
                respondJson(output, 404, JSONObject().put("error", "file could not be opened"))
                return
            }
            respondStream(output, stream, mime)
        } catch (error: SecurityException) {
            respondJson(output, 403, JSONObject().put("error", "USB permission does not cover this file"))
        } catch (error: Exception) {
            respondJson(output, 404, JSONObject().put("error", "file unavailable: ${error.message ?: "unknown error"}"))
        }
    }

    private fun handleVoiceDownload(output: java.io.OutputStream, fileName: String) {
        val decoded = try { URLDecoder.decode(fileName, "UTF-8") }
        catch (_: Exception) {
            respondJson(output, 400, JSONObject().put("error", "invalid file name")); return
        }
        if (decoded.contains('\\') || decoded.split('/').any { it == ".." || it.isBlank() }) {
            respondJson(output, 400, JSONObject().put("error", "invalid file name")); return
        }
        if (decoded.startsWith("Storage/voice/")) {
            val tree = selectedTree()
            if (tree == null) {
                respondJson(output, 409, JSONObject().put("error", "EVM drive is not selected")); return
            }
            try {
                val uri = findUsbDocument(tree, decoded.split('/'))
                val stream = uri?.let { appContext.contentResolver.openInputStream(it) }
                if (stream == null) respondJson(output, 404, JSONObject().put("error", "voice clip not found"))
                else respondStream(output, stream, "audio/mp4")
            } catch (error: Exception) {
                respondJson(output, 403, JSONObject().put("error", "USB clip is unavailable: ${error.message ?: "permission error"}"))
            }
            return
        }
        if ('/' in decoded) {
            respondJson(output, 400, JSONObject().put("error", "invalid file name")); return
        }
        val file = File(voiceDirectory, decoded)
        if (!file.isFile) respondJson(output, 404, JSONObject().put("error", "voice clip not found"))
        else respondStream(output, file.inputStream(), "audio/mp4")
    }

    private fun findUsbDocument(tree: Uri, segments: List<String>): Uri? {
        var parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        for ((index, segment) in segments.withIndex()) {
            val parentId = DocumentsContract.getDocumentId(parent)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
            var match: Uri? = null
            appContext.contentResolver.query(childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE),
                null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == segment) {
                        if (index < segments.lastIndex && cursor.getString(2) != DocumentsContract.Document.MIME_TYPE_DIR) continue
                        match = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
                        break
                    }
                }
            }
            parent = match ?: return null
        }
        return parent
    }

    private fun authorized(headers: Map<String, String>): Boolean {
        val supplied = headers["x-lab-token"] ?: return false
        return java.security.MessageDigest.isEqual(
            normalizePairingCode(supplied).toByteArray(StandardCharsets.US_ASCII),
            normalizePairingCode(token).toByteArray(StandardCharsets.US_ASCII),
        )
    }

    private fun normalizePairingCode(value: String): String {
        val compact = value.filterNot { it.isWhitespace() || it == '-' }.uppercase(Locale.ROOT)
        return if (compact.length == PAIRING_CODE_LENGTH && compact.all { it in PAIRING_ALPHABET }) compact else value
    }

    private fun respondJson(output: java.io.OutputStream, status: Int, json: JSONObject) {
        val body = json.toString().toByteArray(StandardCharsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"; 201 -> "Created"; 400 -> "Bad Request"; 401 -> "Unauthorized"
            403 -> "Forbidden"; 404 -> "Not Found"; 409 -> "Conflict"; 413 -> "Payload Too Large"
            415 -> "Unsupported Media Type"; 507 -> "Insufficient Storage"; else -> "Internal Server Error"
        }
        val header = "HTTP/1.1 $status $reason\r\nContent-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun respondStream(output: java.io.OutputStream, input: InputStream, contentType: String) {
        input.use { source ->
            val header = "HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\n" +
                "Transfer-Encoding: chunked\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            output.write(header.toByteArray(StandardCharsets.US_ASCII))
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                output.write(Integer.toHexString(count).toByteArray(StandardCharsets.US_ASCII))
                output.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
                output.write(buffer, 0, count)
                output.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
            }
            output.write("0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            output.flush()
        }
    }

    private fun readHeaders(input: InputStream): String? {
        val output = ByteArrayOutputStream()
        var match = 0
        val ending = byteArrayOf(13, 10, 13, 10)
        while (output.size() < MAX_HEADER_BYTES) {
            val byte = input.read()
            if (byte < 0) return null
            output.write(byte)
            if (byte.toByte() == ending[match]) {
                match++
                if (match == ending.size) return output.toString("US-ASCII")
            } else {
                match = if (byte.toByte() == ending[0]) 1 else 0
            }
        }
        return null
    }

    private fun parseHeaders(raw: String): Map<String, String> = raw.split("\r\n")
        .drop(1)
        .mapNotNull { line ->
            val separator = line.indexOf(':')
            if (separator <= 0) null else line.substring(0, separator).trim().lowercase() to line.substring(separator + 1).trim()
        }.toMap()

    private fun readLine(input: InputStream, limit: Int): String? {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() < limit) {
            val next = input.read()
            if (next < 0) return if (bytes.size() == 0) null else bytes.toString("US-ASCII")
            if (next == 10) return bytes.toString("US-ASCII").trimEnd('\r')
            bytes.write(next)
        }
        return null
    }

    private fun readExact(input: InputStream, size: Int): ByteArray? {
        val output = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = input.read(output, offset, size - offset)
            if (count < 0) return null
            offset += count
        }
        return output
    }

    private fun newToken(): String {
        val random = SecureRandom()
        val raw = buildString(PAIRING_CODE_LENGTH) {
            repeat(PAIRING_CODE_LENGTH) { append(PAIRING_ALPHABET[random.nextInt(PAIRING_ALPHABET.length)]) }
        }
        return raw.chunked(4).joinToString("-")
    }

    private class RelayDatabase(context: Context) : SQLiteOpenHelper(context, "phone-relay.sqlite3", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                kind TEXT NOT NULL,
                content TEXT NOT NULL DEFAULT '',
                file_name TEXT NOT NULL DEFAULT ''
            )""")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Schema migrations will be added when the event format changes.
        }

        fun insert(kind: String, content: String, fileName: String): Long {
            val values = android.content.ContentValues().apply {
                put("kind", kind); put("content", content); put("file_name", fileName)
            }
            return writableDatabase.insertOrThrow("events", null, values)
        }

        fun eventsAfter(afterId: Long): List<RelayEvent> {
            val result = ArrayList<RelayEvent>()
            readableDatabase.query("events", arrayOf("id", "created_at", "kind", "content", "file_name"),
                "id > ?", arrayOf(afterId.toString()), null, null, "id ASC", "100").use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(RelayEvent(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4)))
                }
            }
            return result
        }
    }

    private data class RelayEvent(val id: Long, val createdAt: String, val kind: String, val content: String, val fileName: String)

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_JSON_BYTES = 16 * 1024
        private const val MAX_AUDIO_BYTES = 15 * 1024 * 1024
        private const val PAIRING_CODE_LENGTH = 12
        private const val PAIRING_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        private const val IVI_POLL_TIMEOUT_MS = 8_000L
    }
}

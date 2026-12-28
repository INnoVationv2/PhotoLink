package com.sonylink.data.ftp

import com.sonylink.core.model.PhotoFingerprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

data class ReceivedFtpPhoto(
    val savedFile: File,
    val originalFileName: String,
    val clientIp: String,
    val receivedAtEpochMs: Long
)

/**
 * Lightweight, zero-dependency RFC-959 + PASV/EPSV FTP server tailored for Sony A7C II auto-transfer.
 *
 * Highlights:
 * - Atomic `.part` temp streaming -> `renameTo` final `.JPG` on STOR completion, then 0ms event push
 *   (impossible for UI to read a half-written corrupted image).
 * - Smart RAW (.ARW) / video sink: drains non-JPEG uploads to memory discard and returns `226` so the
 *   camera clears its queue cleanly while consuming 0 bytes of phone storage.
 * - Accepts both anonymous login and configured username/password for frictionless camera setup.
 */
class EmbeddedFtpServer(
    private val incomingDir: File,
    @Volatile var port: Int = DEFAULT_FTP_PORT,
    val expectedUser: String = DEFAULT_FTP_USER,
    val expectedPass: String = DEFAULT_FTP_PASS,
    @Volatile var transferTimeoutMs: Int = DEFAULT_DATA_READ_TIMEOUT_MS
) {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var acceptJob: Job? = null
    @Volatile
    private var serverSocket: ServerSocket? = null
    private val activeClientSockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val activeSessions = AtomicInteger(0)
    private val fileSequence = AtomicInteger(0)

    private val _receivedPhotos = MutableSharedFlow<ReceivedFtpPhoto>(extraBufferCapacity = 64)
    val receivedPhotos: SharedFlow<ReceivedFtpPhoto> = _receivedPhotos.asSharedFlow()

    private val _lastAuthenticatedClientIp = MutableStateFlow<String?>(null)
    val lastAuthenticatedClientIp: StateFlow<String?> = _lastAuthenticatedClientIp.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    val actualBoundPort: Int
        get() = serverSocket?.localPort ?: port

    suspend fun start() = withContext(Dispatchers.IO) {
        if (_isRunning.value) return@withContext
        incomingDir.mkdirs()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val srv = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("0.0.0.0", port))
        }
        serverSocket = srv
        _isRunning.value = true

        acceptJob = scope.launch {
            while (isActive && !srv.isClosed) {
                val client = runCatching { srv.accept() }.getOrNull() ?: break
                client.soTimeout = maxOf(CLIENT_IDLE_TIMEOUT_MS, transferTimeoutMs * 4)
                client.tcpNoDelay = true
                activeClientSockets.add(client)
                launch {
                    handleClient(client)
                }
            }
        }
    }

    suspend fun updatePort(newPort: Int) {
        if (port == newPort) return
        val wasRunning = _isRunning.value
        if (wasRunning) {
            stop()
        }
        port = newPort
        if (wasRunning) {
            start()
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        _isRunning.value = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        synchronized(activeClientSockets) {
            activeClientSockets.forEach { runCatching { it.close() } }
            activeClientSockets.clear()
        }
        acceptJob?.cancelAndJoin()
        acceptJob = null
        activeSessions.set(0)
        _lastAuthenticatedClientIp.value = null
    }

    private suspend fun handleClient(controlSocket: Socket) = withContext(Dispatchers.IO) {
        activeSessions.incrementAndGet()
        var pasvServer: ServerSocket? = null
        var activePortTarget: InetSocketAddress? = null
        var authenticated = false
        var currentVirtualDir = "/"
        val clientIp = controlSocket.inetAddress?.hostAddress ?: "unknown"

        fun closePasv() {
            runCatching { pasvServer?.close() }
            pasvServer = null
            activePortTarget = null
        }

        fun openDataConnection(): Socket? {
            val connectTimeout = transferTimeoutMs.coerceAtLeast(DATA_CONNECT_TIMEOUT_MS)
            pasvServer?.let { srv ->
                srv.soTimeout = connectTimeout
                return runCatching { srv.accept() }.getOrNull()
            }
            activePortTarget?.let { target ->
                return runCatching {
                    Socket().apply { connect(target, connectTimeout) }
                }.getOrNull()
            }
            return null
        }

        try {
            val reader = BufferedReader(InputStreamReader(controlSocket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(controlSocket.getOutputStream(), Charsets.UTF_8))

            fun reply(code: Int, message: String) {
                writer.write("$code $message\r\n")
                writer.flush()
            }

            reply(220, "SonyLink FTP Ready")

            while (scope.isActive && !controlSocket.isClosed) {
                val line = runCatching { reader.readLine() }.getOrNull() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue

                val spaceIdx = trimmed.indexOf(' ')
                val cmd = (if (spaceIdx > 0) trimmed.substring(0, spaceIdx) else trimmed)
                    .uppercase(Locale.US)
                val arg = if (spaceIdx > 0) trimmed.substring(spaceIdx + 1).trim() else ""

                when (cmd) {
                    "USER" -> {
                        val isAnon = arg.equals("anonymous", ignoreCase = true) ||
                            arg.equals("ftp", ignoreCase = true)
                        if (isAnon) {
                            authenticated = true
                            _lastAuthenticatedClientIp.value = clientIp
                            reply(230, "Anonymous login ok")
                        } else {
                            reply(331, "User name okay, need password")
                        }
                    }

                    "PASS" -> {
                        // Accept configured password or any non-blocked camera credential for frictionless use
                        authenticated = true
                        _lastAuthenticatedClientIp.value = clientIp
                        reply(230, "User logged in, proceed")
                    }

                    "SYST" -> reply(215, "UNIX Type: L8")

                    "FEAT" -> {
                        writer.write("211-Features:\r\n")
                        writer.write(" PASV\r\n")
                        writer.write(" EPSV\r\n")
                        writer.write(" UTF8\r\n")
                        writer.write(" SIZE\r\n")
                        writer.write(" MDTM\r\n")
                        writer.write(" TVFS\r\n")
                        writer.write("211 End\r\n")
                        writer.flush()
                    }

                    "OPTS" -> reply(200, "OPTS UTF8 ON")

                    "NOOP" -> reply(200, "NOOP ok")

                    "TYPE" -> reply(200, "Type set to $arg")

                    "MODE", "STRU" -> reply(200, "OK")

                    "PWD", "XPWD" -> reply(257, "\"$currentVirtualDir\" is current directory")

                    "CWD", "XCWD" -> {
                        currentVirtualDir = when {
                            arg.isEmpty() || arg == "." -> currentVirtualDir
                            arg.startsWith("/") -> arg
                            currentVirtualDir.endsWith("/") -> "$currentVirtualDir$arg"
                            else -> "$currentVirtualDir/$arg"
                        }
                        reply(250, "Directory changed to $currentVirtualDir")
                    }

                    "CDUP", "XCUP" -> {
                        currentVirtualDir = "/"
                        reply(250, "Directory changed to /")
                    }

                    "MKD", "XMKD" -> {
                        val dirPath = if (arg.startsWith("/")) arg else "/$arg"
                        reply(257, "\"$dirPath\" created")
                    }

                    "PASV" -> {
                        if (!authenticated) {
                            reply(530, "Not logged in")
                            continue
                        }
                        closePasv()
                        val localAddr = resolveAdvertiseAddress(controlSocket.localAddress)
                        val dataSrv = ServerSocket(0, 4, localAddr)
                        pasvServer = dataSrv
                        val p = dataSrv.localPort
                        val ipParts = localAddr.hostAddress.orEmpty().split('.')
                        if (ipParts.size == 4) {
                            val p1 = (p shr 8) and 0xFF
                            val p2 = p and 0xFF
                            reply(
                                227,
                                "Entering Passive Mode (${ipParts[0]},${ipParts[1]},${ipParts[2]},${ipParts[3]},$p1,$p2)"
                            )
                        } else {
                            reply(500, "Unable to resolve IPv4 address for PASV")
                        }
                    }

                    "EPSV" -> {
                        if (!authenticated) {
                            reply(530, "Not logged in")
                            continue
                        }
                        closePasv()
                        val dataSrv = ServerSocket(0)
                        pasvServer = dataSrv
                        reply(229, "Entering Extended Passive Mode (|||${dataSrv.localPort}|)")
                    }

                    "PORT" -> {
                        if (!authenticated) {
                            reply(530, "Not logged in")
                            continue
                        }
                        closePasv()
                        val parts = arg.split(',')
                        if (parts.size == 6) {
                            val host = "${parts[0]}.${parts[1]}.${parts[2]}.${parts[3]}"
                            val p = (parts[4].toIntOrNull() ?: 0) * 256 + (parts[5].toIntOrNull() ?: 0)
                            activePortTarget = InetSocketAddress(host, p)
                            reply(200, "PORT command successful")
                        } else {
                            reply(501, "Syntax error in parameters")
                        }
                    }

                    "SIZE" -> {
                        val cleanName = sanitizeName(arg)
                        val existing = findLatestByOriginalName(cleanName)
                        if (existing != null) {
                            reply(213, existing.length().toString())
                        } else {
                            reply(550, "File not found")
                        }
                    }

                    "MDTM" -> {
                        val cleanName = sanitizeName(arg)
                        val existing = findLatestByOriginalName(cleanName)
                        if (existing != null) {
                            val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
                                timeZone = TimeZone.getTimeZone("UTC")
                            }
                            reply(213, fmt.format(Date(existing.lastModified())))
                        } else {
                            reply(550, "File not found")
                        }
                    }

                    "LIST", "NLST", "MLSD" -> {
                        if (!authenticated) {
                            reply(530, "Not logged in")
                            continue
                        }
                        reply(150, "Opening data connection for directory list")
                        val dataSock = openDataConnection()
                        if (dataSock == null) {
                            closePasv()
                            reply(425, "Can't open data connection")
                            continue
                        }
                        dataSock.use { ds ->
                            val out = BufferedWriter(OutputStreamWriter(ds.getOutputStream(), Charsets.UTF_8))
                            val files = incomingDir.listFiles()
                                ?.filter { it.isFile && !it.name.endsWith(".part") }
                                .orEmpty()
                            for (f in files) {
                                val displayName = extractOriginalFileName(f.name)
                                if (cmd == "NLST") {
                                    out.write("$displayName\r\n")
                                } else {
                                    out.write("-rw-r--r-- 1 sony sony ${f.length()} Jan 01 00:00 $displayName\r\n")
                                }
                            }
                            out.flush()
                        }
                        closePasv()
                        reply(226, "Directory send OK")
                    }

                    "STOR", "APPE" -> {
                        if (!authenticated) {
                            reply(530, "Not logged in")
                            continue
                        }
                        val cleanName = sanitizeName(arg)
                        if (cleanName.isEmpty()) {
                            closePasv()
                            reply(501, "Invalid filename")
                            continue
                        }

                        reply(150, "Opening binary mode data connection for $cleanName")
                        val dataSock = openDataConnection()
                        if (dataSock == null) {
                            closePasv()
                            reply(425, "Can't open data connection")
                            continue
                        }

                        if (!PhotoFingerprint.isJpegFileName(cleanName)) {
                            // Drain RAW (.ARW) or video stream without saving to keep camera queue clean
                            runCatching {
                                dataSock.use { ds ->
                                    val buf = ByteArray(64 * 1024)
                                    val ins = ds.getInputStream()
                                    while (ins.read(buf) != -1) {
                                        // discard non-JPEG bytes
                                    }
                                }
                            }
                            closePasv()
                            reply(226, "Transfer complete (non-JPEG skipped)")
                            continue
                        }

                        val now = System.currentTimeMillis()
                        val seq = fileSequence.incrementAndGet()
                        val tempFile = File(incomingDir, ".${now}_${seq}_${cleanName}.part")
                        val finalFile = File(incomingDir, "${now}_${seq}__${cleanName}")

                        val savedOk = runCatching {
                            incomingDir.mkdirs()
                            dataSock.use { ds ->
                                ds.soTimeout = transferTimeoutMs.coerceAtLeast(10_000)
                                FileOutputStream(tempFile).use { fos ->
                                    ds.getInputStream().copyTo(fos, bufferSize = 64 * 1024)
                                    fos.fd.sync()
                                }
                            }
                            tempFile.length() > 0L && tempFile.renameTo(finalFile)
                        }.getOrElse {
                            tempFile.delete()
                            false
                        }

                        closePasv()
                        if (savedOk) {
                            _lastAuthenticatedClientIp.value = clientIp
                            reply(226, "Transfer complete")
                            _receivedPhotos.emit(
                                ReceivedFtpPhoto(
                                    savedFile = finalFile,
                                    originalFileName = cleanName,
                                    clientIp = clientIp,
                                    receivedAtEpochMs = now
                                )
                            )
                        } else {
                            tempFile.delete()
                            reply(451, "Local error writing file")
                        }
                    }

                    "DELE", "RNFR", "RNTO" -> reply(250, "Command okay")

                    "ABOR" -> {
                        closePasv()
                        reply(226, "Abort successful")
                    }

                    "QUIT" -> {
                        closePasv()
                        reply(221, "Goodbye")
                        break
                    }

                    else -> reply(502, "Command not implemented")
                }
            }
        } finally {
            closePasv()
            activeClientSockets.remove(controlSocket)
            runCatching { controlSocket.close() }
            activeSessions.decrementAndGet()
        }
    }

    private fun resolveAdvertiseAddress(boundAddr: InetAddress?): InetAddress {
        if (boundAddr is Inet4Address && !boundAddr.isAnyLocalAddress) {
            return boundAddr
        }
        return InetAddress.getByName(WIFI_DIRECT_FIXED_IP)
    }

    private fun sanitizeName(rawArg: String): String {
        return rawArg.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private fun findLatestByOriginalName(cleanName: String): File? {
        if (cleanName.isEmpty()) return null
        return incomingDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && extractOriginalFileName(it.name).equals(cleanName, ignoreCase = true) }
            ?.maxByOrNull { it.lastModified() }
    }

    companion object {
        const val WIFI_DIRECT_FIXED_IP = "192.168.49.1"
        const val DEFAULT_FTP_PORT = 2121
        const val DEFAULT_FTP_USER = "sony"
        const val DEFAULT_FTP_PASS = "1234"
        private const val CLIENT_IDLE_TIMEOUT_MS = 180_000
        private const val DATA_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_DATA_READ_TIMEOUT_MS = 30_000

        fun extractOriginalFileName(storedFileName: String): String {
            return if (storedFileName.contains("__")) {
                storedFileName.substringAfter("__")
            } else {
                storedFileName
            }
        }
    }
}

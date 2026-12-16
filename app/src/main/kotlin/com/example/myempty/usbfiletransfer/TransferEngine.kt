package com.example.myempty.usbfiletransfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

data class TransferProgress(
    val fileIndex: Int,
    val totalFiles: Int,
    val fileName: String,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val speedMBs: Double
)

data class TransferItem(
    val uri: Uri,
    val relativePath: String,
    val fileName: String,
    val size: Long
)

class TransferEngine(private val context: Context) {

    companion object {
        const val PORT = 50000
        const val DISCOVERY_PORT = 50001
        private const val DISCOVERY_REQ = "USBSHARE_DISCOVER"
        private const val DISCOVERY_RES = "USBSHARE_HERE:"
        private const val CHUNK_SIZE = 256 * 1024
        private const val SOCKET_BUFFER = 512 * 1024
    }

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var discoverySocket: DatagramSocket? = null

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var isCancelled = false

    fun cancelActiveTransfer() {
        isCancelled = true
        try {
            activeSocket?.close()
        } catch (_: Exception) {}
        activeSocket = null
    }

    fun stopServer() {
        cancelActiveTransfer()
        try { serverSocket?.close() } catch (_: Exception) {}
        try { discoverySocket?.close() } catch (_: Exception) {}
        serverSocket = null
        discoverySocket = null
    }

    suspend fun discoverReceiver(): Pair<String, String>? = withContext(Dispatchers.IO) {
        val targets = mutableListOf<InetAddress>()
        NetworkUtils.getUsbBroadcastAddress()?.let { targets.add(it) }
        targets.add(InetAddress.getByName("255.255.255.255"))

        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 2000
            val sendData = DISCOVERY_REQ.toByteArray()

            for (addr in targets) {
                try {
                    socket.send(DatagramPacket(sendData, sendData.size, addr, DISCOVERY_PORT))
                } catch (_: Exception) {}
            }

            val recvBuf = ByteArray(256)
            val recvPacket = DatagramPacket(recvBuf, recvBuf.size)
            try {
                socket.receive(recvPacket)
                val msg = String(recvPacket.data, 0, recvPacket.length)
                if (msg.startsWith(DISCOVERY_RES)) {
                    val deviceName = msg.removePrefix(DISCOVERY_RES)
                    val ip = recvPacket.address.hostAddress ?: return@withContext null
                    return@withContext ip to deviceName
                }
            } catch (_: Exception) {}
        }
        null
    }

    suspend fun startReceiver(
        onStatus: (String) -> Unit,
        onTransferState: (Boolean) -> Unit,
        onProgress: (TransferProgress) -> Unit
    ) = withContext(Dispatchers.IO) {
        stopServer()
        val server = ServerSocket(PORT).apply {
            reuseAddress = true
            receiveBufferSize = SOCKET_BUFFER
        }
        serverSocket = server

        coroutineScope {
            val udpJob = launch(Dispatchers.IO) {
                try {
                    val udp = DatagramSocket(DISCOVERY_PORT).apply { reuseAddress = true }
                    discoverySocket = udp
                    val buf = ByteArray(256)
                    while (!udp.isClosed) {
                        val packet = DatagramPacket(buf, buf.size)
                        udp.receive(packet)
                        val msg = String(packet.data, 0, packet.length)
                        if (msg == DISCOVERY_REQ) {
                            val reply = "$DISCOVERY_RES${Build.MODEL}".toByteArray()
                            udp.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                        }
                    }
                } catch (_: Exception) {}
            }

            onStatus("Listening on port $PORT (Auto-Find active)")

            try {
                while (!server.isClosed) {
                    val client = server.accept()
                    isCancelled = false
                    activeSocket = client
                    onTransferState(true)
                    try {
                        client.use { socket ->
                            socket.tcpNoDelay = true
                            socket.receiveBufferSize = SOCKET_BUFFER
                            onStatus("Connected: ${socket.inetAddress.hostAddress}")
                            receiveBatch(socket, onStatus, onProgress)
                        }
                    } catch (e: Exception) {
                        if (isCancelled) {
                            onStatus("Transfer cancelled. Listening on port $PORT...")
                        } else {
                            onStatus("Transfer interrupted: ${e.message}")
                        }
                    } finally {
                        activeSocket = null
                        onTransferState(false)
                    }
                }
            } catch (e: Exception) {
                if (!server.isClosed) {
                    onStatus("Receiver error: ${e.message}")
                } else {
                    onStatus("Receiver stopped.")
                }
            } finally {
                udpJob.cancel()
            }
        }
    }

    private fun receiveBatch(
        socket: Socket,
        onStatus: (String) -> Unit,
        onProgress: (TransferProgress) -> Unit
    ) {
        val dis = DataInputStream(BufferedInputStream(socket.getInputStream(), CHUNK_SIZE))
        val fileCount = dis.readInt()
        val resolver = context.contentResolver

        for (index in 1..fileCount) {
            if (isCancelled) throw CancellationException("Cancelled")

            val rawRelPath = dis.readUTF()
            val fileName = dis.readUTF()
            val fileSize = dis.readLong()

            val safeRelPath = rawRelPath
                .split("/")
                .filter { it.isNotBlank() && it != "." && it != ".." }
                .joinToString("/")

            val destDir = if (safeRelPath.isEmpty()) {
                "${Environment.DIRECTORY_DOWNLOADS}/UsbShare"
            } else {
                "${Environment.DIRECTORY_DOWNLOADS}/UsbShare/$safeRelPath"
            }

            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, destDir)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Failed to create $destDir/$fileName")

            try {
                resolver.openOutputStream(uri)?.use { rawOut ->
                    val out = BufferedOutputStream(rawOut, CHUNK_SIZE)
                    val buffer = ByteArray(CHUNK_SIZE)
                    var remaining = fileSize
                    var totalRead = 0L
                    val startTime = System.nanoTime()
                    var lastUiUpdate = 0L

                    while (remaining > 0) {
                        if (isCancelled) throw CancellationException("Cancelled")
                        val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                        val read = dis.read(buffer, 0, toRead)
                        if (read == -1) throw IllegalStateException("Connection dropped early")

                        out.write(buffer, 0, read)
                        remaining -= read
                        totalRead += read

                        val now = System.nanoTime()
                        if (now - lastUiUpdate > 150_000_000L || remaining == 0L) {
                            lastUiUpdate = now
                            val elapsedSec = maxOf((now - startTime) / 1_000_000_000.0, 0.001)
                            val speedMBs = (totalRead / (1024.0 * 1024.0)) / elapsedSec
                            onProgress(TransferProgress(index, fileCount, fileName, totalRead, fileSize, speedMBs))
                        }
                    }
                    out.flush()
                }

                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }
        onStatus("Received $fileCount file(s) into Downloads/UsbShare/")
    }

    suspend fun sendFiles(
        targetIp: String,
        uris: List<Uri>,
        onStatus: (String) -> Unit,
        onTransferState: (Boolean) -> Unit,
        onProgress: (TransferProgress) -> Unit
    ) = withContext(Dispatchers.IO) {
        val items = uris.map { uri ->
            val (name, size) = queryFileMeta(uri)
            TransferItem(uri, "", name, size)
        }
        sendBatch(targetIp, items, onStatus, onTransferState, onProgress)
    }

    suspend fun sendFolder(
        targetIp: String,
        treeUri: Uri,
        onStatus: (String) -> Unit,
        onTransferState: (Boolean) -> Unit,
        onProgress: (TransferProgress) -> Unit
    ) = withContext(Dispatchers.IO) {
        onStatus("Scanning folder...")
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IllegalStateException("Could not open folder")
        val rootName = root.name ?: "SharedFolder"
        val items = mutableListOf<TransferItem>()
        collectFolderItems(root, rootName, items)

        if (items.isEmpty()) {
            onStatus("Selected folder is empty.")
            return@withContext
        }
        sendBatch(targetIp, items, onStatus, onTransferState, onProgress)
    }

    private fun collectFolderItems(
        dir: DocumentFile,
        currentPath: String,
        out: MutableList<TransferItem>
    ) {
        for (child in dir.listFiles()) {
            val childName = child.name ?: continue
            if (child.isDirectory) {
                collectFolderItems(child, "$currentPath/$childName", out)
            } else if (child.isFile) {
                val size = child.length()
                if (size >= 0) {
                    out.add(TransferItem(child.uri, currentPath, childName, size))
                }
            }
        }
    }

    private fun sendBatch(
        targetIp: String,
        items: List<TransferItem>,
        onStatus: (String) -> Unit,
        onTransferState: (Boolean) -> Unit,
        onProgress: (TransferProgress) -> Unit
    ) {
        isCancelled = false
        onTransferState(true)
        onStatus("Connecting to $targetIp:$PORT (${items.size} files)...")

        try {
            Socket().use { socket ->
                activeSocket = socket
                socket.tcpNoDelay = true
                socket.sendBufferSize = SOCKET_BUFFER
                socket.connect(InetSocketAddress(targetIp, PORT), 5000)

                val dos = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), CHUNK_SIZE))
                dos.writeInt(items.size)

                items.forEachIndexed { idx, item ->
                    if (isCancelled) throw CancellationException("Cancelled")
                    dos.writeUTF(item.relativePath)
                    dos.writeUTF(item.fileName)
                    dos.writeLong(item.size)

                    context.contentResolver.openInputStream(item.uri)?.use { rawIn ->
                        val input = BufferedInputStream(rawIn, CHUNK_SIZE)
                        val buffer = ByteArray(CHUNK_SIZE)
                        var totalSent = 0L
                        val startTime = System.nanoTime()
                        var lastUiUpdate = 0L

                        while (true) {
                            if (isCancelled) throw CancellationException("Cancelled")
                            val read = input.read(buffer)
                            if (read == -1) break
                            dos.write(buffer, 0, read)
                            totalSent += read

                            val now = System.nanoTime()
                            if (now - lastUiUpdate > 150_000_000L || totalSent == item.size) {
                                lastUiUpdate = now
                                val elapsedSec = maxOf((now - startTime) / 1_000_000_000.0, 0.001)
                                val speedMBs = (totalSent / (1024.0 * 1024.0)) / elapsedSec
                                onProgress(
                                    TransferProgress(idx + 1, items.size, item.fileName, totalSent, item.size, speedMBs)
                                )
                            }
                        }
                    } ?: throw IllegalStateException("Unable to read ${item.fileName}")
                }
                dos.flush()
            }
            onStatus("Sent ${items.size} file(s) successfully.")
        } catch (e: Exception) {
            if (isCancelled) {
                onStatus("Transfer cancelled.")
            } else {
                throw e
            }
        } finally {
            activeSocket = null
            onTransferState(false)
        }
    }

    private fun queryFileMeta(uri: Uri): Pair<String, Long> {
        var name = "shared_file"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx != -1) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx != -1) size = cursor.getLong(sizeIdx)
            }
        }
        require(size >= 0) { "Could not determine file size" }
        return name to size
    }
}

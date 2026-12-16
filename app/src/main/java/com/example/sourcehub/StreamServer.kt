package com.example.sourcehub

import android.content.Context
import org.libtorrent4j.Priority
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * 本地 127.0.0.1 HTTP 流服务，给播放器提供带 Range 的媒体流：
 * - BT 任务：按播放区间把对应分片设成 time-critical 并等待校验完成，再读本地文件输出
 * - HTTP 任务：等待 .part 文件下载到请求位置后增量输出
 */
internal object StreamServer {
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile var port: Int = 0
        private set
    @Volatile private var started = false

    fun start(context: Context) {
        if (started && serverSocket?.isClosed == false) return
        synchronized(this) {
            if (started) return
            try {
                val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
                serverSocket = ss
                port = ss.localPort
                started = true
                runCatching { android.util.Log.i("SourceHub", "StreamServer listening on 127.0.0.1:$port") }
                val thread = Thread {
                    while (!ss.isClosed) {
                        try {
                            val socket = ss.accept()
                            Thread {
                                runCatching { handleClient(socket) }
                                runCatching { socket.close() }
                            }.apply { isDaemon = true }.start()
                        } catch (_: Throwable) {
                            if (ss.isClosed) break
                        }
                    }
                }
                thread.isDaemon = true
                thread.name = "SourceHub-StreamServer"
                thread.start()
            } catch (_: Throwable) {
            }
        }
    }

    fun btStreamUrl(taskId: Long, fileIndex: Int): String =
        "http://127.0.0.1:$port/stream/bt/$taskId/$fileIndex"

    fun httpStreamUrl(taskId: Long): String =
        "http://127.0.0.1:$port/stream/http/$taskId"

    private fun handleClient(socket: Socket) {
        socket.soTimeout = 30000
        val input = BufferedInputStream(socket.getInputStream())
        val out = BufferedOutputStream(socket.getOutputStream())
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) {
            writeError(out, 400, "Bad Request")
            return
        }
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        var rangeHeader: String? = null
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            if (line.lowercase().startsWith("range:")) {
                rangeHeader = line.substringAfter(':').trim()
            }
        }
        val segments = path.trim('/').split('/')
        if (segments.size >= 3 && segments[0] == "stream") {
            val kind = segments[1]
            val taskId = segments[2].toLongOrNull()
            if (taskId == null) {
                writeError(out, 400, "Bad Request")
                out.flush()
                return
            }
            when (kind) {
                "bt" -> {
                    val fileIndex = segments.getOrNull(3)?.toIntOrNull() ?: 0
                    serveBt(out, method, taskId, fileIndex, rangeHeader)
                }
                "http" -> serveHttp(out, method, taskId, rangeHeader)
                else -> writeError(out, 404, "Not Found")
            }
        } else {
            writeError(out, 404, "Not Found")
        }
        out.flush()
    }

    private fun serveBt(out: OutputStream, method: String, taskId: Long, fileIndex: Int, rangeHeader: String?) {
        val handle = TorrentEngine.handleFor(taskId)
        if (handle == null) {
            writeError(out, 404, "Task not found")
            return
        }
        val ti = handle.torrentFile()
        if (ti == null) {
            writeError(out, 404, "Metadata not ready")
            return
        }
        val fs = ti.files()
        if (fileIndex < 0 || fileIndex >= fs.numFiles()) {
            writeError(out, 404, "File not found")
            return
        }
        val fileSize = fs.fileSize(fileIndex)
        if (fileSize <= 0) {
            writeError(out, 404, "Empty file")
            return
        }
        val fileOffset = fs.fileOffset(fileIndex)
        val pieceLength = ti.pieceLength().coerceAtLeast(1)
        val requested = parseRange(rangeHeader, fileSize)
        if (requested == null) {
            writeError(out, 416, "Range Not Satisfiable")
            return
        }
        val (start, end) = requested
        val startPiece = ((fileOffset + start) / pieceLength).toInt()
        val endPiece = ((fileOffset + end) / pieceLength).toInt()

        // 把播放区间内的分片提到最高优先级，并按顺序设置截止时间
        for (p in startPiece..endPiece) {
            runCatching {
                handle.piecePriority(p, Priority.TOP_PRIORITY)
                handle.setPieceDeadline(p, 200 + (p - startPiece) * 20)
            }
        }

        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline) {
            var allHave = true
            for (p in startPiece..endPiece) {
                if (!handle.havePiece(p)) {
                    allHave = false
                    break
                }
            }
            if (allHave) break
            // 周期性刷新头部分片截止时间，保证播放优先于其他分片
            runCatching {
                handle.setPieceDeadline(startPiece, 50)
                if (!handle.isValid) return@runCatching
            }
            try {
                Thread.sleep(120)
            } catch (_: InterruptedException) {
                return
            }
            if (Thread.currentThread().isInterrupted) return
        }

        var allHave = true
        for (p in startPiece..endPiece) {
            if (!handle.havePiece(p)) {
                allHave = false
                break
            }
        }
        if (!allHave) {
            writeError(out, 504, "Timeout waiting for pieces")
            return
        }

        val file = File(handle.savePath(), fs.filePath(fileIndex))
        if (!file.isFile) {
            writeError(out, 404, "File not ready")
            return
        }
        serveFile(out, method, file, fileSize, start, end, rangeHeader != null)
    }

    private fun serveHttp(out: OutputStream, method: String, taskId: Long, rangeHeader: String?) {
        val initialState = HttpDownloadEngine.stateFor(taskId)
        if (initialState == null) {
            writeError(out, 404, "Task not found")
            return
        }
        // 任务刚启动时 .part 文件可能还没创建，稍等一会儿
        var file = HttpDownloadEngine.fileFor(taskId)
        val fileDeadline = System.currentTimeMillis() + 5_000
        while (file == null && System.currentTimeMillis() < fileDeadline) {
            Thread.sleep(100)
            file = HttpDownloadEngine.fileFor(taskId)
        }
        if (file == null) {
            writeError(out, 404, "File not ready")
            return
        }
        var state: HttpTaskState = initialState
        // 等拿到总长度（响应头）再开始输出
        val headerDeadline = System.currentTimeMillis() + 15_000
        while (state.total <= 0 && state.state != "已完成" && state.state != "失败" &&
            System.currentTimeMillis() < headerDeadline
        ) {
            Thread.sleep(100)
            val fresh = HttpDownloadEngine.stateFor(taskId) ?: break
            state = fresh
        }
        val total = when {
            state.total > 0 -> state.total
            else -> file.length()
        }
        if (total <= 0) {
            writeError(out, 404, "Not ready")
            return
        }
        val requested = parseRange(rangeHeader, total)
        if (requested == null) {
            writeError(out, 416, "Range Not Satisfiable")
            return
        }
        val (start, end) = requested
        val waitDeadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < waitDeadline) {
            val current = HttpDownloadEngine.stateFor(taskId) ?: break
            if (current.state == "已完成" || current.state == "失败" || current.downloaded >= end + 1) break
            Thread.sleep(120)
        }
        val currentFile = HttpDownloadEngine.fileFor(taskId) ?: file
        if (currentFile.length() < end + 1) {
            writeError(out, 504, "Timeout waiting for data")
            return
        }
        serveFile(out, method, currentFile, total, start, end, rangeHeader != null)
    }

    private fun parseRange(header: String?, size: Long): Pair<Long, Long>? {
        if (size <= 0) return null
        if (header.isNullOrBlank()) return 0L to size - 1
        if (!header.startsWith("bytes=", ignoreCase = true)) return null
        val spec = header.substringAfter('=').substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val left = spec.substring(0, dash).trim()
        val right = spec.substring(dash + 1).trim()
        return try {
            if (left.isEmpty() && right.isEmpty()) return null
            if (left.isEmpty()) {
                val suffix = right.toLong().coerceIn(1, size)
                (size - suffix).coerceAtLeast(0) to size - 1
            } else {
                var start = left.toLong()
                var end = if (right.isEmpty()) size - 1 else right.toLong()
                if (start < 0) start = 0
                if (start >= size) return null
                if (end >= size) end = size - 1
                if (end < start) return null
                start to end
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun serveFile(
        out: OutputStream,
        method: String,
        file: File,
        totalSize: Long,
        start: Long,
        end: Long,
        partial: Boolean
    ) {
        val length = end - start + 1
        val header = buildString {
            append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: ${mimeFor(file.name)}\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: $length\r\n")
            if (partial) append("Content-Range: bytes $start-$end/$totalSize\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        if (method.equals("HEAD", ignoreCase = true)) return
        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray(64 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = raf.read(buf, 0, toRead)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    remaining -= n
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun writeError(out: OutputStream, code: Int, message: String) {
        val body = message.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $code ${reason(code)}\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        runCatching {
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
        }
    }

    private fun reason(code: Int): String = when (code) {
        400 -> "Bad Request"
        404 -> "Not Found"
        416 -> "Range Not Satisfiable"
        504 -> "Gateway Timeout"
        else -> "Error"
    }

    private fun mimeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "mov" -> "video/quicktime"
        "flv" -> "video/x-flv"
        "ts" -> "video/mp2t"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "ogg", "opus" -> "audio/ogg"
        "epub" -> "application/epub+zip"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }
}

internal fun isMediaFileName(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "ts", "mp3", "m4a", "flac", "wav", "ogg", "opus")
}
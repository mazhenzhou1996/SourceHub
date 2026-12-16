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
 * 本地 127.0.0.1 HTTP 流服务，给播放器提供带 Range 的媒体流。
 * 增量输出：不等整个请求落盘，HEAD 立即返回头；GET 按当前已就绪区间边到边发，
 * 接近下载边界时短等后续数据；拖动进度/断开连接时及时停止等待并释放临时优先级。
 */
internal object StreamServer {
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile var port: Int = 0
        private set
    @Volatile private var started = false

    private const val WINDOW_PIECES = 8
    private const val OVERALL_DEADLINE_MS = 120_000L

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

    // ------------------------------------------------------------------
    // BT 任务：滑动窗口优先级 + 逐片就绪后增量输出
    // ------------------------------------------------------------------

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

        val file = File(handle.savePath(), fs.filePath(fileIndex))

        // HEAD：元信息已确定，直接返回响应头，不等分片；GET 先写头再增量输出
        if (method.equals("HEAD", ignoreCase = true)) {
            writeMediaHeaders(out, file.name, fileSize, start, end, rangeHeader != null)
            return
        }
        writeMediaHeaders(out, file.name, fileSize, start, end, rangeHeader != null)

        val touched = HashSet<Int>()
        fun prioritize(p: Int) {
            runCatching {
                handle.piecePriority(p, Priority.TOP_PRIORITY)
                handle.setPieceDeadline(p, 200 + (p - startPiece) * 20)
            }
            touched.add(p)
        }
        for (p in startPiece..minOf(endPiece, startPiece + WINDOW_PIECES)) prioritize(p)

        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                var pos = start
                val buf = ByteArray(64 * 1024)
                val deadline = System.currentTimeMillis() + OVERALL_DEADLINE_MS
                while (pos <= end && System.currentTimeMillis() < deadline) {
                    if (!handle.isValid) break
                    val piece = ((fileOffset + pos) / pieceLength).toInt()
                    if (!handle.havePiece(piece)) {
                        prioritize(piece)
                        for (q in piece + 1..minOf(endPiece, piece + WINDOW_PIECES)) prioritize(q)
                        try { Thread.sleep(120) } catch (_: InterruptedException) { return }
                        continue
                    }
                    val pieceGlobalEnd = (piece + 1).toLong() * pieceLength - 1
                    val pieceFileEnd = (pieceGlobalEnd - fileOffset).coerceAtLeast(pos)
                    val wantEnd = minOf(end, pieceFileEnd)
                    val want = minOf(buf.size.toLong(), wantEnd - pos + 1, end - pos + 1).toInt()
                    if (want <= 0) {
                        try { Thread.sleep(120) } catch (_: InterruptedException) { return }
                        continue
                    }
                    val n = raf.read(buf, 0, want)
                    if (n <= 0) {
                        try { Thread.sleep(120) } catch (_: InterruptedException) { return }
                        continue
                    }
                    out.write(buf, 0, n)
                    out.flush()
                    pos += n
                }
            }
        } catch (_: Throwable) {
            // 播放器断开或文件暂不可读：结束输出即可
        } finally {
            // 释放为本片播放临时抬高的优先级与截止时间
            touched.forEach { p ->
                runCatching {
                    handle.piecePriority(p, Priority.DEFAULT)
                    handle.setPieceDeadline(p, 0)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // HTTP 任务：按已下载可读区间增量输出，接近边界短等后续
    // ------------------------------------------------------------------

    private fun serveHttp(out: OutputStream, method: String, taskId: Long, rangeHeader: String?) {
        var state = HttpDownloadEngine.stateFor(taskId)
        if (state == null) {
            writeError(out, 404, "Task not found")
            return
        }
        var file = HttpDownloadEngine.fileFor(taskId)
        val fileDeadline = System.currentTimeMillis() + 5_000
        while (file == null && System.currentTimeMillis() < fileDeadline) {
            Thread.sleep(100)
            file = HttpDownloadEngine.fileFor(taskId)
            state = HttpDownloadEngine.stateFor(taskId) ?: break
        }
        if (file == null) {
            writeError(out, 404, "File not ready")
            return
        }

        val completed = state.state == "已完成"
        // 已知总长才用于 Range 校验；下载中且总长未知时，不用临时文件长度冒充最终长度
        val knownTotal = when {
            state.total > 0 -> state.total
            completed -> file.length()
            else -> 0L
        }

        val start: Long
        val end: Long
        val partial: Boolean
        if (knownTotal > 0) {
            val requested = parseRange(rangeHeader, knownTotal)
            if (requested == null) {
                writeError(out, 416, "Range Not Satisfiable")
                return
            }
            start = requested.first
            end = requested.second
            partial = rangeHeader != null
        } else {
            // 总长未知：200 流式，从 0 开始，不声明固定长度
            start = 0L
            end = Long.MAX_VALUE
            partial = false
        }

        // HEAD：元信息能确定就立即返回头；GET 先写头再增量输出
        if (method.equals("HEAD", ignoreCase = true)) {
            writeMediaHeaders(out, file.name, knownTotal, start, end, partial)
            return
        }
        writeMediaHeaders(out, file.name, knownTotal, start, end, partial)

        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                var pos = start
                val buf = ByteArray(64 * 1024)
                val deadline = System.currentTimeMillis() + OVERALL_DEADLINE_MS
                while (pos <= end && System.currentTimeMillis() < deadline) {
                    val fresh = HttpDownloadEngine.stateFor(taskId) ?: break
                    if (fresh.state == "失败") break
                    val boundary = when {
                        fresh.state == "已完成" -> file.length()
                        fresh.downloaded > 0 -> minOf(fresh.downloaded, file.length())
                        else -> file.length()
                    }
                    val want = minOf(buf.size.toLong(), end - pos + 1, boundary - pos)
                    if (want <= 0) {
                        if (fresh.state == "已完成") break
                        Thread.sleep(120)
                        continue
                    }
                    val n = raf.read(buf, 0, want.toInt())
                    if (n <= 0) {
                        if (fresh.state == "已完成") break
                        Thread.sleep(120)
                        continue
                    }
                    out.write(buf, 0, n)
                    out.flush()
                    pos += n
                }
            }
        } catch (_: Throwable) {
            // 播放器断开：结束输出
        }
    }

    // ------------------------------------------------------------------
    // 协议辅助
    // ------------------------------------------------------------------

    private fun writeMediaHeaders(
        out: OutputStream,
        fileName: String,
        totalSize: Long,
        start: Long,
        end: Long,
        partial: Boolean
    ) {
        val length = if (totalSize > 0) end - start + 1 else -1L
        val header = buildString {
            append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: ${mimeFor(fileName)}\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (length > 0) append("Content-Length: $length\r\n")
            if (partial && totalSize > 0) append("Content-Range: bytes $start-$end/$totalSize\r\n")
            append("Connection: close\r\n\r\n")
        }
        runCatching { out.write(header.toByteArray(Charsets.US_ASCII)); out.flush() }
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

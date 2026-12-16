package com.example.sourcehub

import android.content.Context
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class HttpTaskState(
    val taskId: Long,
    val downloaded: Long = 0,
    val total: Long = 0,
    val speed: Long = 0,
    val state: String = "",
    val finalPath: String = "",
    val partPath: String = "",
    val etag: String = "",
    val error: String? = null
)

internal fun defaultDownloadDir(context: Context): File {
    val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
    return File(base, "downloads").apply { mkdirs() }
}

internal object HttpDownloadEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class JobInfo(
        val url: String,
        val dir: File,
        val finalFile: File,
        val partFile: File,
        var etag: String = "",
        var total: Long = 0,
        val lock: Any = Any(),
        val gen: AtomicLong = AtomicLong(0)
    ) {
        @Volatile var conn: HttpURLConnection? = null
    }

    private val jobs = ConcurrentHashMap<Long, Job>()
    private val infos = ConcurrentHashMap<Long, JobInfo>()
    private val allocationLock = Any()
    private val _states = MutableStateFlow<Map<Long, HttpTaskState>>(emptyMap())
    val states: StateFlow<Map<Long, HttpTaskState>> = _states.asStateFlow()

    /**
     * 新建或恢复一个 HTTP 下载任务。
     * @param finalPath/partPath 恢复时传入上次持久化的准确路径；为空表示新任务，此时才分配文件名
     * @param etag 上次保存的服务器校验标识，续传时通过 If-Range 带回
     * @param total 上次已知的总长度
     * @param startPaused 恢复“已暂停”任务时保持暂停，不先起连接
     */
    fun start(
        taskId: Long,
        url: String,
        saveDir: File,
        requestedName: String? = null,
        finalPath: String? = null,
        partPath: String? = null,
        etag: String? = null,
        total: Long = 0,
        startPaused: Boolean = false
    ) {
        val dir = saveDir.apply { mkdirs() }
        val old = infos[taskId]
        val lock = old?.lock ?: Any()
        synchronized(lock) {
            // 先停掉旧运行，避免新旧任务同时写同一个临时文件
            jobs.remove(taskId)?.let { oldJob ->
                runCatching { old?.conn?.disconnect() }
                oldJob.cancel()
            }

            val finalFile: File
            val partFile: File
            val restoredFinal = finalPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            val restoredPart = partPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            if (restoredFinal != null && restoredPart != null) {
                // 恢复任务：直接沿用已记录的路径，不再重选文件名
                finalFile = restoredFinal
                partFile = restoredPart
            } else {
                val name = sanitizeFileName(
                    requestedName?.takeIf { it.isNotBlank() } ?: fileNameFromUrl(url, taskId)
                )
                synchronized(allocationLock) {
                    finalFile = uniqueFile(dir, name)
                }
                partFile = File(dir, finalFile.name + ".part")
            }

            val info = JobInfo(
                url = url,
                dir = dir,
                finalFile = finalFile,
                partFile = partFile,
                etag = etag?.takeIf { it.isNotBlank() } ?: old?.etag.orEmpty(),
                total = total.takeIf { it > 0 } ?: old?.total ?: 0L
            )
            infos[taskId] = info

            val initialDownloaded = if (partFile.exists()) partFile.length() else 0L
            publish(
                taskId, info.gen.get(),
                HttpTaskState(
                    taskId = taskId,
                    downloaded = initialDownloaded,
                    total = info.total,
                    speed = 0,
                    state = if (startPaused) "已暂停" else "下载中",
                    finalPath = finalFile.absolutePath,
                    partPath = partFile.absolutePath,
                    etag = info.etag
                )
            )
            if (!startPaused) {
                jobs[taskId] = scope.launch { runDownload(taskId) }
            }
        }
    }

    fun pause(taskId: Long) {
        val info = infos[taskId] ?: return
        synchronized(info.lock) {
            // 代次 +1：旧运行即便稍后醒来，也不允许再写回状态表
            info.gen.incrementAndGet()
            jobs.remove(taskId)?.let { oldJob ->
                runCatching { info.conn?.disconnect() }
                oldJob.cancel()
            }
            _states.update { map ->
                map[taskId]?.let { map + (taskId to it.copy(state = "已暂停", speed = 0)) } ?: map
            }
        }
    }

    fun resume(taskId: Long) {
        val info = infos[taskId] ?: return
        synchronized(info.lock) {
            jobs.remove(taskId)?.let { oldJob ->
                runCatching { info.conn?.disconnect() }
                oldJob.cancel()
            }
            if (jobs[taskId]?.isActive == true) return
            _states.update { map ->
                val state = map[taskId] ?: HttpTaskState(
                    taskId = taskId,
                    finalPath = info.finalFile.absolutePath,
                    partPath = info.partFile.absolutePath
                )
                map + (taskId to state.copy(state = "下载中", error = null))
            }
            jobs[taskId] = scope.launch { runDownload(taskId) }
        }
    }

    fun remove(taskId: Long, deleteFiles: Boolean = true) {
        val info = infos.remove(taskId) ?: return
        synchronized(info.lock) {
            info.gen.incrementAndGet()
            jobs.remove(taskId)?.let { oldJob ->
                runCatching { info.conn?.disconnect() }
                oldJob.cancel()
            }
            if (deleteFiles) {
                runCatching { info.partFile.delete() }
                runCatching { info.finalFile.delete() }
            }
            _states.update { it - taskId }
        }
    }

    fun stateFor(taskId: Long): HttpTaskState? = _states.value[taskId]

    /** 进程重启后，把已经下载完成的本地文件按准确路径重新挂到任务上。 */
    fun attachExisting(taskId: Long, file: File) {
        if (!file.isFile) return
        val len = file.length()
        val dir = file.parentFile ?: return
        val info = JobInfo(
            url = "",
            dir = dir,
            finalFile = file,
            partFile = File(dir, file.name + ".part"),
            total = len
        )
        infos[taskId] = info
        _states.update {
            it + (taskId to HttpTaskState(
                taskId = taskId,
                downloaded = len,
                total = len,
                speed = 0,
                state = "已完成",
                finalPath = file.absolutePath,
                partPath = ""
            ))
        }
    }

    /** 在下载目录里按任务名称找回已完成文件（支持 “名称 (1).ext” 这类重名后缀）。 */
    fun findCompletedFile(dir: File, taskName: String): File? {
        val name = sanitizeFileName(taskName)
        val exact = File(dir, name)
        if (exact.isFile) return exact
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        return dir.listFiles()?.firstOrNull { f ->
            f.isFile && f.name.matches(Regex("^${Regex.escape(base)} \\(\\d+\\)${Regex.escape(ext)}$"))
        }
    }

    /** 边下边播用：已完成返回最终文件，否则返回 .part 文件。 */
    fun fileFor(taskId: Long): File? {
        val info = infos[taskId] ?: return null
        val state = _states.value[taskId]
        return if (state?.state == "已完成" && info.finalFile.isFile) info.finalFile
        else info.partFile.takeIf { it.exists() }
    }

    // ------------------------------------------------------------------
    // 下载主流程
    // ------------------------------------------------------------------

    private suspend fun runDownload(taskId: Long) = withContext(Dispatchers.IO) {
        val info = infos[taskId] ?: return@withContext
        val gen = info.gen.incrementAndGet()
        var conn: HttpURLConnection? = null
        try {
            var existing = info.partFile.length()
            var total = info.total

            fun open(withRange: Boolean): HttpURLConnection {
                val c = URL(info.url).openConnection() as HttpURLConnection
                conn = c
                info.conn = c
                c.apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "SourceHub/0.2 (Android)")
                    if (withRange && existing > 0) {
                        setRequestProperty("Range", "bytes=$existing-")
                        if (info.etag.isNotBlank()) setRequestProperty("If-Range", info.etag)
                    }
                }
                return c
            }

            var code = open(existing > 0).responseCode

            // 416：本地偏移对不上远端。若本地已等于远端总长则视为完成，否则从头再来。
            if (code == 416) {
                val remoteTotal = parseContentRange(conn?.getHeaderField("Content-Range"))?.third ?: 0L
                if (remoteTotal > 0 && existing >= remoteTotal) {
                    finishCompleted(taskId, info, gen, remoteTotal)
                    return@withContext
                }
                runCatching { conn?.disconnect() }
                truncatePart(info)
                existing = 0
                code = open(false).responseCode
            }

            when (code) {
                206 -> {
                    val cr = conn?.getHeaderField("Content-Range")
                    val (start, _, remoteTotal) = parseContentRange(cr)
                    if (start != null && existing > 0 && start != existing) {
                        // 起点对不上：续传失效，截断后从头下载
                        runCatching { conn?.disconnect() }
                        truncatePart(info)
                        existing = 0
                        val retry = open(false)
                        code = retry.responseCode
                        if (code != 200) throw RuntimeException("HTTP $code")
                        total = retry.contentLengthLong.takeIf { it > 0 } ?: total
                        info.etag = firstNonBlank(retry.getHeaderField("ETag"), info.etag)
                    } else {
                        if (remoteTotal > 0) total = remoteTotal
                        info.etag = firstNonBlank(conn?.getHeaderField("ETag"), info.etag)
                    }
                }
                200 -> {
                    // 服务器不支持续传（或返回 200 忽略了 Range）：明确截断临时文件从头写
                    if (existing > 0) {
                        truncatePart(info)
                        existing = 0
                    }
                    total = conn?.contentLengthLong.takeIf { it != null && it > 0 } ?: total
                    info.etag = firstNonBlank(conn?.getHeaderField("ETag"), info.etag)
                }
                else -> throw RuntimeException("HTTP $code")
            }
            info.total = total

            var downloaded = existing
            var lastTime = System.currentTimeMillis()
            var lastBytes = downloaded
            publish(
                taskId, gen,
                HttpTaskState(
                    taskId = taskId, downloaded = downloaded, total = total, speed = 0,
                    state = "下载中", finalPath = info.finalFile.absolutePath,
                    partPath = info.partFile.absolutePath, etag = info.etag
                )
            )

            conn?.inputStream.use { input ->
                if (input == null) throw IOException("没有响应内容")
                RandomAccessFile(info.partFile, "rw").use { raf ->
                    raf.seek(downloaded)
                    val buf = ByteArray(64 * 1024)
                    while (isActive) {
                        val n = input.read(buf)
                        if (n < 0) break
                        raf.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastTime >= 400) {
                            val speed = (downloaded - lastBytes) * 1000 / (now - lastTime).coerceAtLeast(1)
                            lastTime = now
                            lastBytes = downloaded
                            publish(
                                taskId, gen,
                                HttpTaskState(
                                    taskId = taskId, downloaded = downloaded, total = total,
                                    speed = speed, state = "下载中",
                                    finalPath = info.finalFile.absolutePath,
                                    partPath = info.partFile.absolutePath, etag = info.etag
                                )
                            )
                        }
                    }
                }
            }
            if (!isActive) return@withContext
            finishCompleted(taskId, info, gen, total)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (infos[taskId]?.gen?.get() == gen) {
                publish(
                    taskId, gen,
                    HttpTaskState(
                        taskId = taskId,
                        downloaded = if (info.partFile.exists()) info.partFile.length() else 0L,
                        total = info.total,
                        speed = 0,
                        state = "失败",
                        finalPath = info.finalFile.absolutePath,
                        partPath = info.partFile.absolutePath,
                        etag = info.etag,
                        error = t.message ?: "下载失败"
                    )
                )
            }
        } finally {
            runCatching { conn?.disconnect() }
            info.conn = null
        }
    }

    /** 发布临时文件为最终文件：校验长度、检查 rename 结果，成功后才标记完成。 */
    private fun finishCompleted(
        taskId: Long,
        info: JobInfo,
        gen: Long,
        total: Long
    ) {
        val part = info.partFile
        if (!part.exists()) throw IOException("临时文件丢失")
        if (total > 0 && part.length() != total) {
            throw IOException("文件不完整：${part.length()}/$total")
        }
        val final = info.finalFile
        if (final.exists()) runCatching { final.delete() }
        val renamed = runCatching { part.renameTo(final) }.getOrDefault(false)
        if (!renamed || !final.isFile) throw IOException("文件发布失败")
        if (total > 0 && final.length() != total) throw IOException("最终文件长度不符")
        info.total = final.length()
        publish(
            taskId, gen,
            HttpTaskState(
                taskId = taskId,
                downloaded = final.length(),
                total = final.length(),
                speed = 0,
                state = "已完成",
                finalPath = final.absolutePath,
                partPath = "",
                etag = info.etag
            )
        )
    }

    private fun truncatePart(info: JobInfo) {
        runCatching {
            RandomAccessFile(info.partFile, "rw").use { it.setLength(0) }
        }.onFailure { runCatching { info.partFile.delete() } }
    }

    /** 仅当代次一致时才写状态表，旧运行/已删除任务不能复活。 */
    private fun publish(taskId: Long, gen: Long, state: HttpTaskState) {
        val info = infos[taskId] ?: return
        if (info.gen.get() != gen) return
        _states.update { it + (taskId to state) }
    }

    /** 解析 Content-Range：bytes start-end/total，返回 (start, end, total)。 */
    private fun parseContentRange(header: String?): Triple<Long?, Long?, Long> {
        if (header.isNullOrBlank()) return Triple(null, null, 0L)
        val spec = header.substringAfter("bytes", "").trim()
        val slash = spec.lastIndexOf('/')
        val total = if (slash >= 0) spec.substring(slash + 1).trim().toLongOrNull() ?: 0L else 0L
        val range = if (slash >= 0) spec.substring(0, slash).trim() else spec
        val dash = range.indexOf('-')
        if (dash < 0) return Triple(null, null, total)
        val start = range.substring(0, dash).trim().toLongOrNull()
        val end = range.substring(dash + 1).trim().toLongOrNull()
        return Triple(start, end, total)
    }

    private fun firstNonBlank(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }.orEmpty()

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim().trim('.')
        return cleaned.ifBlank { "download" }.take(120)
    }

    private fun fileNameFromUrl(url: String, taskId: Long): String {
        val path = runCatching { Uri.parse(url).lastPathSegment }.getOrNull().orEmpty()
        val decoded = runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
        return decoded.ifBlank { "download_$taskId" }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var file = File(dir, name)
        if (!file.exists() && !File(dir, name + ".part").exists()) return file
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (file.exists() || File(dir, file.name + ".part").exists()) {
            file = File(dir, "$base ($i)$ext")
            i++
        }
        return file
    }
}

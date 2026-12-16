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
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

data class HttpTaskState(
    val taskId: Long,
    val downloaded: Long = 0,
    val total: Long = 0,
    val speed: Long = 0,
    val state: String = "",
    val finalPath: String = "",
    val error: String? = null
)

internal fun defaultDownloadDir(context: Context): File {
    val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
    return File(base, "downloads").apply { mkdirs() }
}

internal object HttpDownloadEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private data class JobInfo(
        val url: String,
        val dir: File,
        val finalFile: File,
        val partFile: File
    )

    private val jobs = ConcurrentHashMap<Long, Job>()
    private val infos = ConcurrentHashMap<Long, JobInfo>()
    private val _states = MutableStateFlow<Map<Long, HttpTaskState>>(emptyMap())
    val states: StateFlow<Map<Long, HttpTaskState>> = _states.asStateFlow()

    fun start(taskId: Long, url: String, saveDir: File, requestedName: String? = null) {
        jobs.remove(taskId)?.cancel()
        val dir = saveDir.apply { mkdirs() }
        val name = sanitizeFileName(
            requestedName?.takeIf { it.isNotBlank() } ?: fileNameFromUrl(url, taskId)
        )
        val finalFile = uniqueFile(dir, name)
        val partFile = File(dir, finalFile.name + ".part")
        infos[taskId] = JobInfo(url, dir, finalFile, partFile)
        _states.update {
            it + (taskId to HttpTaskState(
                taskId = taskId,
                downloaded = partFile.length(),
                total = 0,
                speed = 0,
                state = "下载中",
                finalPath = finalFile.absolutePath
            ))
        }
        jobs[taskId] = scope.launch { runDownload(taskId) }
    }

    fun pause(taskId: Long) {
        jobs.remove(taskId)?.cancel()
        _states.update { map ->
            val state = map[taskId] ?: return@update map
            map + (taskId to state.copy(state = "已暂停", speed = 0))
        }
    }

    fun resume(taskId: Long) {
        val info = infos[taskId] ?: return
        if (jobs[taskId]?.isActive == true) return
        _states.update { map ->
            val state = map[taskId] ?: HttpTaskState(taskId, finalPath = info.finalFile.absolutePath)
            map + (taskId to state.copy(state = "下载中", error = null))
        }
        jobs[taskId] = scope.launch { runDownload(taskId) }
    }

    fun remove(taskId: Long, deleteFiles: Boolean = true) {
        jobs.remove(taskId)?.cancel()
        val info = infos.remove(taskId)
        if (deleteFiles && info != null) {
            runCatching { info.partFile.delete() }
            runCatching { info.finalFile.delete() }
        }
        _states.update { it - taskId }
    }

    fun stateFor(taskId: Long): HttpTaskState? = _states.value[taskId]

    /** 进程重启后，把已经下载完成的本地文件重新挂到任务上，供边下边播使用。 */
    fun attachExisting(taskId: Long, file: File) {
        if (!file.isFile) return
        val len = file.length()
        val dir = file.parentFile ?: return
        infos[taskId] = JobInfo(url = "", dir = dir, finalFile = file, partFile = File(dir, file.name + ".part"))
        _states.update {
            it + (taskId to HttpTaskState(
                taskId = taskId,
                downloaded = len,
                total = len,
                speed = 0,
                state = "已完成",
                finalPath = file.absolutePath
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

    private suspend fun runDownload(taskId: Long) = withContext(Dispatchers.IO) {
        val info = infos[taskId] ?: return@withContext
        var conn: HttpURLConnection? = null
        try {
            var existing = info.partFile.length()
            conn = (URL(info.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 30000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "SourceHub/0.2 (Android)")
                if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
            }
            val code = conn.responseCode
            if (code != 200 && code != 206) throw RuntimeException("HTTP $code")
            var downloaded = existing
            val total: Long
            if (code == 206) {
                val contentRange = conn.getHeaderField("Content-Range")
                total = contentRange?.substringAfterLast('/')?.toLongOrNull() ?: 0L
            } else {
                // 服务器不支持续传：从头开始
                if (existing > 0) {
                    runCatching { info.partFile.delete() }
                    existing = 0
                    downloaded = 0
                }
                total = conn.contentLengthLong.takeIf { it > 0 } ?: 0L
            }
            var lastTime = System.currentTimeMillis()
            var lastBytes = downloaded
            _states.update {
                it + (taskId to HttpTaskState(
                    taskId = taskId,
                    downloaded = downloaded,
                    total = total,
                    speed = 0,
                    state = "下载中",
                    finalPath = info.finalFile.absolutePath
                ))
            }
            conn.inputStream.use { input ->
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
                            _states.update {
                                it + (taskId to HttpTaskState(
                                    taskId = taskId,
                                    downloaded = downloaded,
                                    total = total,
                                    speed = speed,
                                    state = "下载中",
                                    finalPath = info.finalFile.absolutePath
                                ))
                            }
                        }
                    }
                }
            }
            if (!isActive) return@withContext
            if (info.partFile.exists()) {
                if (info.finalFile.exists()) info.finalFile.delete()
                info.partFile.renameTo(info.finalFile)
            }
            _states.update {
                it + (taskId to HttpTaskState(
                    taskId = taskId,
                    downloaded = downloaded,
                    total = total.takeIf { t -> t > 0 } ?: downloaded,
                    speed = 0,
                    state = "已完成",
                    finalPath = info.finalFile.absolutePath
                ))
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            _states.update {
                it + (taskId to HttpTaskState(
                    taskId = taskId,
                    downloaded = info.partFile.length(),
                    total = 0,
                    speed = 0,
                    state = "失败",
                    finalPath = info.finalFile.absolutePath,
                    error = t.message ?: "下载失败"
                ))
            }
        } finally {
            conn?.disconnect()
        }
    }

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
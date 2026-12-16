package com.example.sourcehub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

internal fun copyToClipboard(context: Context, text: String, toastText: String = "已复制到剪贴板") {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    manager?.setPrimaryClip(ClipData.newPlainText("SourceHub", text))
    Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
}

internal fun readClipboard(context: Context): String? {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = manager.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).text?.toString()?.trim()?.takeIf { it.isNotBlank() }
}

internal fun openExternalLink(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
    }
}

internal fun openStreamPlayer(context: Context, url: String, fileName: String) {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    val mime = when (ext) {
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "flv", "ts", "m3u8" -> "video/*"
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus" -> "audio/*"
        else -> "*/*"
    }
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(url), mime)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "选择播放器").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        Toast.makeText(context, "没有可用的播放器", Toast.LENGTH_LONG).show()
    }
}
package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val mediaMarkup = Regex("""!\[[^\]\r\n]*\]\(qifei-media://[^)\r\n]*\)""")
private val fence = Regex("(?m)^ *```[^\n]*")
private val listPrefix = Regex("""(?m)^[ \t]*(?:(?:(?:- )?\[[ xX]?\]|[-*]|\d+\.|#+|>+)(?:[ \t]+|$))++""")
private val link = Regex("""\[([^\]\n]+)\]\(https?://[^)\n]+\)""")
private val syntax = Regex("""#{2,}|>{2,}|\*+|~~|`+|==|---""")

fun stripMediaAndMarkdownForPlainText(text: String): String {
    val body = listPrefix.replace(fence.replace(mediaMarkup.replace(text, ""), ""), "")
    return syntax.replace(link.replace(body, "$1"), "")
}

fun countMeaningfulThoughtChars(text: String) =
    stripMediaAndMarkdownForPlainText(text).count { !it.isWhitespace() }

enum class NoteMediaKind(val label: String) { IMAGE("图片"), VIDEO("视频"), AUDIO("语音") }

data class NoteMediaItem(val kind: NoteMediaKind, val fileName: String, val durationLabel: String, val rawToken: String)

object NoteMediaToken {
    private val uri = Regex("""qifei-media://(image|video|audio)/([a-zA-Z0-9._-]+)""")
    private val token = Regex("""!\[([^\]\r\n]*)\]\(([^)\r\n]+)\)""")
    private val duration = Regex("""\d{2,}:[0-5]\d""")

    fun parseUri(value: String): Pair<NoteMediaKind, String>? {
        val (type, name) = uri.matchEntire(value)?.destructured ?: return null
        if (name == "." || ".." in name) return null
        return NoteMediaKind.valueOf(type.uppercase()) to name
    }

    fun parse(line: String): NoteMediaItem? {
        val (label, address) = token.matchEntire(line)?.destructured ?: return null
        val (kind, name) = parseUri(address) ?: return null
        val time = label.substringAfterLast('|', "").takeIf(duration::matches).orEmpty()
        return NoteMediaItem(kind, name, time, line)
    }
}

fun mediaTime(ms: Long) = String.format(Locale.US, "%02d:%02d", ms / 60000, ms / 1000 % 60)

data class NoteMediaAttachment(val kind: NoteMediaKind, val fileName: String, val durationMs: Long = 0) {
    val markdown: String get() {
        val time = if (durationMs > 0) "|" + mediaTime(durationMs) else ""
        return "![${kind.label}$time](qifei-media://${kind.name.lowercase()}/$fileName)"
    }
}

class NoteMediaStore(private val context: Context) {
    private val directory = File(context.filesDir, "qifei_note_media")

    fun resolveFile(mediaUri: String): File? =
        NoteMediaToken.parseUri(mediaUri)?.let { File(directory, it.second) }

    fun contentUriFor(file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    fun thumbnailFileFor(videoFile: File) = File(directory, "${videoFile.nameWithoutExtension}.thumb.jpg")

    suspend fun importImage(uri: Uri) = importVisual(uri, NoteMediaKind.IMAGE, 15)
    suspend fun importVideo(uri: Uri) = importVisual(uri, NoteMediaKind.VIDEO, 50)

    private suspend fun importVisual(uri: Uri, kind: NoteMediaKind, limitMb: Int): NoteMediaAttachment? =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            try {
                val extension = when (resolver.getType(uri)) {
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    "video/webm" -> "webm"
                    "video/quicktime" -> "mov"
                    else -> if (kind == NoteMediaKind.IMAGE) "jpg" else "mp4"
                }
                val file = File(directory, "${UUID.randomUUID()}.$extension")
                val input = resolver.openInputStream(uri) ?: return@withContext null
                val copied = input.use {
                    writeFile(file) { output ->
                        val buffer = ByteArray(32768)
                        var total = 0
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            total += size
                            if (total > limitMb * 1024 * 1024) return@writeFile false
                            output.write(buffer, 0, size)
                        }
                        total > 0
                    }
                }
                if (!copied) return@withContext null
                var duration = 0L
                if (kind == NoteMediaKind.VIDEO) {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(file.absolutePath)
                        duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull() ?: 0L
                        val thumbnail = if (android.os.Build.VERSION.SDK_INT >= 27)
                            retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 960, 540)
                        else retriever.getFrameAtTime(0)
                        thumbnail?.let { frame ->
                            writeFile(thumbnailFileFor(file)) { frame.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                            frame.recycle()
                        }
                    } catch (_: RuntimeException) {
                        // 系统解码器不支持时仍可交给外部播放器。
                    } finally {
                        retriever.release()
                    }
                }
                NoteMediaAttachment(kind, file.name, duration)
            } catch (_: SecurityException) {
                null
            } catch (_: IOException) {
                null
            }
        }

    suspend fun saveVoiceBytes(bytes: ByteArray, durationMs: Long): NoteMediaAttachment? = withContext(Dispatchers.IO) {
        val file = File(directory, "${UUID.randomUUID()}.m4a")
        if (bytes.isNotEmpty() && writeFile(file) { it.write(bytes); true })
            NoteMediaAttachment(NoteMediaKind.AUDIO, file.name, durationMs)
        else null
    }

    private inline fun writeFile(file: File, write: (java.io.OutputStream) -> Boolean): Boolean {
        directory.mkdirs()
        var complete = false
        return try {
            complete = file.outputStream().use(write)
            complete
        } catch (_: IOException) {
            false
        } finally {
            if (!complete) file.delete()
        }
    }
}

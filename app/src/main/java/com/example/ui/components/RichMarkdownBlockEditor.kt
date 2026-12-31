package com.example.ui.components

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.SystemClock
import android.view.inputmethod.InputConnectionWrapper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import com.example.data.*
import com.example.ui.components.MarkdownBlock.*
import com.example.ui.theme.LocalQiFeiColors
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val ids = AtomicLong()

sealed class MarkdownBlock(val id: Long, val text: String = "", val prefix: String = "") {
    class Paragraph(id: Long, text: String) : MarkdownBlock(id, text)
    class Heading(id: Long, val level: Int, text: String) : MarkdownBlock(id, text, "#".repeat(level) + " ")
    class Todo(id: Long, val checked: Boolean, text: String, marker: String = if (checked) "- [x] " else "- [ ] ") :
        MarkdownBlock(id, text, marker)
    class Bullet(id: Long, text: String, marker: String = "- ") : MarkdownBlock(id, text, marker)
    class Numbered(id: Long, val number: Int, text: String, marker: String = "$number. ") : MarkdownBlock(id, text, marker)
    class Quote(id: Long, text: String) : MarkdownBlock(id, text, "> ")
    class CodeBlock(id: Long, val language: String, val code: String, val compact: Boolean = false) :
        MarkdownBlock(id, code)
    class Divider(id: Long) : MarkdownBlock(id)
    class Media(id: Long, val item: NoteMediaItem) : MarkdownBlock(id) {
        val kind get() = item.kind
        val fileName get() = item.fileName
        val durationLabel get() = item.durationLabel
    }

    val editable get() = this !is Divider && this !is Media
    fun markdown() = when (this) {
        is CodeBlock -> "```$language\n" + (if (compact) "" else "$code\n") + "```"
        is Media -> item.rawToken
        is Divider -> "---"
        else -> prefix + text
    }
}

private val marker = Regex("""^(#{1,3}|>|[ \t]*(?:- )?\[[ xX]?\]|[-*]|\d{1,9}\.) """)
private fun parseLine(line: String, id: Long): MarkdownBlock {
    if (line == "---") return Divider(id)
    NoteMediaToken.parse(line)?.let { return Media(id, it) }
    val prefix = marker.find(line)?.value ?: return Paragraph(id, line)
    val text = line.drop(prefix.length)
    return when {
        '[' in prefix -> Todo(id, 'x' in prefix.lowercase(), text, prefix)
        prefix.startsWith('#') -> Heading(id, prefix.length - 1, text)
        prefix.startsWith('>') -> Quote(id, text)
        prefix.first().isDigit() -> Numbered(id, prefix.dropLast(2).toInt(), text, prefix)
        else -> Bullet(id, text, prefix)
    }
}

fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> = buildList {
    val lines = markdown.split('\n')
    var i = 0
    while (i < lines.size) {
        val id = ids.incrementAndGet()
        val line = lines[i++]
        if (line.startsWith("```")) {
            val end = (i until lines.size).firstOrNull { lines[it] == "```" }
            if (end != null) {
                add(CodeBlock(id, line.drop(3), lines.subList(i, end).joinToString("\n"), end == i))
                i = end + 1
                continue
            }
        }
        add(parseLine(line, id))
    }
}

fun serializeMarkdownBlocks(blocks: List<MarkdownBlock>) = blocks.joinToString("\n") { it.markdown() }

private val inlinePattern = Regex("""(\*\*|~~|==|`|\*)(.+?)\1|\[([^\]\n]+)\]\(https?://[^)\n]+\)""")
private val faint = SpanStyle(color = Color(0x888B9793), fontSize = 11.sp)
private val highlight = Color(0x66FFC34A)

fun buildInlineMarkdownAnnotatedString(
    text: String, editing: Boolean = false, highlightBlanks: Boolean = false
): AnnotatedString = buildAnnotatedString {
    var from = 0
    for (match in inlinePattern.findAll(text)) {
        append(text, from, match.range.first)
        val inner = match.groups[2] ?: match.groups[3]!!
        val style = when (match.groupValues[1]) {
            "**" -> SpanStyle(fontWeight = FontWeight.Bold)
            "*" -> SpanStyle(fontStyle = FontStyle.Italic)
            "~~" -> SpanStyle(textDecoration = TextDecoration.LineThrough, color = Color(0xFF84918E))
            "`" -> SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0x22839591))
            "==" -> SpanStyle(background = highlight)
            else -> SpanStyle(color = Color(0xFF299985), textDecoration = TextDecoration.Underline)
        }
        from = match.range.last + 1
        if (editing) withStyle(faint) { append(text, match.range.first, inner.range.first) }
        withStyle(style) { append(inner.value) }
        if (editing) withStyle(faint) { append(text, inner.range.last + 1, from) }
    }
    append(text, from, text.length)
    if (highlightBlanks) {
        Regex("【___】|___").findAll(toAnnotatedString().text).forEach {
            addStyle(SpanStyle(background = highlight, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
        }
    }
}

class InlineMarkdownVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(
        buildInlineMarkdownAnnotatedString(text.text, editing = true), OffsetMapping.Identity
    )
}

// 同一时间只播放一条语音。播放器由卡片持有，离开页面或切换卡片时释放。
private var playingCard by mutableStateOf<Long?>(null)

@Composable
private fun AudioCard(block: Media, file: File, editable: Boolean) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var player by remember(file) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    if (playingCard == block.id) {
        DisposableEffect(file) {
            val audio = MediaPlayer()
            fun failed() {
                playingCard = null
                Toast.makeText(context, "无法播放这条语音", Toast.LENGTH_SHORT).show()
            }
            audio.setOnErrorListener { _, _, _ -> failed(); true }
            audio.setOnCompletionListener { playingCard = null }
            audio.setOnPreparedListener {
                player = it
                duration = it.duration
                it.start()
                playing = true
            }
            try {
                audio.setDataSource(file.absolutePath)
                audio.prepareAsync()
            } catch (_: IOException) {
                failed()
            }
            onDispose {
                audio.release()
                player = null
                playing = false
                position = 0
                if (playingCard == block.id) playingCard = null
            }
        }
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { playingCard = null }
        LaunchedEffect(playing) {
            while (playing) {
                position = player?.currentPosition ?: 0
                delay(250)
            }
        }
    }
    Row(Modifier.fillMaxWidth().background(colors.surfaceContainer).padding(10.dp)
        .padding(end = if (editable) 32.dp else 0.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledIconButton({
            val active = player
            if (active == null) playingCard = block.id
            else {
                if (playing) active.pause() else active.start()
                playing = !playing
            }
        }) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "暂停语音" else "播放语音")
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("语音记录", style = MaterialTheme.typography.labelLarge)
            LinearProgressIndicator(progress = { position.toFloat() / duration.coerceAtLeast(1) }, Modifier.fillMaxWidth())
        }
        val total = if (duration > 0) mediaTime(duration.toLong()) else block.durationLabel.ifEmpty { "--:--" }
        Text("${mediaTime(position.toLong())} / $total", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun MediaCard(block: Media, remove: (() -> Unit)?) {
    val context = LocalContext.current
    val store = remember(context) { NoteMediaStore(context) }
    val file = remember(block) {
        store.resolveFile("qifei-media://${block.kind.name.lowercase()}/${block.fileName}")?.takeIf { it.isFile }
    }
    var zoom by remember { mutableStateOf(false) }
    val label = block.kind.label
    val shade = Color.Black.copy(alpha = .54f)
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        when {
            file == null -> Text("本机${label}未找到，可能来自跨设备备份", Modifier.padding(16.dp).padding(end = 32.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            block.kind == NoteMediaKind.AUDIO -> AudioCard(block, file, remove != null)
            block.kind == NoteMediaKind.IMAGE -> {
                AsyncImage(file, "查看大图", Modifier.fillMaxWidth().heightIn(min = 90.dp, max = 260.dp)
                    .clickable { zoom = true }, contentScale = ContentScale.Fit)
                if (zoom) Dialog({ zoom = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                    var scale by remember { mutableFloatStateOf(1f) }
                    var offset by remember { mutableStateOf(Offset.Zero) }
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        AsyncImage(file, "大图", Modifier.fillMaxSize().pointerInput(file) {
                            detectTransformGestures { _, pan, factor, _ ->
                                scale = (scale * factor).coerceIn(1f, 6f)
                                val dx = size.width * (scale - 1) / 2
                                val dy = size.height * (scale - 1) / 2
                                offset = Offset((offset.x + pan.x).coerceIn(-dx, dx), (offset.y + pan.y).coerceIn(-dy, dy))
                            }
                        }.graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        })
                        IconButton({ zoom = false }, Modifier.align(Alignment.TopEnd)) {
                            Icon(Icons.Default.Close, "关闭大图", tint = Color.White)
                        }
                    }
                }
            }
            else -> Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).background(Color(0xFF172624)).clickable {
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(store.contentUriFor(file), "video/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    context.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "本机没有可播放视频的应用", Toast.LENGTH_SHORT).show()
                }
            }) {
                AsyncImage(store.thumbnailFileFor(file), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                Icon(Icons.Default.PlayArrow, "播放视频", Modifier.align(Alignment.Center).background(shade, CircleShape)
                    .size(52.dp).padding(10.dp), tint = Color.White)
                if (block.durationLabel.isNotEmpty()) Text(block.durationLabel, Modifier.align(Alignment.BottomEnd)
                    .padding(10.dp).background(shade, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                    color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (remove != null) IconButton(remove, Modifier.align(Alignment.TopEnd).padding(6.dp)
            .size(30.dp).background(shade, CircleShape)) {
            Icon(Icons.Default.Close, "移除$label", Modifier.size(16.dp), tint = Color.White)
        }
    }
}

@Composable
private fun BlockRow(
    block: MarkdownBlock, number: Int, action: (() -> Unit)? = null,
    base: TextStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
    content: @Composable (TextStyle) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val jade = LocalQiFeiColors.current.jadePositive
    when (block) {
        is Divider -> HorizontalDivider(Modifier.padding(vertical = 12.dp))
        is Media -> MediaCard(block, action)
        else -> {
            val background = when (block) {
                is CodeBlock -> Modifier.background(colors.surfaceContainerHigh, RoundedCornerShape(10.dp)).padding(12.dp)
                is Quote -> Modifier.background(jade.copy(alpha = .07f), RoundedCornerShape(8.dp)).padding(8.dp)
                else -> Modifier
            }
            val style = when (block) {
                is Heading -> base.copy(fontSize = when (block.level) { 1 -> 22.sp; 2 -> 19.sp; else -> 17.sp },
                    lineHeight = 30.sp, fontWeight = if (block.level == 1) FontWeight.Bold else FontWeight.SemiBold)
                is CodeBlock -> base.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                is Todo -> if (block.checked) base.copy(color = colors.onSurfaceVariant,
                    textDecoration = TextDecoration.LineThrough) else base
                else -> base
            }
            Row(Modifier.fillMaxWidth().then(background).height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (block) {
                    is Quote -> Spacer(Modifier.width(3.dp).fillMaxHeight().background(jade, CircleShape))
                    is Todo -> Checkbox(block.checked, action?.let { { _ -> it() } }, Modifier.size(28.dp))
                    is Bullet -> Text("•", color = jade, fontSize = 21.sp)
                    is Numbered -> Text("$number.", color = jade, style = base)
                    else -> Unit
                }
                Box(Modifier.weight(1f)) { content(style.copy(color = style.color.takeIf { it != Color.Unspecified } ?: colors.onSurface)) }
            }
        }
    }
}

@Composable
fun RichMarkdownViewer(
    markdown: String, modifier: Modifier = Modifier, highlightBlanks: Boolean = false,
    maxLines: Int = Int.MAX_VALUE, style: TextStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        var number = 0
        for (block in blocks.subList(0, minOf(maxLines, blocks.size))) {
            number = if (block is Numbered) (if (number > 0) number + 1 else block.number) else 0
            key(block.id) {
                BlockRow(block, number, base = style) { textStyle ->
                    val rich = remember(block, highlightBlanks) {
                        if (block is CodeBlock) AnnotatedString(block.code)
                        else buildInlineMarkdownAnnotatedString(block.text, highlightBlanks = highlightBlanks)
                    }
                    Text(rich, style = textStyle, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// 非焦点文字仍能直接点到任意字符。聚焦后恢复原文和一对一的光标映射。
private val readingTransformation = VisualTransformation { source ->
    val clean = buildInlineMarkdownAnnotatedString(source.text)
    if (clean.length == source.length) TransformedText(clean, OffsetMapping.Identity)
    else {
        val offsets = IntArray(source.length + 1)
        val positions = IntArray(clean.length + 1)
        var visible = 0
        var index = 0
        fun advance(end: Int, show: Boolean) {
            while (index < end) {
                if (show) positions[visible++] = index
                offsets[++index] = visible
            }
        }
        for (match in inlinePattern.findAll(source.text)) {
            val inner = match.groups[2] ?: match.groups[3]!!
            advance(match.range.first, true)
            advance(inner.range.first, false)
            advance(inner.range.last + 1, true)
            advance(match.range.last + 1, false)
        }
        advance(source.length, true)
        positions[visible] = source.length
        TransformedText(clean, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = offsets[offset]
            override fun transformedToOriginal(offset: Int) = positions[offset]
        })
    }
}

private fun MarkdownBlock.withText(value: String): MarkdownBlock = when (this) {
    is CodeBlock -> CodeBlock(id, language, value)
    is Paragraph -> Paragraph(id, value)
    is Todo -> Todo(id, checked, value, prefix)
    is Heading -> Heading(id, level, value)
    is Quote -> Quote(id, value)
    is Numbered -> Numbered(id, number, value, prefix)
    is Bullet -> Bullet(id, value, prefix)
    else -> error("媒体和分割线不接受文字输入")
}

private class EditorDocument(
    initial: String, val limit: Int?, val change: (String) -> Unit, val overflow: () -> Unit
) {
    var source = initial
    var blocks by mutableStateOf(parseMarkdownBlocks(initial).let { parsed ->
        if (parsed.any { it.editable }) parsed else parsed + Paragraph(ids.incrementAndGet(), "")
    })
    var focused by mutableStateOf<Long?>(null)
    var request by mutableStateOf<Long?>(null)
    val active get() = request ?: focused ?: blocks.last { it.editable }.id
    var field by mutableStateOf(TextFieldValue(blocks.last { it.editable }.text))

    fun focus(block: MarkdownBlock) {
        if (block.id != active || field.text != block.text) field = TextFieldValue(block.text, TextRange(block.text.length))
        focused = block.id
        request = null
    }

    private fun replace(
        index: Int, parts: List<MarkdownBlock>, next: TextFieldValue? = null, move: Boolean = false, count: Int = 1
    ) {
        val updated = blocks.toMutableList()
        updated.subList(index, index + count).clear()
        updated.addAll(index, parts)
        val result = serializeMarkdownBlocks(updated)
        if (limit != null && result.length > limit) {
            overflow()
            return
        }
        blocks = updated
        if (next != null) field = next
        if (move) request = parts.last().id
        if (source != result) {
            source = result
            change(result)
        }
    }

    fun toggle(index: Int, task: Todo) {
        val indent = task.prefix.takeWhile { it.isWhitespace() }
        val marker = if (task.checked) "- [ ] " else "- [x] "
        replace(index, listOf(Todo(task.id, !task.checked, task.text, indent + marker)))
    }

    fun remove(index: Int) = replace(index, emptyList())

    fun backspace(): Boolean {
        if (field.selection != TextRange.Zero) return false
        val index = blocks.indexOfFirst { it.id == active }
        val current = blocks[index]
        if (current is CodeBlock && current.text.isNotEmpty()) return false
        if (current !is Paragraph) {
            replace(index, listOf(Paragraph(current.id, current.text)))
        } else {
            val previous = blocks.getOrNull(index - 1) ?: return false
            if (!previous.editable) {
                remove(index - 1)
                return true
            }
            val merged = previous.withText(previous.text + current.text)
            replace(index - 1, listOf(merged), TextFieldValue(merged.text, TextRange(previous.text.length)),
                move = true, count = 2)
        }
        return true
    }

    fun input(block: MarkdownBlock, value: TextFieldValue) {
        // 多行粘贴替换整块时，离开焦点的旧输入框还会提交一次原文。
        val index = blocks.indexOf(block)
        if (index < 0) return
        if (value.text == block.text) {
            field = value
            return
        }
        val room = limit?.let { (it - source.length + block.text.length).coerceAtLeast(0) }
        val incoming = if (room != null && value.text.length > room) {
            // 粘贴超长文字时，保留光标右侧原有的文字。
            val end = value.selection.end
            val start = (end - (value.text.length - room)).coerceAtLeast(0)
            value.copy(text = value.text.removeRange(start, end), selection = TextRange(start))
        } else value
        val text = incoming.text
        if (block is CodeBlock) {
            replace(index, listOf(block.withText(text)), incoming)
            return
        }
        if ('\n' !in text) {
            val typed = when {
                block is Paragraph && text != "---" -> parseLine(text, block.id)
                block is Bullet && text.startsWith('[') -> parseLine(block.prefix + text, block.id)
                else -> block.withText(text)
            }
            if (typed is Media) {
                replace(index, listOf(typed, Paragraph(ids.incrementAndGet(), "")), TextFieldValue(), true)
                return
            }
            val removed = text.length - typed.text.length
            val actual = if (typed is Todo && block !is Todo) Todo(block.id, typed.checked, typed.text) else typed
            replace(index, listOf(actual), if (removed == 0) incoming else
                TextFieldValue(actual.text, TextRange((incoming.selection.end - removed).coerceAtLeast(0))))
            return
        }
        val first = text.substringBefore('\n')
        val rest = text.substringAfter('\n')
        val enter = first + rest == block.text
        if (enter && block.text.isBlank() && block !is Paragraph) {
            replace(index, listOf(Paragraph(block.id, "")), TextFieldValue())
            return
        }
        if (enter && block is Paragraph && first.startsWith("```")) {
            replace(index, listOf(CodeBlock(block.id, first.drop(3), rest)), TextFieldValue(rest))
            return
        }
        val parts = if (!enter && block is Paragraph) {
            parseMarkdownBlocks(text).toMutableList()
        } else {
            val head = if (block is Paragraph) parseLine(first, block.id) else block.withText(first)
            val result = mutableListOf(head)
            val id = ids.incrementAndGet()
            if (!enter) result.addAll(parseMarkdownBlocks(rest))
            else result.add(when (block) {
                is Todo -> Todo(id, false, rest)
                is Bullet -> Bullet(id, rest, block.prefix)
                is Numbered -> Numbered(id, block.number + 1, rest)
                else -> Paragraph(id, rest)
            })
            result
        }
        if (!parts.last().editable) parts.add(Paragraph(ids.incrementAndGet(), ""))
        val last = parts.last().text
        val cursor = (last.length - (text.length - incoming.selection.end)).coerceIn(0, last.length)
        replace(index, parts, TextFieldValue(last, TextRange(cursor)), move = true)
    }

    fun insertParagraph(index: Int) {
        replace(index, listOf(Paragraph(ids.incrementAndGet(), "")), TextFieldValue(), move = true, count = 0)
    }

    fun insert(extra: MarkdownBlock) {
        val index = blocks.indexOfFirst { it.id == active }
        val current = blocks[index]
        val parts = buildList {
            if (current !is Paragraph || current.text.isNotEmpty()) add(current)
            add(extra)
            add(Paragraph(ids.incrementAndGet(), ""))
        }
        replace(index, parts, TextFieldValue(), move = true)
    }

    fun format(command: String) {
        val index = blocks.indexOfFirst { it.id == active }
        val block = blocks[index]
        val text = block.text
        val id = block.id
        val selection = if (field.text == text) field.selection else TextRange(text.length)
        if (block is CodeBlock && command == "正文") {
            insertParagraph(index + 1)
            return
        }
        val next = when (command) {
            "待办" -> {
                if (text.isNotEmpty()) {
                    replace(index, listOf(block, Todo(ids.incrementAndGet(), false, "")), TextFieldValue(), true)
                    return
                }
                Todo(id, false, "")
            }
            "H1", "H2", "H3" -> Heading(id, command.last().digitToInt(), text)
            "列表" -> Bullet(id, text)
            "编号" -> Numbered(id, 1, text)
            "引用" -> Quote(id, text)
            "代码块" -> CodeBlock(id, "", text)
            "分割线" -> return insert(Divider(ids.incrementAndGet()))
            "正文" -> Paragraph(id, text)
            else -> {
                val wrapped = text.replaceRange(selection.min, selection.max,
                    command + text.substring(selection.min, selection.max) + command)
                val caret = TextRange(selection.min + command.length, selection.max + command.length)
                replace(index, listOf(block.withText(wrapped)), TextFieldValue(wrapped, caret), true)
                return
            }
        }
        replace(index, listOf(next), TextFieldValue(text, selection), true)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun RichMarkdownBlockEditor(
    value: String, onValueChange: (String) -> Unit, activeFieldTestTag: String,
    modifier: Modifier = Modifier, maxLength: Int? = null, placeholder: String = "开始写点什么…",
    fullPage: Boolean = false, header: @Composable () -> Unit = {}, panel: @Composable () -> Unit = {},
    memoPanel: ((String) -> Unit)? = null, voiceEnabled: Boolean = true, onRecording: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val change by rememberUpdatedState(onValueChange)
    var document by remember { mutableStateOf(EditorDocument(value, maxLength, { change(it) }) {
        Toast.makeText(context, "内容最多 $maxLength 字，含排版和媒体标记", Toast.LENGTH_SHORT).show()
    }) }
    if (document.source != value) {
        document = EditorDocument(value, maxLength, document.change, document.overflow)
    }
    val doc = document
    val colors = MaterialTheme.colorScheme
    val editing = remember { InlineMarkdownVisualTransformation() }
    Column(modifier.fillMaxWidth()) {
        val area = if (fullPage) Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)
            else Modifier.heightIn(min = 128.dp, max = 280.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)
        Column(area.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            header()
            // 手机输入法直接删除光标前的文字，不一定发送退格按键。
            val keyboard = remember(doc) {
                PlatformTextInputInterceptor { request, next ->
                    next.startInputMethod { info ->
                        object : InputConnectionWrapper(request.createInputConnection(info), false) {
                            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
                                (beforeLength == 1 && afterLength == 0 && doc.backspace()) ||
                                    super.deleteSurroundingText(beforeLength, afterLength)

                            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
                                (beforeLength == 1 && afterLength == 0 && doc.backspace()) ||
                                    super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
                        }
                    }
                }
            }
            InterceptPlatformTextInput(keyboard) {
                var number = 0
                doc.blocks.forEachIndexed { index, block ->
                    number = if (block is Numbered) (if (number > 0) number + 1 else block.number) else 0
                    key(block.id) {
                        BlockRow(block, number, action = {
                            if (block is Todo) doc.toggle(index, block) else doc.remove(index)
                        }) { style ->
                            val requester = remember { FocusRequester() }
                            val focused = doc.focused == block.id
                            val active = doc.active == block.id
                            if (doc.request == block.id) LaunchedEffect(block.id) {
                                requester.requestFocus()
                                doc.request = null
                            }
                            val field = if (active && doc.field.text == block.text) doc.field else TextFieldValue(block.text)
                            BasicTextField(field, { doc.input(block, it) },
                                Modifier.fillMaxWidth().heightIn(min = 28.dp)
                                    .then(if (active) Modifier.testTag(activeFieldTestTag) else Modifier)
                                    .focusRequester(requester).onFocusChanged {
                                        if (it.isFocused) doc.focus(block)
                                        else if (doc.focused == block.id) doc.focused = null
                                    }.onPreviewKeyEvent {
                                        it.key == Key.Backspace && it.type == KeyEventType.KeyDown && doc.backspace()
                                    },
                                textStyle = style, cursorBrush = SolidColor(colors.primary),
                                visualTransformation = when {
                                    block is CodeBlock -> VisualTransformation.None
                                    focused -> editing
                                    else -> readingTransformation
                                },
                                decorationBox = { inner ->
                                    Box {
                                        if (value.isEmpty() && block is Paragraph) Text(placeholder, style = style,
                                            color = colors.onSurfaceVariant.copy(alpha = .7f))
                                        inner()
                                    }
                                })
                        }
                    }
                }
            }
            Spacer(Modifier.fillMaxWidth().height(if (fullPage) 96.dp else 24.dp).clickable(
                interactionSource = null, indication = null
            ) {
                val last = doc.blocks.last()
                if (last is CodeBlock || !last.editable) {
                    doc.insertParagraph(doc.blocks.size)
                } else doc.request = last.id
            })
        }
        panel()
        EditorToolbar(doc, memoPanel, voiceEnabled, onRecording)
    }
}

private val formats = listOf("正文" to "正文", "H1" to "H1", "H2" to "H2", "H3" to "H3",
    "B 加粗" to "**", "I 斜体" to "*", "S 删除线" to "~~", "高亮" to "==", "行内代码" to "`",
    "列表" to "列表", "编号" to "编号", "引用" to "引用", "代码块" to "代码块", "分割线" to "分割线")

@Composable
private fun EditorToolbar(
    doc: EditorDocument, memoPanel: ((String) -> Unit)?, voiceEnabled: Boolean, onRecording: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { NoteMediaStore(context) }
    var expanded by remember { mutableStateOf(false) }
    fun notify(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    fun attach(result: NoteMediaAttachment?, error: String) {
        if (result == null) notify(error)
        else doc.insert(Media(ids.incrementAndGet(), NoteMediaToken.parse(result.markdown)!!))
    }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { attach(store.importImage(uri), "图片导入失败，请选择能读取且不超过 15 MB 的图片") }
    }
    val video = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { attach(store.importVideo(uri), "视频导入失败，请选择能读取且不超过 50 MB 的视频") }
    }

    val recorder = remember(context) { VoiceRecorderHelper(context) }
    var start by remember { mutableLongStateOf(0L) }
    fun cancel() {
        recorder.stopAndDiscard()
        start = 0L
        onRecording(false)
    }
    DisposableEffect(recorder) { onDispose { if (start != 0L) cancel() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (start != 0L) cancel() }
    fun record() {
        playingCard = null
        if (recorder.startRecording()) {
            start = SystemClock.elapsedRealtime()
            onRecording(true)
        } else notify("无法录音，请检查麦克风")
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) record() else notify("插入语音需要麦克风权限")
    }
    HorizontalDivider(color = LocalQiFeiColors.current.borderSubtle)
    if (start != 0L) {
        var elapsed by remember { mutableLongStateOf(0L) }
        LaunchedEffect(start) {
            while (true) {
                elapsed = SystemClock.elapsedRealtime() - start
                delay(250)
            }
        }
        val pulse = rememberInfiniteTransition(label = "录音").animateFloat(.35f, 1f,
            infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "红点")
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(9.dp).graphicsLayer { alpha = pulse.value }.background(Color(0xFFE55348), CircleShape))
            Text(mediaTime(elapsed), Modifier.padding(start = 8.dp).weight(1f))
            TextButton({
                val duration = SystemClock.elapsedRealtime() - start
                val bytes = recorder.stopAndReadBytes()
                start = 0
                onRecording(false)
                if (bytes == null) notify("未录到有效语音")
                else scope.launch { attach(store.saveVoiceBytes(bytes, duration), "语音保存失败，请检查存储空间") }
            }) { Text("停止并插入") }
            TextButton(::cancel) { Text("取消") }
        }
        return
    }
    if (expanded) Row(Modifier.horizontalScroll(rememberScrollState()).height(44.dp)) {
        formats.forEach { (label, command) ->
            TextButton({ doc.format(command) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(label) }
        }
    }
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ doc.format("待办") }, Modifier.weight(1f)
            .then(if (memoPanel != null) Modifier.testTag("memo_tool_todo") else Modifier)) {
            Icon(Icons.Default.CheckBox, "待办")
        }
        IconButton({ expanded = !expanded }, Modifier.weight(1f)) { Icon(Icons.Default.TextFields, "排版") }
        IconButton({ image.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            Modifier.weight(1f)) { Icon(Icons.Default.Image, "图片") }
        IconButton({ video.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
            Modifier.weight(1f)) { Icon(Icons.Default.Videocam, "视频") }
        IconButton({
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                record() else permission.launch(Manifest.permission.RECORD_AUDIO)
        }, Modifier.weight(1f), enabled = voiceEnabled) { Icon(Icons.Default.Mic, "语音") }
        if (memoPanel != null) {
            IconButton({ memoPanel("心情") }, Modifier.weight(1f).testTag("memo_tool_mood")) { Icon(Icons.Default.Mood, "心情") }
            IconButton({ memoPanel("标签") }, Modifier.weight(1f).testTag("memo_tool_tag")) { Icon(Icons.Default.Tag, "标签") }
        }
    }
}

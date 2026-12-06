package com.androidworkspace.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import com.androidworkspace.service.ChatLogger
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.text.style.TextOverflow
import com.androidworkspace.service.AppSettings
import com.androidworkspace.service.FileOpener
import com.androidworkspace.ui.components.highlightCodeLine
import com.androidworkspace.ui.components.rememberCodeHighlightColors
import com.androidworkspace.ui.theme.AgyMotion
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.WrapText
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

enum class MarkdownTableAlignment {
    START,
    CENTER,
    END
}

sealed class MarkdownBlock {
    data class TextBlock(val text: String) : MarkdownBlock()
    data class CodeBlock(
        val language: String,
        val code: String,
        val filePath: String? = null
    ) : MarkdownBlock()
    data class TableBlock(
        val headers: List<String>,
        val rows: List<List<String>>,
        val alignments: List<MarkdownTableAlignment> = emptyList()
    ) : MarkdownBlock()
    data class ImageBlock(val alt: String, val path: String) : MarkdownBlock()
    data class FileAttachmentBlock(val fileName: String, val rawPath: String) : MarkdownBlock()
}

private val CODE_LINK_REGEX = Regex(
    """\[([^\]]+\.(py|sh|kt|java|js|ts|html|css|json|c|cpp|rs|go|rb|xml|yaml|yml|md|sql))\]\(((?:file://)?[^\s"'\)]+)\)""",
    RegexOption.IGNORE_CASE
)
private val DOC_LINK_REGEX = Regex(
    """\[([^\]]+\.(pdf|zip|tar|gz|7z|apk|docx|doc|xlsx|xls|pptx|ppt|mp3|m4a|wav|aac|ogg|flac|mp4|csv))\]\(((?:file://)?[^\s"'\)]+)\)|(?:\b|\s)((?:file://)?/[^\s"'\)]+\.(?:pdf|zip|tar|gz|7z|apk|docx|doc|xlsx|xls|pptx|ppt|mp3|m4a|wav|aac|ogg|flac|mp4|csv))(?:\b|\s|$)""",
    RegexOption.IGNORE_CASE
)
private val IMAGE_PATTERN_REGEX = Regex(
    """!\[(.*?)\]\(((?:file://)?[^\s"'\)]+\.(?:png|jpg|jpeg|webp))\)|\[(.*?)\]\(((?:file://)?[^\s"'\)]+\.(?:png|jpg|jpeg|webp))\)|(?:\*\*File location:\*\*|File location:)\s*(?:\(\)\s*)?\[([^\s\]]+\.(?:png|jpg|jpeg|webp))\]|(?:\*\*File location:\*\*|File location:)\s*(?:\(\)\s*)?\(([^\s\)]+\.(?:png|jpg|jpeg|webp))\)|(?:^|\s)((?:file://)?/[^\s"'\)]+\.(?:png|jpg|jpeg|webp))(?=\s|$)""",
    RegexOption.IGNORE_CASE
)
private val FILE_LOCATION_PREFIX_REGEX = Regex("""\*\*File location:\*\*\s*""", RegexOption.IGNORE_CASE)
private val SAVED_IMAGE_PREFIX_REGEX = Regex("""(?i)(?:Generated image is saved at|Image saved to|Saved at):\s*""")
private val TABLE_DELIMITER_CELL_REGEX = Regex("""^:?-{1,}:?$""")
private val HORIZONTAL_RULE_REGEX = Regex("""^[-*_]{3,}\s*$""")
private val BULLET_LIST_LINE_REGEX = Regex("""^\s*[*+-]\s+(.*)$""")
private val BULLET_LIST_PREFIX_REGEX = Regex("""^\s*[*+-]\s+""")
private val ORDERED_LIST_LINE_REGEX = Regex("""^\s*(\d+)\.\s+(.*)$""")
private val INLINE_MARKDOWN_REGEX = Regex(
    """(`[^`]+`|\*\*\*[^*]+\*\*\*|\*\*[^*]+\*\*|\*[^*]+\*|~~[^~]+~~|\[[^\]]+\]\([^)]+\))"""
)
private val HTML_ENTITY_REGEX = Regex("""&(amp|lt|gt|quot|#39|nbsp);""")

private fun decodeBasicHtmlEntities(text: String): String {
    if (!text.contains('&')) return text
    return HTML_ENTITY_REGEX.replace(text) { match ->
        when (match.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "#39" -> "'"
            "nbsp" -> "\u00A0"
            else -> match.value
        }
    }
}

private fun parseFenceOpen(trimmedStartLine: String): Pair<Int, String>? {
    var count = 0
    while (count < trimmedStartLine.length && trimmedStartLine[count] == '`') {
        count++
    }
    if (count < 3) return null
    val info = trimmedStartLine.substring(count).trim()
    if (info.contains('`')) return null
    return count to info
}

private fun isFenceClose(trimmedStartLine: String, openFenceLen: Int): Boolean {
    var count = 0
    while (count < trimmedStartLine.length && trimmedStartLine[count] == '`') {
        count++
    }
    if (count < openFenceLen) return false
    return trimmedStartLine.substring(count).isBlank()
}

private fun isMeaningfulText(text: String): Boolean {
    val t = text.trim()
    return t.isNotEmpty() && t != "''" && t != "\"\""
}

/**
 * Parses markdown text into standard text segments, fenced code blocks, tables, and images.
 * Also automatically detects file links to generated code files and surfaces them
 * directly as interactive code blocks in the chat bubble.
 */
fun parseMarkdownBlocks(raw: String, context: Context? = null): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val seenImageKeys = mutableSetOf<String>()

    if (!raw.contains("```")) {
        blocks.addAll(parseTextImagesAndTables(raw, seenImageKeys))
    } else {
        val outsideBuffer = mutableListOf<String>()
        val codeBuffer = mutableListOf<String>()
        var openFenceLen = 0
        var fenceLang = ""

        fun flushOutside() {
            if (outsideBuffer.isEmpty()) return
            var cleanPart = outsideBuffer.joinToString("\n").trim()
            outsideBuffer.clear()
            if (cleanPart.startsWith("''")) cleanPart = cleanPart.removePrefix("''").trim()
            if (cleanPart.startsWith("\"\"")) cleanPart = cleanPart.removePrefix("\"\"").trim()
            if (isMeaningfulText(cleanPart)) {
                blocks.addAll(parseTextImagesAndTables(cleanPart, seenImageKeys))
            }
        }

        for (line in raw.lines()) {
            val trimmedStart = line.trimStart()
            if (openFenceLen == 0) {
                val fence = parseFenceOpen(trimmedStart)
                if (fence != null) {
                    flushOutside()
                    openFenceLen = fence.first
                    fenceLang = fence.second
                } else {
                    outsideBuffer.add(line)
                }
            } else if (isFenceClose(trimmedStart, openFenceLen)) {
                blocks.add(
                    MarkdownBlock.CodeBlock(
                        language = fenceLang.ifBlank { "snippet" },
                        code = codeBuffer.joinToString("\n").trimEnd('\n', '\r')
                    )
                )
                openFenceLen = 0
                fenceLang = ""
                codeBuffer.clear()
            } else {
                codeBuffer.add(line)
            }
        }

        if (openFenceLen > 0) {
            blocks.add(
                MarkdownBlock.CodeBlock(
                    language = fenceLang.ifBlank { "snippet" },
                    code = codeBuffer.joinToString("\n").trimEnd('\n', '\r')
                )
            )
        } else {
            flushOutside()
        }
    }

    // If no fenced code blocks were found in the text, inspect for generated file links
    // like [hello_world.py](file:///data/.../hello_world.py) and emit metadata for async loading.
    if (context != null && blocks.none { it is MarkdownBlock.CodeBlock }) {
        for (match in CODE_LINK_REGEX.findAll(raw)) {
            val fileName = match.groups[1]?.value ?: ""
            val rawPath = match.groups[3]?.value ?: ""
            if (rawPath.isNotBlank()) {
                val ext = fileName.substringAfterLast('.', "code")
                blocks.add(
                    MarkdownBlock.CodeBlock(
                        language = ext,
                        code = "",
                        filePath = rawPath
                    )
                )
            }
        }
    }

    // Inspect for generated document, PDF, archive, or media file links
    // e.g. [simple_home_workout.pdf](file:///storage/emulated/0/Download/Rom/simple_home_workout.pdf)
    if (context != null) {
        val seenDocPaths = mutableSetOf<String>()
        for (match in DOC_LINK_REGEX.findAll(raw)) {
            val fileName = match.groups[1]?.value ?: match.groups[3]?.value?.let { File(it).name } ?: ""
            val rawPath = match.groups[2]?.value ?: match.groups[3]?.value ?: ""
            val clean = rawPath.removePrefix("file://").trim().trim('[', ']', '(', ')')
            if (clean.isNotBlank() && seenDocPaths.add(clean.lowercase())) {
                blocks.add(
                    MarkdownBlock.FileAttachmentBlock(
                        fileName = fileName.ifBlank { File(clean).name },
                        rawPath = clean
                    )
                )
            }
        }
    }

    return blocks
}

private fun resolveWorkspaceOrHomeFile(context: Context, rawPathOrName: String): File? {
    val activeWorkspace = AppSettings.getInstance(context).activeWorkspace.value
    val homeDir = File(context.filesDir, "home")
    val rawClean = rawPathOrName.removePrefix("file://").trim().trim('[', ']', '(', ')')
    if (rawClean.isBlank()) return null

    val clean = when {
        rawClean == "/root/workspace" -> homeDir.absolutePath
        rawClean.startsWith("/root/workspace/") -> File(homeDir, rawClean.removePrefix("/root/workspace/")).absolutePath
        else -> rawClean
    }

    if (clean.startsWith("/")) {
        val f = File(clean)
        if (f.exists() && f.isFile && FileOpener.isPathAllowed(context, f, activeWorkspace)) return f
        return null
    }

    if (!activeWorkspace.isNullOrBlank()) {
        val inActive = File(activeWorkspace, clean)
        if (inActive.exists() && inActive.isFile && FileOpener.isPathAllowed(context, inActive, activeWorkspace)) return inActive
        val inActiveByName = File(activeWorkspace, File(clean).name)
        if (inActiveByName.exists() && inActiveByName.isFile && FileOpener.isPathAllowed(context, inActiveByName, activeWorkspace)) return inActiveByName
    }

    val fileName = File(clean).name
    val inWorkspaces = File(File(homeDir, "workspaces"), fileName)
    if (inWorkspaces.exists() && inWorkspaces.isFile && FileOpener.isPathAllowed(context, inWorkspaces, activeWorkspace)) return inWorkspaces

    val inHome = File(homeDir, fileName)
    if (inHome.exists() && inHome.isFile && FileOpener.isPathAllowed(context, inHome, activeWorkspace)) return inHome

    return try {
        homeDir.walkTopDown().maxDepth(4)
            .onEnter { !it.name.startsWith(".") }
            .firstOrNull { it.name == fileName && it.isFile && FileOpener.isPathAllowed(context, it, activeWorkspace) }
    } catch (_: Exception) {
        null
    }
}

/**
 * Resolves a code or script file path in app or external storage.
 * BUG-006: Strictly verifies that resolved file complies with FileOpener boundary security.
 */
fun resolveCodeFile(context: Context, rawPathOrName: String): File? =
    resolveWorkspaceOrHomeFile(context, rawPathOrName)

/**
 * Resolves an image path or relative filename to an existing file in app storage.
 * BUG-006: Strictly verifies that resolved file complies with FileOpener boundary security.
 */
fun resolveImageFile(context: Context, rawPathOrName: String): File? =
    resolveWorkspaceOrHomeFile(context, rawPathOrName)

/**
 * Parses image markdown tags: ![alt](path), [alt](path), bracketed filenames [name.jpg], or direct image paths.
 * Automatically cleans redundant "File location:" headers and deduplicates identical images.
 */
private fun parseTextAndImages(
    text: String,
    seenImageKeys: MutableSet<String>
): List<MarkdownBlock> {
    val results = mutableListOf<MarkdownBlock>()

    // Pattern matching:
    // 1. ![alt](path)
    // 2. [alt](path)
    // 3. (Optional File location header +) () [filename.jpg] or [filename.jpg]
    // 4. (Optional File location header +) () (filename.jpg) or (filename.jpg)
    // 5. Standalone file paths ending in image extensions
    var lastIndex = 0

    for (match in IMAGE_PATTERN_REGEX.findAll(text)) {
        val range = match.range
        if (range.first > lastIndex) {
            var textBefore = text.substring(lastIndex, range.first).trim('\n')
            textBefore = textBefore.replace(FILE_LOCATION_PREFIX_REGEX, "")
                .replace(SAVED_IMAGE_PREFIX_REGEX, "")
                .trim('\n')
            if (isMeaningfulText(textBefore)) {
                results.add(MarkdownBlock.TextBlock(textBefore))
            }
        }

        val alt = match.groups[1]?.value?.takeIf { it.isNotBlank() }
            ?: match.groups[3]?.value?.takeIf { it.isNotBlank() }
            ?: "Generated Image"

        val path = match.groups[2]?.value
            ?: match.groups[4]?.value
            ?: match.groups[5]?.value
            ?: match.groups[6]?.value
            ?: match.groups[7]?.value
            ?: match.value.trim().trim('[', ']', '(', ')')

        val clean = path.removePrefix("file://").trim().trim('[', ']', '(', ')')
        val fileKey = File(clean).name.lowercase()

        // Only add image if we have not yet rendered this exact image file
        if (fileKey.isNotBlank()) {
            val isNew = seenImageKeys.add(fileKey)
            if (isNew) {
                results.add(MarkdownBlock.ImageBlock(alt = alt, path = path))
            }
        }

        lastIndex = range.last + 1
    }

    if (lastIndex < text.length) {
        var remaining = text.substring(lastIndex).trim('\n')
        remaining = remaining.replace(FILE_LOCATION_PREFIX_REGEX, "")
            .replace(SAVED_IMAGE_PREFIX_REGEX, "")
            .trim('\n')
        if (isMeaningfulText(remaining)) {
            results.add(MarkdownBlock.TextBlock(remaining))
        }
    }

    val filtered = results.filter {
        when (it) {
            is MarkdownBlock.TextBlock -> isMeaningfulText(it.text)
            else -> true
        }
    }

    return if (filtered.isEmpty() && isMeaningfulText(text)) {
        listOf(MarkdownBlock.TextBlock(text.trim('\n')))
    } else {
        filtered
    }
}

private fun parseTextImagesAndTables(
    text: String,
    seenImageKeys: MutableSet<String>
): List<MarkdownBlock> {
    return parseTextAndImages(text, seenImageKeys).flatMap { block ->
        when (block) {
            is MarkdownBlock.TextBlock -> splitTextAndTables(block.text)
            else -> listOf(block)
        }
    }
}

private fun splitTextAndTables(text: String): List<MarkdownBlock> {
    val lines = text.lines()
    val result = mutableListOf<MarkdownBlock>()
    val textBuffer = mutableListOf<String>()

    fun flushTextBuffer() {
        val joined = textBuffer.joinToString("\n").trim('\n')
        if (isMeaningfulText(joined)) {
            result.add(MarkdownBlock.TextBlock(joined))
        }
        textBuffer.clear()
    }

    var i = 0
    while (i < lines.size) {
        val parsedTable = tryParseTableAt(lines, i)
        if (parsedTable != null) {
            flushTextBuffer()
            result.add(parsedTable.first)
            i = parsedTable.second
        } else {
            textBuffer.add(lines[i])
            i++
        }
    }
    flushTextBuffer()
    return result
}

private fun tryParseTableAt(
    lines: List<String>,
    startIndex: Int
): Pair<MarkdownBlock.TableBlock, Int>? {
    if (startIndex + 1 >= lines.size) return null

    val headerLine = lines[startIndex].trim()
    val delimiterLine = lines[startIndex + 1].trim()

    if (headerLine.isBlank() ||
        headerLine.startsWith("#") ||
        headerLine.startsWith(">") ||
        headerLine.startsWith("```") ||
        !headerLine.contains('|')
    ) {
        return null
    }

    val delimCells = parseTableDelimiterCells(delimiterLine) ?: return null
    val headerCells = splitTableRow(headerLine)
    val hasOuterLeadingPipe = headerLine.startsWith("|")

    if (headerCells.isEmpty()) return null
    if (!hasOuterLeadingPipe && headerCells.size < 2) return null
    if (headerCells.size != delimCells.size) return null

    val alignments = delimCells.map { cell ->
        val startsColon = cell.startsWith(":")
        val endsColon = cell.endsWith(":")
        when {
            startsColon && endsColon -> MarkdownTableAlignment.CENTER
            endsColon -> MarkdownTableAlignment.END
            else -> MarkdownTableAlignment.START
        }
    }

    val rawRows = mutableListOf<List<String>>()
    var cursor = startIndex + 2
    while (cursor < lines.size) {
        val rowTrimmed = lines[cursor].trim()
        if (rowTrimmed.isBlank() ||
            rowTrimmed.startsWith("#") ||
            rowTrimmed.startsWith(">") ||
            rowTrimmed.startsWith("```") ||
            !rowTrimmed.contains('|')
        ) {
            break
        }
        if (hasOuterLeadingPipe && !rowTrimmed.startsWith("|")) {
            break
        }
        val rowCells = splitTableRow(rowTrimmed)
        if (!hasOuterLeadingPipe && rowCells.size < 2) {
            break
        }
        rawRows.add(rowCells)
        cursor++
    }

    val colCount = maxOf(headerCells.size, rawRows.maxOfOrNull { it.size } ?: 0)
    if (colCount <= 0) return null

    val normalizedHeaders = List(colCount) { idx -> headerCells.getOrElse(idx) { "" } }
    val normalizedAlignments = List(colCount) { idx ->
        alignments.getOrElse(idx) { MarkdownTableAlignment.START }
    }
    val normalizedRows = rawRows.map { row ->
        List(colCount) { idx -> row.getOrElse(idx) { "" } }
    }

    return MarkdownBlock.TableBlock(
        headers = normalizedHeaders,
        rows = normalizedRows,
        alignments = normalizedAlignments
    ) to cursor
}

private fun parseTableDelimiterCells(trimmedLine: String): List<String>? {
    if (!trimmedLine.contains('|')) return null
    if (!trimmedLine.all { it == '|' || it == '-' || it == ':' || it.isWhitespace() }) {
        return null
    }
    val cells = splitTableRow(trimmedLine)
    if (cells.isEmpty()) return null
    if (!cells.all { it.matches(TABLE_DELIMITER_CELL_REGEX) }) return null
    if (!trimmedLine.startsWith("|") && cells.none { it.count { ch -> ch == '-' } >= 2 }) {
        return null
    }
    return cells
}

private fun splitTableRow(trimmedLine: String): List<String> {
    var content = trimmedLine.trim()
    if (content.startsWith("|")) {
        content = content.substring(1)
    }
    if (content.endsWith("|") && !content.endsWith("\\|")) {
        content = content.substring(0, content.length - 1)
    }

    val cells = mutableListOf<String>()
    val current = StringBuilder()
    var inInlineCode = false
    var i = 0
    while (i < content.length) {
        val ch = content[i]
        when {
            ch == '\\' && i + 1 < content.length && content[i + 1] == '|' -> {
                current.append('|')
                i += 2
                continue
            }
            ch == '`' -> {
                inInlineCode = !inInlineCode
                current.append(ch)
            }
            ch == '|' && !inInlineCode -> {
                cells.add(current.toString().trim())
                current.setLength(0)
            }
            else -> current.append(ch)
        }
        i++
    }
    cells.add(current.toString().trim())
    return cells
}

/**
 * Saves an image to the device's public Pictures/AndroidWorkspace folder via MediaStore.
 */
suspend fun saveImageToPictures(context: Context, sourceFilePath: String) {
    val (message, duration) = withContext(Dispatchers.IO) {
        val cleanPath = sourceFilePath.removePrefix("file://")
        val sourceFile = resolveImageFile(context, cleanPath) ?: File(cleanPath)
        if (!sourceFile.exists()) {
            return@withContext "Image file not found at: ${sourceFile.name}" to Toast.LENGTH_SHORT
        }

        try {
            val fileName = sourceFile.name.ifEmpty { "agya_${System.currentTimeMillis()}.png" }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val mimeType = if (fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true)) {
                    "image/jpeg"
                } else if (fileName.endsWith(".webp", true)) {
                    "image/webp"
                } else {
                    "image/png"
                }

                val contentValues = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/AndroidWorkspace")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }

                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { inp ->
                            inp.copyTo(out)
                        }
                    }
                    contentValues.clear()
                    contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                    context.contentResolver.update(uri, contentValues, null, null)
                    return@withContext "Saved to Pictures/AndroidWorkspace/$fileName" to Toast.LENGTH_LONG
                }
            }

            // Direct path fallback
            val picturesDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "AndroidWorkspace")
            if (!picturesDir.exists()) picturesDir.mkdirs()
            val destFile = File(picturesDir, fileName)
            sourceFile.copyTo(destFile, overwrite = true)
            "Saved to Pictures/AndroidWorkspace/$fileName" to Toast.LENGTH_LONG
        } catch (e: Exception) {
            "Failed to save: ${e.message}" to Toast.LENGTH_SHORT
        }
    }
    withContext(Dispatchers.Main) {
        Toast.makeText(context, message, duration).show()
    }
}

private fun decodeSampledImageBitmap(
    context: Context,
    file: File?,
    reqWidth: Int,
    reqHeight: Int
): ImageBitmap? {
    return try {
        val activeWorkspace = AppSettings.getInstance(context).activeWorkspace.value
        if (file == null || !file.exists() || !file.isFile || !file.canRead() || !FileOpener.isPathAllowed(context, file, activeWorkspace)) {
            return null
        }
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
        if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) {
            return null
        }
        val sampleSize = calculateImageInSampleSize(
            outWidth = boundsOptions.outWidth,
            outHeight = boundsOptions.outHeight,
            reqWidth = reqWidth,
            reqHeight = reqHeight
        )
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
        }
        BitmapFactory.decodeFile(file.absolutePath, decodeOptions)?.asImageBitmap()
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

private fun calculateImageInSampleSize(
    outWidth: Int,
    outHeight: Int,
    reqWidth: Int,
    reqHeight: Int
): Int {
    var inSampleSize = 1
    if (outHeight > reqHeight || outWidth > reqWidth) {
        val halfHeight = outHeight / 2
        val halfWidth = outWidth / 2
        while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
            inSampleSize *= 2
        }
    }
    val maxSingleDim = maxOf(reqWidth, reqHeight) * 2
    while ((outWidth / inSampleSize) > maxSingleDim || (outHeight / inSampleSize) > maxSingleDim) {
        inSampleSize *= 2
    }
    return inSampleSize
}

@Composable
fun ImageCard(
    alt: String,
    path: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }
    val cleanPath = path.removePrefix("file://")
    val displayFileName = remember(cleanPath) { File(cleanPath).name }
    val density = LocalDensity.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.dp
    val targetMaxWidthPx = remember(screenWidthDp, density) {
        with(density) { screenWidthDp.roundToPx().coerceAtLeast(256) }
    }
    val targetMaxHeightPx = remember(density) {
        with(density) { 360.dp.roundToPx().coerceAtLeast(256) }
    }

    // BUG-019: Perform file resolution and bounded, sampled bitmap decoding asynchronously off the main thread via produceState
    val imageLoadState by produceState<Pair<ImageBitmap?, Boolean>>(
        initialValue = null to false,
        key1 = cleanPath,
        key2 = targetMaxWidthPx,
        key3 = targetMaxHeightPx
    ) {
        value = withContext(Dispatchers.IO) {
            val resolvedFile = resolveImageFile(context, cleanPath) ?: File(cleanPath)
            val exists = resolvedFile.exists()
            val decoded = decodeSampledImageBitmap(
                context = context,
                file = resolvedFile,
                reqWidth = targetMaxWidthPx,
                reqHeight = targetMaxHeightPx
            )
            decoded to exists
        }
    }
    val (bitmap, fileExists) = imageLoadState

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 4.dp
    ) {
        Column {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = alt.ifEmpty { "Generated Image" },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 360.dp)
                        .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(130.dp)
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = "Image preview",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (fileExists) "Image ready" else "Generating image file...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Bottom bar with Filename & Download Button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = if (alt.isNotBlank()) alt else displayFileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = displayFileName,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                FilledTonalButton(
                    onClick = {
                        if (!isSaving) {
                            isSaving = true
                            coroutineScope.launch {
                                try {
                                    saveImageToPictures(context, cleanPath)
                                } finally {
                                    isSaving = false
                                }
                            }
                        }
                    },
                    enabled = !isSaving,
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isSaving) "Saving..." else "Save",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

private class StreamingPrefixCache {
    var prefix: String = ""
    var blocks: List<MarkdownBlock> = emptyList()
}

private fun findStreamingSplitIndex(raw: String): Int {
    var openFenceLen = 0
    var lastBoundary = 0
    var lineStart = 0
    val len = raw.length
    var i = 0
    while (i <= len) {
        if (i == len || raw[i] == '\n') {
            val line = raw.substring(lineStart, i).trimStart()
            if (openFenceLen == 0) {
                val fence = parseFenceOpen(line)
                if (fence != null) {
                    openFenceLen = fence.first
                } else if (i + 1 < len && raw[i] == '\n' && raw[i + 1] == '\n') {
                    var end = i + 2
                    while (end < len && raw[end] == '\n') {
                        end++
                    }
                    lastBoundary = end
                    lineStart = end
                    i = end
                    continue
                }
            } else if (isFenceClose(line, openFenceLen)) {
                openFenceLen = 0
                if (i + 1 < len && raw[i] == '\n' && raw[i + 1] == '\n') {
                    var end = i + 2
                    while (end < len && raw[end] == '\n') {
                        end++
                    }
                    lastBoundary = end
                    lineStart = end
                    i = end
                    continue
                }
            }
            lineStart = i + 1
        }
        i++
    }
    return lastBoundary
}

@Composable
fun MarkdownContent(
    content: String,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false
) {
    val context = LocalContext.current
    val prefixCache = remember { StreamingPrefixCache() }

    if (isStreaming) {
        val splitIndex = findStreamingSplitIndex(content)
        val stablePrefix = if (splitIndex > 0) content.substring(0, splitIndex) else ""
        if (stablePrefix != prefixCache.prefix) {
            prefixCache.prefix = stablePrefix
            prefixCache.blocks = if (stablePrefix.isNotEmpty()) {
                parseMarkdownBlocks(stablePrefix, context)
            } else {
                emptyList()
            }
        }
        val activeTail = if (splitIndex > 0) content.substring(splitIndex) else content
        val tailBlocks = remember(activeTail) { parseMarkdownBlocks(activeTail, context) }

        Column(modifier = modifier.fillMaxWidth()) {
            if (prefixCache.blocks.isNotEmpty()) {
                MarkdownBlockList(
                    blocks = prefixCache.blocks,
                    isStreaming = true
                )
            }
            if (tailBlocks.isNotEmpty()) {
                MarkdownBlockList(
                    blocks = tailBlocks,
                    isStreaming = true
                )
            }
        }
    } else {
        prefixCache.prefix = ""
        prefixCache.blocks = emptyList()
        val blocks = remember(content, isStreaming) { parseMarkdownBlocks(content, context) }

        Column(modifier = modifier.fillMaxWidth()) {
            MarkdownBlockList(
                blocks = blocks,
                isStreaming = false
            )
        }
    }
}

@Composable
private fun MarkdownBlockList(
    blocks: List<MarkdownBlock>,
    isStreaming: Boolean
) {
    for (block in blocks) {
        when (block) {
            is MarkdownBlock.TextBlock -> {
                val clean = block.text.trim('\n').let {
                    var t = it.trim()
                    if (t.startsWith("''")) t = t.removePrefix("''").trim()
                    if (t.startsWith("\"\"")) t = t.removePrefix("\"\"").trim()
                    t
                }
                if (isMeaningfulText(clean)) {
                    RichMarkdownTextBlock(text = clean)
                }
            }

            is MarkdownBlock.CodeBlock -> {
                CodeBlockCard(block = block, isStreaming = isStreaming)
            }

            is MarkdownBlock.TableBlock -> {
                MarkdownTableBlock(block = block)
            }

            is MarkdownBlock.ImageBlock -> {
                ImageCard(alt = block.alt, path = block.path)
            }

            is MarkdownBlock.FileAttachmentBlock -> {
                FileAttachmentCard(
                    fileName = block.fileName,
                    rawPath = block.rawPath
                )
            }
        }
    }
}

private fun isUnifiedDiff(code: String): Boolean {
    val lines = code.lineSequence().take(15)
    var diffMarkers = 0
    for (l in lines) {
        val trimmed = l.trimStart()
        if (trimmed.startsWith("--- ") || trimmed.startsWith("+++ ") || trimmed.startsWith("@@ ")) {
            diffMarkers++
        }
    }
    return diffMarkers >= 2
}

private const val MAX_DIFF_PREVIEW_LINES = 120

@Composable
private fun DiffViewer(
    code: String,
    modifier: Modifier = Modifier,
    wordWrap: Boolean = false
) {
    val lines = remember(code) { code.lines() }
    var showAllLines by remember(code) { mutableStateOf(false) }
    val isTruncated = lines.size > MAX_DIFF_PREVIEW_LINES
    val displayedLines = remember(lines, showAllLines) {
        if (showAllLines || lines.size <= MAX_DIFF_PREVIEW_LINES) {
            lines
        } else {
            lines.take(MAX_DIFF_PREVIEW_LINES)
        }
    }
    val primaryColor = MaterialTheme.colorScheme.primary
    val errorColor = MaterialTheme.colorScheme.error
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val tertiary = MaterialTheme.colorScheme.tertiary

    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
                .then(if (wordWrap) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                .padding(vertical = 4.dp)
        ) {
            displayedLines.forEach { line ->
                val isAdd = line.startsWith("+") && !line.startsWith("+++")
                val isRemove = line.startsWith("-") && !line.startsWith("---")
                val isHeader = line.startsWith("@@")
                val isMeta = line.startsWith("+++") || line.startsWith("---")

                val bgColor = when {
                    isAdd -> primaryColor.copy(alpha = 0.15f)
                    isRemove -> errorColor.copy(alpha = 0.15f)
                    isHeader -> tertiary.copy(alpha = 0.15f)
                    isMeta -> MaterialTheme.colorScheme.surfaceContainerHigh
                    else -> Color.Transparent
                }

                val textColor = when {
                    isAdd -> onSurface
                    isRemove -> onSurface
                    isHeader -> tertiary
                    else -> onSurfaceVariant
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(bgColor)
                        .padding(horizontal = 8.dp, vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = line,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                        color = textColor
                    )
                }
            }
        }
        if (isTruncated) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (showAllLines) {
                        "Showing all ${lines.size} lines"
                    } else {
                        "Showing $MAX_DIFF_PREVIEW_LINES of ${lines.size} lines"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(
                    onClick = { showAllLines = !showAllLines },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = if (showAllLines) "Show less" else "Show more (${lines.size - MAX_DIFF_PREVIEW_LINES})",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

private sealed interface AsyncCodeState {
    data object Loading : AsyncCodeState
    data class Loaded(val code: String) : AsyncCodeState
    data object Unavailable : AsyncCodeState
}

@Composable
private fun CodeBlockCard(
    block: MarkdownBlock.CodeBlock,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false
) {
    val context = LocalContext.current
    val asyncState by produceState<AsyncCodeState>(
        initialValue = if (block.filePath == null) {
            AsyncCodeState.Loaded(block.code)
        } else {
            AsyncCodeState.Loading
        },
        key1 = block.filePath,
        key2 = block.code
    ) {
        val filePath = block.filePath
        if (filePath == null) {
            value = AsyncCodeState.Loaded(block.code)
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            val file = resolveCodeFile(context, filePath)
            if (file != null && file.exists() && file.isFile && file.length() in 1..65536) {
                try {
                    AsyncCodeState.Loaded(file.readText())
                } catch (_: Exception) {
                    AsyncCodeState.Unavailable
                }
            } else {
                AsyncCodeState.Unavailable
            }
        }
    }
    if (asyncState is AsyncCodeState.Unavailable) return

    val displayCode = when (val state = asyncState) {
        is AsyncCodeState.Loaded -> state.code
        AsyncCodeState.Loading -> "// Loading ${block.filePath?.substringAfterLast('/') ?: "file"}..."
        AsyncCodeState.Unavailable -> return
    }

    val isDiff = block.language.equals("diff", ignoreCase = true) || isUnifiedDiff(displayCode)
    val lineCount = remember(displayCode) { displayCode.lines().size }
    val isCollapsible = lineCount > 20
    val expandSaveKey = remember(block.filePath, block.language, displayCode.length, displayCode.hashCode()) {
        "code_expand_${block.filePath ?: block.language}_${displayCode.length}_${displayCode.hashCode()}"
    }
    var isExpanded by rememberSaveable(expandSaveKey) { mutableStateOf(isStreaming || lineCount <= 20) }
    val effectiveExpanded = isStreaming || !isCollapsible || isExpanded
    var wordWrap by remember { mutableStateOf(false) }
    var isCopied by remember { mutableStateOf(false) }

    LaunchedEffect(isCopied) {
        if (isCopied) {
            delay(2000L)
            isCopied = false
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = if (isStreaming) {
                Modifier
            } else {
                Modifier.animateContentSize(animationSpec = AgyMotion.cardMorphIntSize())
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = (if (isDiff) "DIFF" else block.language).uppercase(),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "$lineCount lines",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isCollapsible && !isStreaming) {
                        IconButton(
                            onClick = { isExpanded = !isExpanded },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (effectiveExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (effectiveExpanded) "Collapse code block" else "Expand code block",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { wordWrap = !wordWrap },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WrapText,
                            contentDescription = if (wordWrap) "Disable word wrap" else "Enable word wrap",
                            tint = if (wordWrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            runCatching {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = ClipData.newPlainText("Code Box", displayCode)
                                clipboard.setPrimaryClip(clip)
                            }.onSuccess {
                                isCopied = true
                                Toast.makeText(context, "Copied code to clipboard!", Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(context, "Code too large to copy to clipboard", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = if (isCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = if (isCopied) "Copied" else "Copy code",
                            tint = if (isCopied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (effectiveExpanded) {
                if (isDiff) {
                    DiffViewer(code = displayCode, wordWrap = wordWrap)
                } else {
                    val highlightColors = rememberCodeHighlightColors()
                    val highlightedText = remember(displayCode, block.language, highlightColors) {
                        val lines = displayCode.lines()
                        buildAnnotatedString {
                            lines.forEachIndexed { index, line ->
                                append(highlightCodeLine(line, block.language, highlightColors))
                                if (index < lines.lastIndex) {
                                    append('\n')
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (wordWrap) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                            .padding(12.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = highlightedText,
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                fontFamily = FontFamily.Monospace,
                                color = highlightColors.defaultText,
                                softWrap = wordWrap
                            )
                        }
                    }
                }
            }
        }
    }
}

private sealed interface AsyncFileAttachmentState {
    data object Loading : AsyncFileAttachmentState
    data class Loaded(val file: File, val sizeStr: String) : AsyncFileAttachmentState
    data object Unavailable : AsyncFileAttachmentState
}

@Composable
fun FileAttachmentCard(
    fileName: String,
    rawPath: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activeWorkspace = AppSettings.getInstance(context).activeWorkspace.value
    val asyncState by produceState<AsyncFileAttachmentState>(
        initialValue = AsyncFileAttachmentState.Loading,
        key1 = rawPath,
        key2 = activeWorkspace
    ) {
        value = withContext(Dispatchers.IO) {
            val resolved = FileOpener.resolveFile(context, rawPath, activeWorkspace)
            if (resolved != null && resolved.exists() && resolved.isFile) {
                AsyncFileAttachmentState.Loaded(
                    file = resolved,
                    sizeStr = FileOpener.formatFileSize(resolved.length())
                )
            } else {
                AsyncFileAttachmentState.Unavailable
            }
        }
    }
    val loadedState = asyncState as? AsyncFileAttachmentState.Loaded ?: return
    val file = loadedState.file
    val sizeStr = loadedState.sizeStr
    val ext = file.extension.uppercase()

    val (badgeBg, badgeFg, badgeText) = when (file.extension.lowercase()) {
        "pdf" -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            "PDF"
        )
        "zip", "tar", "gz", "7z", "rar" -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
            "ZIP"
        )
        "apk" -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            "APK"
        )
        "mp4", "mkv" -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            "VIDEO"
        )
        "mp3", "wav", "m4a", "aac", "ogg", "flac" -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            "AUDIO"
        )
        "doc", "docx" -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            "DOC"
        )
        "xls", "xlsx", "csv" -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
            "SHEET"
        )
        else -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
            ext.take(4).ifBlank { "FILE" }
        )
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        tonalElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Extension Tile
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(badgeBg)
                    .border(1.dp, badgeFg.copy(alpha = 0.25f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Black,
                    fontFamily = FontFamily.Monospace,
                    color = badgeFg
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // File Info
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = fileName.ifBlank { file.name },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "$sizeStr • ${file.parentFile?.name ?: "rom"}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // 1-Tap Open Button
            Button(
                onClick = { FileOpener.openFile(context, file, activeWorkspace) },
                shape = RoundedCornerShape(20.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Description,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Open",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            // Share Button
            IconButton(
                onClick = { FileOpener.shareFile(context, file, activeWorkspace) },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = "Share file",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableBlock(
    block: MarkdownBlock.TableBlock,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val codeColor = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val linkListener = remember(context) {
        LinkInteractionListener { link ->
            val target = (link as? LinkAnnotation.Url)?.url
                ?: (link as? LinkAnnotation.Clickable)?.tag
            if (!target.isNullOrBlank()) {
                handleMarkdownLink(context, target)
            }
        }
    }

    val colCount = maxOf(
        block.headers.size,
        block.rows.maxOfOrNull { it.size } ?: 0
    )
    if (colCount <= 0) return

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val headerMeasureStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold)
    val cellMeasureStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal)

    val colWidths = remember(block.headers, block.rows, colCount, density) {
        List(colCount) { colIdx ->
            var maxPx = textMeasurer.measure(
                text = block.headers.getOrElse(colIdx) { "" },
                style = headerMeasureStyle
            ).size.width
            for (row in block.rows) {
                val cellText = row.getOrElse(colIdx) { "" }
                if (cellText.isNotEmpty()) {
                    val w = textMeasurer.measure(text = cellText, style = cellMeasureStyle).size.width
                    if (w > maxPx) maxPx = w
                }
            }
            val paddedDp = with(density) { maxPx.toDp() } + 24.dp
            paddedDp.coerceIn(72.dp, 240.dp)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            SelectionContainer {
                Column {
                    // Header Row
                    Row(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .height(IntrinsicSize.Min),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (colIdx in 0 until colCount) {
                            val headerText = block.headers.getOrElse(colIdx) { "" }
                            val colWidth = colWidths.getOrElse(colIdx) { 120.dp }
                            val align = when (block.alignments.getOrElse(colIdx) { MarkdownTableAlignment.START }) {
                                MarkdownTableAlignment.START -> TextAlign.Start
                                MarkdownTableAlignment.CENTER -> TextAlign.Center
                                MarkdownTableAlignment.END -> TextAlign.End
                            }
                            Box(
                                modifier = Modifier
                                    .width(colWidth)
                                    .widthIn(min = 72.dp, max = 240.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = buildInlineMarkdown(
                                        text = headerText,
                                        primaryColor = primaryColor,
                                        codeColor = codeColor,
                                        codeBg = codeBg,
                                        linkInteractionListener = linkListener
                                    ),
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = align,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    // Body Rows
                    block.rows.forEachIndexed { rowIdx, row ->
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        val rowBg = if (rowIdx % 2 == 1) {
                            MaterialTheme.colorScheme.surfaceContainerLowest
                        } else {
                            Color.Transparent
                        }
                        Row(
                            modifier = Modifier
                                .background(rowBg)
                                .height(IntrinsicSize.Min),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            for (colIdx in 0 until colCount) {
                                val cellText = row.getOrElse(colIdx) { "" }
                                val colWidth = colWidths.getOrElse(colIdx) { 120.dp }
                                val align = when (block.alignments.getOrElse(colIdx) { MarkdownTableAlignment.START }) {
                                    MarkdownTableAlignment.START -> TextAlign.Start
                                    MarkdownTableAlignment.CENTER -> TextAlign.Center
                                    MarkdownTableAlignment.END -> TextAlign.End
                                }
                                Box(
                                    modifier = Modifier
                                        .width(colWidth)
                                        .widthIn(min = 72.dp, max = 240.dp)
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = buildInlineMarkdown(
                                            text = cellText,
                                            primaryColor = primaryColor,
                                            codeColor = codeColor,
                                            codeBg = codeBg,
                                            linkInteractionListener = linkListener
                                        ),
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        textAlign = align,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun computeListIndentLevel(line: String): Int {
    var spaces = 0
    for (ch in line) {
        when (ch) {
            ' ' -> spaces++
            '\t' -> spaces += 2
            else -> break
        }
    }
    return (spaces / 2).coerceAtMost(6)
}

@Composable
private fun MarkdownHeadingText(
    headingText: String,
    style: TextStyle,
    fontWeight: FontWeight,
    color: Color,
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
    primaryColor: Color,
    codeColor: Color,
    codeBg: Color,
    linkListener: LinkInteractionListener
) {
    Text(
        text = buildInlineMarkdown(
            text = headingText,
            primaryColor = primaryColor,
            codeColor = codeColor,
            codeBg = codeBg,
            linkInteractionListener = linkListener
        ),
        style = style,
        fontWeight = fontWeight,
        color = color,
        modifier = Modifier
            .padding(top = topPadding, bottom = bottomPadding)
            .semantics { heading() }
    )
}

/**
 * Rich markdown block renderer supporting headers (# through ######),
 * blockquotes (>), bullet lists (*, -), numbered lists (1.), dividers (---),
 * and paragraph text with inline formatting.
 */
@Composable
fun RichMarkdownTextBlock(
    text: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val codeColor = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val linkListener = remember(context) {
        LinkInteractionListener { link ->
            val target = (link as? LinkAnnotation.Url)?.url
                ?: (link as? LinkAnnotation.Clickable)?.tag
            if (!target.isNullOrBlank()) {
                handleMarkdownLink(context, target)
            }
        }
    }
    val lines = remember(text) { text.lines() }

    SelectionContainer {
        Column(modifier = modifier.fillMaxWidth()) {
            for (rawLine in lines) {
                val line = rawLine.trimEnd()
                when {
                    line.startsWith("# ") -> {
                        MarkdownHeadingText(
                            headingText = line.removePrefix("# ").trim(),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            topPadding = 10.dp,
                            bottomPadding = 4.dp,
                            primaryColor = primaryColor,
                            codeColor = codeColor,
                            codeBg = codeBg,
                            linkListener = linkListener
                        )
                    }
                    line.startsWith("## ") -> {
                        MarkdownHeadingText(
                            headingText = line.removePrefix("## ").trim(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            topPadding = 8.dp,
                            bottomPadding = 3.dp,
                            primaryColor = primaryColor,
                            codeColor = codeColor,
                            codeBg = codeBg,
                            linkListener = linkListener
                        )
                    }
                    line.startsWith("### ") -> {
                        MarkdownHeadingText(
                            headingText = line.removePrefix("### ").trim(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            topPadding = 6.dp,
                            bottomPadding = 2.dp,
                            primaryColor = primaryColor,
                            codeColor = codeColor,
                            codeBg = codeBg,
                            linkListener = linkListener
                        )
                    }
                    line.startsWith("#### ") -> {
                        MarkdownHeadingText(
                            headingText = line.removePrefix("#### ").trim(),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            topPadding = 4.dp,
                            bottomPadding = 2.dp,
                            primaryColor = primaryColor,
                            codeColor = codeColor,
                            codeBg = codeBg,
                            linkListener = linkListener
                        )
                    }
                    line.startsWith("##### ") -> {
                        MarkdownHeadingText(
                            headingText = line.removePrefix("##### ").trim(),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            topPadding = 4.dp,
                            bottomPadding = 2.dp,
                            primaryColor = primaryColor,
                            codeColor = codeColor,
                            codeBg = codeBg,
                            linkListener = linkListener
                        )
                    }
                    line.startsWith("###### ") -> {
                        MarkdownHeadingText(
                            headingText = line.removePrefix("###### ").trim(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            topPadding = 4.dp,
                            bottomPadding = 2.dp,
                            primaryColor = primaryColor,
                            codeColor = codeColor,
                            codeBg = codeBg,
                            linkListener = linkListener
                        )
                    }
                    line.matches(HORIZONTAL_RULE_REGEX) -> {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 8.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                    line.startsWith("> ") -> {
                        val quote = line.removePrefix("> ").trim()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .padding(vertical = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.5.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            ClickableMarkdownText(
                                annotated = buildInlineMarkdown(
                                    text = quote,
                                    primaryColor = primaryColor,
                                    codeColor = codeColor,
                                    codeBg = codeBg,
                                    linkInteractionListener = linkListener
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                context = context,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    line.matches(BULLET_LIST_LINE_REGEX) -> {
                        val indentLevel = computeListIndentLevel(line)
                        val bulletText = line.replace(BULLET_LIST_PREFIX_REGEX, "")
                        val bulletGlyph = when {
                            indentLevel == 0 -> "•"
                            indentLevel == 1 -> "◦"
                            else -> "▪"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (indentLevel * 16).dp, top = 2.dp, bottom = 2.dp)
                        ) {
                            Text(
                                text = bulletGlyph,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 4.dp, end = 8.dp)
                            )
                            ClickableMarkdownText(
                                annotated = buildInlineMarkdown(
                                    text = bulletText,
                                    primaryColor = primaryColor,
                                    codeColor = codeColor,
                                    codeBg = codeBg,
                                    linkInteractionListener = linkListener
                                ),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                context = context,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    line.matches(ORDERED_LIST_LINE_REGEX) -> {
                        val indentLevel = computeListIndentLevel(line)
                        val match = ORDERED_LIST_LINE_REGEX.find(line)
                        val num = match?.groups?.get(1)?.value ?: "1"
                        val itemText = match?.groups?.get(2)?.value ?: ""
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (indentLevel * 16).dp, top = 2.dp, bottom = 2.dp)
                        ) {
                            Text(
                                text = "$num.",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 2.dp, end = 8.dp)
                            )
                            ClickableMarkdownText(
                                annotated = buildInlineMarkdown(
                                    text = itemText,
                                    primaryColor = primaryColor,
                                    codeColor = codeColor,
                                    codeBg = codeBg,
                                    linkInteractionListener = linkListener
                                ),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                context = context,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    line.isBlank() -> {
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    else -> {
                        ClickableMarkdownText(
                            annotated = buildInlineMarkdown(
                                text = line,
                                primaryColor = primaryColor,
                                codeColor = codeColor,
                                codeBg = codeBg,
                                linkInteractionListener = linkListener
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            context = context,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun handleMarkdownLink(context: Context, rawUrl: String) {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return

    val lower = trimmed.lowercase()
    when {
        lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:") -> {
            FileOpener.openUrl(context, trimmed)
        }
        lower.startsWith("file://") || trimmed.startsWith("/") -> {
            val activeWorkspace = AppSettings.getInstance(context).activeWorkspace.value
            val parsedPath = if (lower.startsWith("file://")) {
                Uri.parse(trimmed).path ?: trimmed.removePrefix("file://")
            } else {
                trimmed
            }
            val resolved = FileOpener.resolveFile(context, parsedPath, activeWorkspace)
            if (resolved != null && FileOpener.isPathAllowed(context, resolved, activeWorkspace)) {
                FileOpener.openFile(context, resolved, activeWorkspace)
            } else {
                Log.w("MarkdownContent", "Blocked or unresolved local file link: $trimmed")
                Toast.makeText(context, "Unable to open file link", Toast.LENGTH_SHORT).show()
            }
        }
        else -> {
            val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
            val scheme = uri?.scheme?.lowercase()
            if (scheme == null) {
                val activeWorkspace = AppSettings.getInstance(context).activeWorkspace.value
                val resolved = FileOpener.resolveFile(context, trimmed, activeWorkspace)
                if (resolved != null && FileOpener.isPathAllowed(context, resolved, activeWorkspace)) {
                    FileOpener.openFile(context, resolved, activeWorkspace)
                } else {
                    Log.w("MarkdownContent", "Unresolved relative link: $trimmed")
                    Toast.makeText(context, "Unable to open link", Toast.LENGTH_SHORT).show()
                }
            } else {
                Log.w("MarkdownContent", "Rejected unsupported link scheme '$scheme': $trimmed")
                Toast.makeText(context, "Unsupported link scheme", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/**
 * Text wrapper that supports embedded LinkAnnotation links while behaving like standard Text.
 */
@Composable
fun ClickableMarkdownText(
    annotated: AnnotatedString,
    context: Context,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    color: Color = MaterialTheme.colorScheme.onSurface
) {
    Text(
        text = annotated,
        style = style,
        color = color,
        fontStyle = fontStyle,
        fontWeight = fontWeight,
        modifier = modifier
    )
}

/**
 * Converts markdown inline styling (***bold-italic***, **bold**, *italic*, ~~strikethrough~~, `code`, [link](url))
 * to Jetpack Compose AnnotatedString.
 */
fun buildInlineMarkdown(
    text: String,
    primaryColor: Color,
    codeColor: Color,
    codeBg: Color,
    linkInteractionListener: LinkInteractionListener? = null
): AnnotatedString {
    return buildAnnotatedString {
        var lastIndex = 0
        for (match in INLINE_MARKDOWN_REGEX.findAll(text)) {
            if (match.range.first > lastIndex) {
                append(decodeBasicHtmlEntities(text.substring(lastIndex, match.range.first)))
            }
            val token = match.value
            when {
                token.startsWith("`") && token.endsWith("`") && token.length >= 2 -> {
                    val code = token.substring(1, token.length - 1)
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBg,
                            color = codeColor,
                            fontSize = 14.sp
                        )
                    )
                    append(code)
                    pop()
                }
                token.startsWith("***") && token.endsWith("***") && token.length >= 6 -> {
                    val inner = decodeBasicHtmlEntities(token.substring(3, token.length - 3))
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic))
                    append(inner)
                    pop()
                }
                token.startsWith("**") && token.endsWith("**") && token.length >= 4 -> {
                    val inner = decodeBasicHtmlEntities(token.substring(2, token.length - 2))
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(inner)
                    pop()
                }
                token.startsWith("*") && token.endsWith("*") && token.length >= 2 -> {
                    val inner = decodeBasicHtmlEntities(token.substring(1, token.length - 1))
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(inner)
                    pop()
                }
                token.startsWith("~~") && token.endsWith("~~") && token.length >= 4 -> {
                    val inner = decodeBasicHtmlEntities(token.substring(2, token.length - 2))
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    append(inner)
                    pop()
                }
                token.startsWith("[") && token.contains("](") && token.endsWith(")") -> {
                    val label = decodeBasicHtmlEntities(token.substringAfter("[").substringBefore("]("))
                    val url = token.substringAfter("](").substringBeforeLast(")")
                    val linkStyles = TextLinkStyles(
                        style = SpanStyle(
                            color = primaryColor,
                            textDecoration = TextDecoration.Underline,
                            fontWeight = FontWeight.Medium
                        )
                    )
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = linkStyles,
                            linkInteractionListener = linkInteractionListener
                        )
                    ) {
                        append(label)
                    }
                }
                else -> append(decodeBasicHtmlEntities(token))
            }
            lastIndex = match.range.last + 1
        }
        if (lastIndex < text.length) {
            append(decodeBasicHtmlEntities(text.substring(lastIndex)))
        }
    }
}

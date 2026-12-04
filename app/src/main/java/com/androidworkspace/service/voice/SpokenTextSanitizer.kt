package com.androidworkspace.service.voice

/**
 * Pure-Kotlin speech sanitizer and streaming sentence chunker.
 * Converts streaming Markdown/code/JSON/tool output into concise natural spoken chunks
 * without reading code blocks, URLs, or raw paths character-by-character.
 */
object SpokenTextSanitizer {

    const val CODE_BLOCK_SPOKEN_CUE = "I've written the code block — check the transcript for details."

    private val FENCED_CODE_REGEX = Regex("""```[\s\S]*?```""")
    private val MARKDOWN_LINK_REGEX = Regex("""\[([^\]]+)]\((https?://[^)\s]+|file://[^)\s]+)\)""")
    private val BARE_URL_REGEX = Regex("""https?://\S+""")
    private val FILE_PATH_REGEX = Regex("""(?<![\w:/])(?:/[A-Za-z0-9._-]+){2,}(?:/([A-Za-z0-9._-]+))""")
    private val INLINE_CODE_REGEX = Regex("""`([^`\n]+)`""")
    private val HEADING_PREFIX_REGEX = Regex("""(?m)^\s{0,3}#{1,6}\s+""")
    private val BLOCKQUOTE_PREFIX_REGEX = Regex("""(?m)^\s*>\s?""")
    private val BULLET_PREFIX_REGEX = Regex("""(?m)^\s*(?:[-*+•]|\d+[.)])\s+""")
    private val HORIZONTAL_RULE_REGEX = Regex("""(?m)^\s*(?:---+|===+|\*\*\*+)\s*$""")
    private val EMPHASIS_REGEX = Regex("""(\*\*\*|\*\*|__|~~|\*|_)""")
    private val MULTI_SPACE_REGEX = Regex("""[ \t]+""")
    private val MULTI_NEWLINE_REGEX = Regex("""\n{2,}""")

    private val COMMON_ABBREVIATIONS = setOf(
        "e.g.", "i.e.", "etc.", "vs.", "mr.", "mrs.", "ms.", "dr.", "prof.", "sr.", "jr.", "v."
    )

    /**
     * Sanitizes a complete Markdown block into natural speech-ready text.
     */
    fun sanitizeMarkdownForSpeech(raw: String): String {
        if (raw.isBlank()) return ""

        // Replace complete fenced code blocks with a single spoken cue.
        var text = FENCED_CODE_REGEX.replace(raw) {
            "\n$CODE_BLOCK_SPOKEN_CUE\n"
        }

        // If an unclosed fence remains, strip the trailing code content and add the cue.
        val unclosedFenceIdx = text.indexOf("```")
        if (unclosedFenceIdx >= 0) {
            text = text.substring(0, unclosedFenceIdx) + "\n$CODE_BLOCK_SPOKEN_CUE\n"
        }

        text = sanitizeFragment(text)
        // Collapse repeated adjacent code block cues if multiple blocks appeared back-to-back.
        val cueEscaped = Regex.escape(CODE_BLOCK_SPOKEN_CUE)
        text = text.replace(Regex("""($cueEscaped(?:\s+$cueEscaped)+)"""), CODE_BLOCK_SPOKEN_CUE)
        return text.trim()
    }

    internal fun sanitizeFragment(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw

        // Convert [Label](https://...) -> Label
        text = MARKDOWN_LINK_REGEX.replace(text) { match ->
            match.groupValues[1].trim()
        }

        // Replace bare URLs with "a link"
        text = BARE_URL_REGEX.replace(text, "a link")

        // Shorten deep Unix/Android paths like /data/data/.../ChatScreen.kt -> ChatScreen.kt
        text = FILE_PATH_REGEX.replace(text) { match ->
            val basename = match.groupValues.getOrNull(1)?.trim().orEmpty()
            basename.ifEmpty { "file" }
        }

        // Strip inline code backticks while preserving inner identifier/phrase
        text = INLINE_CODE_REGEX.replace(text) { match ->
            match.groupValues[1]
        }

        // Strip markdown structural tokens
        text = HORIZONTAL_RULE_REGEX.replace(text, " ")
        text = HEADING_PREFIX_REGEX.replace(text, "")
        text = BLOCKQUOTE_PREFIX_REGEX.replace(text, "")
        text = BULLET_PREFIX_REGEX.replace(text, "")
        text = EMPHASIS_REGEX.replace(text, "")

        // Collapse whitespace and turn paragraph breaks into brief pauses
        text = MULTI_NEWLINE_REGEX.replace(text, ". ")
        text = text.replace('\n', ' ')
        text = MULTI_SPACE_REGEX.replace(text, " ")
        return text.trim()
    }

    /**
     * Maps an engine tool name into a brief natural narration phrase.
     */
    fun describeToolForSpeech(toolName: String): String {
        val clean = toolName
            .removePrefix("default_api:")
            .removePrefix("tools:")
            .trim()
            .lowercase()

        return when {
            clean in setOf("read_file", "view_file", "cat") -> "Reading a file..."
            clean in setOf("write_file", "create_file", "edit_file", "replace_file_content") -> "Updating files..."
            clean in setOf("grep_search", "find_by_name", "list_dir", "search_files", "codesearch") -> "Searching the workspace..."
            clean in setOf("run_command", "bash", "terminal", "execute_command") -> "Running a command..."
            clean in setOf("search_web", "web_search", "fetch_url", "browser") -> "Checking online..."
            clean in setOf("invoke_subagent", "swarm", "run_workflow") -> "Coordinating helper agents..."
            clean == "update_steps" -> "Updating the plan..."
            else -> "Working on it..."
        }
    }

    /**
     * Checks whether a period at [dotIndex] in [text] looks like a real sentence boundary
     * rather than a decimal number, version string, filename extension, or abbreviation.
     */
    internal fun isSentenceBoundaryAt(text: String, index: Int): Boolean {
        if (index < 0 || index >= text.length) return false
        val ch = text[index]
        if (ch == '!' || ch == '?') return true
        if (ch != '.') return false

        val prevChar = text.getOrNull(index - 1)
        val nextChar = text.getOrNull(index + 1)

        // Decimal / version number like 1.5 or 3.14
        if (prevChar?.isDigit() == true && nextChar?.isDigit() == true) return false

        // Filename extension like Foo.kt or voice30nov.md (next char is letter/digit without whitespace)
        if (nextChar != null && !nextChar.isWhitespace() && nextChar != '"' && nextChar != ')' && nextChar != ']') {
            return false
        }

        // Ellipsis "..." -> only treat last dot as boundary
        if (nextChar == '.') return false

        // Abbreviation check (e.g. "e.g.", "vs.")
        val wordStart = (index - 1 downTo 0).firstOrNull { text[it].isWhitespace() }?.plus(1) ?: 0
        val token = text.substring(wordStart, index + 1).lowercase()
        if (token in COMMON_ABBREVIATIONS) return false

        return true
    }
}

/**
 * Stateful incremental chunker for streaming `text_delta` events.
 * Emits low-latency sanitized sentence/clause chunks and suppresses fenced code blocks.
 */
class StreamingSpokenChunker(
    private val minSentenceChars: Int = 12,
    private val clauseFlushChars: Int = 60,
    private val maxBufferChars: Int = 220
) {
    private val buffer = StringBuilder()
    private var pendingBackticks = ""
    private var insideCodeFence = false
    private var emittedCueForCurrentFence = false
    private var emittedAnyChunk = false

    fun hasEmittedSpeech(): Boolean = emittedAnyChunk

    fun reset() {
        buffer.setLength(0)
        pendingBackticks = ""
        insideCodeFence = false
        emittedCueForCurrentFence = false
        emittedAnyChunk = false
    }

    /**
     * Appends a streaming [delta] and returns zero or more ready-to-speak chunks.
     */
    fun appendDelta(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        val combined = pendingBackticks + delta
        pendingBackticks = ""

        // Hold back 1 or 2 trailing backticks in case a ``` fence is split across deltas.
        val trailingBacktickCount = combined.takeLastWhile { it == '`' }.length
        val holdCount = if (trailingBacktickCount in 1..2) trailingBacktickCount else 0
        val processable = if (holdCount > 0) {
            pendingBackticks = combined.takeLast(holdCount)
            combined.dropLast(holdCount)
        } else {
            combined
        }

        val out = mutableListOf<String>()
        var cursor = 0
        while (cursor < processable.length) {
            val fenceIdx = processable.indexOf("```", startIndex = cursor)
            if (fenceIdx < 0) {
                val slice = processable.substring(cursor)
                if (!insideCodeFence && slice.isNotEmpty()) {
                    buffer.append(slice)
                    drainReadyChunks(out)
                }
                break
            }

            // Text before the fence marker
            val before = processable.substring(cursor, fenceIdx)
            if (!insideCodeFence && before.isNotEmpty()) {
                buffer.append(before)
                drainReadyChunks(out)
            }

            if (!insideCodeFence) {
                // Entering a fenced code block: flush any preceding prose first.
                flushBufferAsChunk(out)
                insideCodeFence = true
                if (!emittedCueForCurrentFence) {
                    out += SpokenTextSanitizer.CODE_BLOCK_SPOKEN_CUE
                    emittedCueForCurrentFence = true
                    emittedAnyChunk = true
                }
            } else {
                // Closing the fenced code block.
                insideCodeFence = false
                emittedCueForCurrentFence = false
            }

            cursor = fenceIdx + 3
        }

        return out
    }

    /**
     * Flushes any trailing buffered speech at turn completion.
     * If nothing was emitted during streaming and [fallbackResponse] is provided, sanitizes it.
     */
    fun flushRemaining(fallbackResponse: String = ""): List<String> {
        val out = mutableListOf<String>()
        if (!insideCodeFence) {
            if (pendingBackticks.isNotEmpty()) {
                buffer.append(pendingBackticks)
            }
            flushBufferAsChunk(out)
        } else {
            buffer.setLength(0)
        }
        pendingBackticks = ""
        insideCodeFence = false
        emittedCueForCurrentFence = false

        if (!emittedAnyChunk && out.isEmpty() && fallbackResponse.isNotBlank()) {
            val sanitized = SpokenTextSanitizer.sanitizeMarkdownForSpeech(fallbackResponse)
            if (sanitized.isNotBlank()) {
                splitSanitizedIntoChunks(sanitized, out)
            }
        }
        return out
    }

    private fun drainReadyChunks(out: MutableList<String>) {
        // Hold back trailing partial backticks (` or ``) in case a ``` fence is split across deltas
        val safeScanEnd = computeSafeScanEnd()
        var i = 0
        while (i < safeScanEnd) {
            val raw = buffer.toString()
            val scanLimit = computeSafeScanEnd(raw)
            if (i >= scanLimit) break

            val ch = raw[i]

            // Paragraph break "\n\n"
            if (ch == '\n' && i + 1 < scanLimit && raw[i + 1] == '\n') {
                val candidate = raw.substring(0, i)
                val sanitized = SpokenTextSanitizer.sanitizeFragment(candidate)
                if (sanitized.length >= minSentenceChars) {
                    emitChunk(sanitized, out)
                    buffer.delete(0, i + 2)
                    i = 0
                    continue
                }
            }

            // Sentence boundary '.', '!', '?'
            if ((ch == '.' || ch == '!' || ch == '?') &&
                SpokenTextSanitizer.isSentenceBoundaryAt(raw, i)
            ) {
                val next = raw.getOrNull(i + 1)
                if (next != null && next.isWhitespace()) {
                    val candidate = raw.substring(0, i + 1)
                    val sanitized = SpokenTextSanitizer.sanitizeFragment(candidate)
                    if (sanitized.length >= minSentenceChars) {
                        emitChunk(sanitized, out)
                        buffer.delete(0, i + 1)
                        trimLeadingBufferWhitespace()
                        i = 0
                        continue
                    }
                }
            }

            // Clause boundary ',', ';', ':' once buffer has enough length for low TTFA
            if ((ch == ',' || ch == ';' || ch == ':') && i >= clauseFlushChars) {
                val next = raw.getOrNull(i + 1)
                if (next != null && next.isWhitespace() && !looksLikeUrlPrefix(raw, i)) {
                    val candidate = raw.substring(0, i + 1)
                    val sanitized = SpokenTextSanitizer.sanitizeFragment(candidate)
                    if (sanitized.length >= minSentenceChars) {
                        emitChunk(sanitized, out)
                        buffer.delete(0, i + 1)
                        trimLeadingBufferWhitespace()
                        i = 0
                        continue
                    }
                }
            }

            // Safety cap if model streams a huge run-on block without punctuation
            if (i >= maxBufferChars) {
                val splitAt = raw.lastIndexOf(' ', startIndex = maxBufferChars)
                    .takeIf { it >= minSentenceChars } ?: maxBufferChars
                val candidate = raw.substring(0, splitAt)
                val sanitized = SpokenTextSanitizer.sanitizeFragment(candidate)
                if (sanitized.isNotBlank()) {
                    emitChunk(sanitized, out)
                }
                buffer.delete(0, splitAt)
                trimLeadingBufferWhitespace()
                i = 0
                continue
            }

            i++
        }
    }

    private fun computeSafeScanEnd(raw: String = buffer.toString()): Int {
        var end = raw.length
        if (raw.endsWith("``")) {
            end -= 2
        } else if (raw.endsWith("`")) {
            end -= 1
        }
        return end.coerceAtLeast(0)
    }

    private fun looksLikeUrlPrefix(raw: String, colonIdx: Int): Boolean {
        val tail = raw.substring(colonIdx)
        return tail.startsWith("://")
    }

    private fun trimLeadingBufferWhitespace() {
        while (buffer.isNotEmpty() && buffer[0].isWhitespace()) {
            buffer.deleteCharAt(0)
        }
    }

    private fun flushBufferAsChunk(out: MutableList<String>) {
        if (buffer.isEmpty()) return
        val sanitized = SpokenTextSanitizer.sanitizeFragment(buffer.toString())
        buffer.setLength(0)
        if (sanitized.isNotBlank()) {
            emitChunk(sanitized, out)
        }
    }

    private fun splitSanitizedIntoChunks(text: String, out: MutableList<String>) {
        var remaining = text.trim()
        while (remaining.isNotEmpty()) {
            if (remaining.length <= maxBufferChars) {
                emitChunk(remaining, out)
                break
            }
            var splitIdx = -1
            for (i in minSentenceChars until minOf(remaining.length, maxBufferChars)) {
                val ch = remaining[i]
                if ((ch == '.' || ch == '!' || ch == '?') &&
                    SpokenTextSanitizer.isSentenceBoundaryAt(remaining, i) &&
                    (i + 1 == remaining.length || remaining[i + 1].isWhitespace())
                ) {
                    splitIdx = i + 1
                }
            }
            if (splitIdx < 0) {
                splitIdx = remaining.lastIndexOf(' ', startIndex = maxBufferChars)
                    .takeIf { it >= minSentenceChars } ?: maxBufferChars
            }
            val chunk = remaining.substring(0, splitIdx).trim()
            if (chunk.isNotBlank()) {
                emitChunk(chunk, out)
            }
            remaining = remaining.substring(splitIdx).trimStart()
        }
    }

    private fun emitChunk(chunk: String, out: MutableList<String>) {
        if (chunk.isBlank()) return
        out += chunk
        emittedAnyChunk = true
    }
}

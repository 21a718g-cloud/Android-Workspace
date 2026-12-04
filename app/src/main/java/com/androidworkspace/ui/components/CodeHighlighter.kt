package com.androidworkspace.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

private const val MAX_HIGHLIGHT_LINE_LENGTH = 2_000

private val PLAIN_TEXT_LANGUAGES = setOf(
    "txt", "text", "plaintext", "plain", "log", "md", "markdown", "csv", "tsv", "diff", "patch"
)

private val CODE_LANGUAGES = setOf(
    "kt", "kts", "kotlin", "java", "py", "python", "js", "jsx", "javascript",
    "ts", "tsx", "typescript", "c", "cpp", "cc", "cxx", "h", "hpp", "cs", "csharp",
    "rs", "rust", "go", "golang", "sh", "bash", "zsh", "shell", "fish", "ps1", "powershell",
    "json", "json5", "xml", "html", "htm", "css", "scss", "sass", "less",
    "yaml", "yml", "toml", "sql", "gradle", "groovy", "rb", "ruby",
    "swift", "dart", "lua", "php", "pl", "perl", "r", "scala",
    "ini", "conf", "cfg", "properties", "dockerfile", "makefile", "cmake", "proto"
)

private val HASH_COMMENT_LANGUAGES = setOf(
    "py", "python", "sh", "bash", "zsh", "shell", "fish",
    "yaml", "yml", "toml", "rb", "ruby", "pl", "perl", "r",
    "ini", "conf", "cfg", "properties", "dockerfile", "makefile", "cmake"
)

private val DASH_COMMENT_LANGUAGES = setOf(
    "sql", "lua"
)

private val SLASH_COMMENT_LANGUAGES = setOf(
    "kt", "kts", "kotlin", "java", "js", "jsx", "javascript",
    "ts", "tsx", "typescript", "c", "cpp", "cc", "cxx", "h", "hpp", "cs", "csharp",
    "rs", "rust", "go", "golang", "swift", "dart", "gradle", "groovy",
    "scss", "sass", "less", "json5", "php", "scala", "proto"
)

private val XML_COMMENT_LANGUAGES = setOf(
    "xml", "html", "htm"
)

private val CODE_KEYWORDS = setOf(
    // Kotlin / Java / Scala / Groovy
    "fun", "val", "var", "class", "interface", "object", "enum", "data", "sealed",
    "if", "else", "when", "for", "while", "do", "return", "break", "continue",
    "import", "package", "private", "public", "internal", "protected", "override",
    "suspend", "inline", "open", "abstract", "companion", "init", "try", "catch",
    "finally", "throw", "throws", "is", "as", "in", "by", "typealias", "lateinit",
    "operator", "infix", "tailrec", "reified", "crossinline", "noinline", "actual",
    "expect", "constructor", "static", "final", "void", "extends", "implements", "new",
    // Python / Ruby
    "def", "async", "await", "from", "with", "yield", "lambda", "pass", "raise",
    "except", "assert", "global", "nonlocal", "del", "elif", "elsif", "end",
    "module", "require", "include", "unless", "until",
    // JS / TS / Dart / Swift
    "function", "const", "let", "export", "default", "type", "typeof", "instanceof",
    "switch", "case", "undefined", "extends", "implements", "guard", "protocol",
    "extension", "fileprivate", "mutating", "throws", "rethrows", "final", "dynamic",
    "required", "factory", "mixin", "late",
    // Rust / Go / C / C++
    "struct", "impl", "trait", "fn", "mod", "pub", "use", "match", "mut", "ref",
    "where", "loop", "move", "unsafe", "crate", "extern", "func", "go", "defer",
    "chan", "select", "range", "fallthrough", "typedef", "union", "sizeof", "namespace",
    "template", "typename", "virtual", "constexpr", "auto", "register", "volatile",
    // Shell
    "echo", "then", "fi", "done", "esac", "local", "readonly",
    // SQL
    "select", "where", "insert", "into", "update", "delete", "create", "table",
    "drop", "alter", "join", "inner", "left", "right", "order", "group", "having",
    "limit", "and", "or", "not",
    "SELECT", "FROM", "WHERE", "INSERT", "INTO", "UPDATE", "DELETE", "CREATE",
    "TABLE", "DROP", "ALTER", "JOIN", "INNER", "LEFT", "RIGHT", "ORDER", "BY",
    "GROUP", "HAVING", "LIMIT", "AS", "AND", "OR", "NOT", "NULL", "TRUE", "FALSE",
    // Literals & receiver keywords
    "true", "false", "null", "nil", "None", "True", "False", "this", "super", "self"
)

private val DECIMAL_NUMBER_SUFFIXES = setOf('L', 'l', 'F', 'f', 'D', 'd', 'U', 'u')
private val INTEGER_NUMBER_SUFFIXES = setOf('L', 'l', 'U', 'u')

/**
 * Semantic color palette for syntax-highlighted code lines and line-number gutters.
 */
@Immutable
data class CodeHighlightColors(
    val keyword: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val defaultText: Color,
    val lineNumber: Color
)

/**
 * Remembers Material 3 theme-aware [CodeHighlightColors] with WCAG AA contrast on surface containers.
 */
@Composable
fun rememberCodeHighlightColors(): CodeHighlightColors {
    val colorScheme = MaterialTheme.colorScheme
    return remember(
        colorScheme.primary,
        colorScheme.tertiary,
        colorScheme.secondary,
        colorScheme.onSurfaceVariant,
        colorScheme.onSurface,
        colorScheme.outline
    ) {
        CodeHighlightColors(
            keyword = colorScheme.primary,
            string = colorScheme.tertiary,
            number = colorScheme.secondary,
            comment = colorScheme.onSurfaceVariant,
            defaultText = colorScheme.onSurface,
            lineNumber = colorScheme.outline
        )
    }
}

/**
 * Highlights a single line of source code using a single-pass lexical scanner.
 *
 * Returns plain [AnnotatedString] for lines exceeding 2,000 characters or non-code plain-text languages.
 */
fun highlightCodeLine(
    line: String,
    language: String,
    colors: CodeHighlightColors
): AnnotatedString {
    if (line.isEmpty() || line.length > MAX_HIGHLIGHT_LINE_LENGTH) {
        return AnnotatedString(line)
    }

    val normalizedLang = language.trim().trimStart('.').lowercase()
    val shouldHighlight = normalizedLang.isEmpty() ||
        (normalizedLang !in PLAIN_TEXT_LANGUAGES && normalizedLang in CODE_LANGUAGES)
    if (!shouldHighlight) {
        return AnnotatedString(line)
    }

    val isHashComment = normalizedLang in HASH_COMMENT_LANGUAGES
    val isDashComment = normalizedLang in DASH_COMMENT_LANGUAGES
    val isLineSlashComment = normalizedLang.isEmpty() || normalizedLang in SLASH_COMMENT_LANGUAGES
    val isBlockSlashComment = isLineSlashComment || normalizedLang == "css" || normalizedLang == "sql"
    val isXmlComment = normalizedLang in XML_COMMENT_LANGUAGES

    return buildAnnotatedString {
        val len = line.length
        var i = 0
        while (i < len) {
            val ch = line[i]

            // Single-line comments: //, #, --
            if ((isLineSlashComment && ch == '/' && i + 1 < len && line[i + 1] == '/') ||
                (isHashComment && ch == '#') ||
                (isDashComment && ch == '-' && i + 1 < len && line[i + 1] == '-')
            ) {
                withStyle(SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic)) {
                    append(line.substring(i))
                }
                break
            }

            // Inline block comment: /* ... */
            if (isBlockSlashComment && ch == '/' && i + 1 < len && line[i + 1] == '*') {
                val closeIndex = line.indexOf("*/", startIndex = i + 2)
                val end = if (closeIndex >= 0) closeIndex + 2 else len
                withStyle(SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic)) {
                    append(line.substring(i, end))
                }
                i = end
                continue
            }

            // XML/HTML comment: <!-- ... -->
            if (isXmlComment && ch == '<' && line.startsWith("<!--", startIndex = i)) {
                val closeIndex = line.indexOf("-->", startIndex = i + 4)
                val end = if (closeIndex >= 0) closeIndex + 3 else len
                withStyle(SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic)) {
                    append(line.substring(i, end))
                }
                i = end
                continue
            }

            // String literal
            if (ch == '"' || ch == '\'') {
                val end = scanStringEnd(line, i, ch)
                withStyle(SpanStyle(color = colors.string)) {
                    append(line.substring(i, end))
                }
                i = end
                continue
            }

            // Numeric literal
            if (ch.isDigit()) {
                val end = scanNumberEnd(line, i)
                withStyle(SpanStyle(color = colors.number)) {
                    append(line.substring(i, end))
                }
                i = end
                continue
            }

            // Identifier / keyword
            if (ch.isLetter() || ch == '_') {
                var end = i + 1
                while (end < len && (line[end].isLetterOrDigit() || line[end] == '_')) {
                    end++
                }
                val word = line.substring(i, end)
                val style = if (word in CODE_KEYWORDS) {
                    SpanStyle(color = colors.keyword, fontWeight = FontWeight.SemiBold)
                } else {
                    SpanStyle(color = colors.defaultText)
                }
                withStyle(style) {
                    append(word)
                }
                i = end
                continue
            }

            // Other characters (punctuation, operators, whitespace)
            var end = i + 1
            while (end < len) {
                val next = line[end]
                if (next.isLetterOrDigit() ||
                    next == '_' ||
                    next == '"' ||
                    next == '\'' ||
                    (isLineSlashComment && next == '/' && end + 1 < len && line[end + 1] == '/') ||
                    (isBlockSlashComment && next == '/' && end + 1 < len && line[end + 1] == '*') ||
                    (isHashComment && next == '#') ||
                    (isDashComment && next == '-' && end + 1 < len && line[end + 1] == '-') ||
                    (isXmlComment && next == '<' && line.startsWith("<!--", startIndex = end))
                ) {
                    break
                }
                end++
            }
            withStyle(SpanStyle(color = colors.defaultText)) {
                append(line.substring(i, end))
            }
            i = end
        }
    }
}

private fun scanStringEnd(line: String, start: Int, quote: Char): Int {
    val len = line.length
    var end = start + 1
    while (end < len) {
        val ch = line[end]
        if (ch == '\\' && end + 1 < len) {
            end += 2
        } else if (ch == quote) {
            return end + 1
        } else {
            end++
        }
    }
    return len
}

private fun scanNumberEnd(line: String, start: Int): Int {
    val len = line.length
    var end = start + 1
    if (line[start] == '0' && end < len && (line[end] == 'x' || line[end] == 'X')) {
        end++
        while (end < len && (line[end].isHexDigit() || line[end] == '_')) {
            end++
        }
        while (end < len && line[end] in INTEGER_NUMBER_SUFFIXES) {
            end++
        }
        return end
    }
    if (line[start] == '0' && end < len && (line[end] == 'b' || line[end] == 'B')) {
        end++
        while (end < len && (line[end] == '0' || line[end] == '1' || line[end] == '_')) {
            end++
        }
        while (end < len && line[end] in INTEGER_NUMBER_SUFFIXES) {
            end++
        }
        return end
    }

    while (end < len && (line[end].isDigit() || line[end] == '_')) {
        end++
    }
    if (end + 1 < len && line[end] == '.' && line[end + 1].isDigit()) {
        end += 2
        while (end < len && (line[end].isDigit() || line[end] == '_')) {
            end++
        }
    }
    if (end < len && (line[end] == 'e' || line[end] == 'E')) {
        var expEnd = end + 1
        if (expEnd < len && (line[expEnd] == '+' || line[expEnd] == '-')) {
            expEnd++
        }
        if (expEnd < len && line[expEnd].isDigit()) {
            end = expEnd + 1
            while (end < len && (line[end].isDigit() || line[end] == '_')) {
                end++
            }
        }
    }
    while (end < len && line[end] in DECIMAL_NUMBER_SUFFIXES) {
        end++
    }
    return end
}

private fun Char.isHexDigit(): Boolean =
    isDigit() || this in 'a'..'f' || this in 'A'..'F'

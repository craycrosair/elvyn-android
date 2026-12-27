package com.elvyn.app

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.elvyn.core.designsystem.Elvyn

/**
 * Lightweight, allocation-conscious syntax highlighter designed to run off the Compose main thread
 * (cached per code block content + language). Uses only the authoritative ELVYN dark palette.
 */
object SyntaxHighlighter {
    private val commonKeywords = setOf(
        "fun", "val", "var", "class", "object", "interface", "enum", "data", "sealed", "struct",
        "def", "return", "if", "else", "when", "for", "while", "do", "switch", "case", "break",
        "continue", "try", "catch", "finally", "throw", "throws", "import", "package", "from",
        "export", "const", "let", "function", "async", "await", "suspend", "override", "private",
        "public", "protected", "internal", "static", "final", "inline", "null", "nil", "none",
        "None", "true", "false", "True", "False", "this", "super", "self", "new", "auto", "void",
        "int", "long", "float", "double", "bool", "boolean", "char", "string", "String", "List",
        "Map", "Set", "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE",
        "INDEX", "JOIN", "ON", "AND", "OR", "NOT", "ORDER", "BY", "LIMIT", "AS", "INTO", "VALUES",
        "select", "from", "where", "insert", "update", "delete", "create", "table", "join", "and",
        "or", "not", "order", "by", "limit", "echo", "export", "fi", "then", "done", "esac",
    )

    private val numberRegex = Regex("^\\b\\d+(?:\\.\\d+)?(?:[fFlLuU]*)\\b")
    private val identRegex = Regex("^[A-Za-z_][A-Za-z0-9_]*")

    fun highlight(code: String, language: String): AnnotatedString {
        if (code.length > 24_000) {
            // Very large blocks render unhighlighted to guarantee smooth 120 Hz scrolling.
            return AnnotatedString(code)
        }
        val lang = language.trim().lowercase()
        val hashComment = lang in setOf("python", "py", "bash", "sh", "zsh", "shell", "yaml", "yml", "toml", "ruby", "rb")
        val sqlComment = lang == "sql"
        val slashComment = !hashComment && !sqlComment

        val keywordStyle = SpanStyle(color = Elvyn.Accent, fontWeight = FontWeight.Medium)
        val stringStyle = SpanStyle(color = Elvyn.Good)
        val numberStyle = SpanStyle(color = Elvyn.Warning)
        val commentStyle = SpanStyle(color = Elvyn.TertiaryReadable, fontStyle = FontStyle.Italic)
        val annotationStyle = SpanStyle(color = Elvyn.Warning)

        return buildAnnotatedString {
            append(code)
            var i = 0
            val n = code.length
            while (i < n) {
                val c = code[i]

                // Line comment
                if ((slashComment && c == '/' && i + 1 < n && code[i + 1] == '/') ||
                    (hashComment && c == '#') ||
                    (sqlComment && c == '-' && i + 1 < n && code[i + 1] == '-')
                ) {
                    val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                    addStyle(commentStyle, i, end)
                    i = end
                    continue
                }

                // Block comment /* ... */
                if (slashComment && c == '/' && i + 1 < n && code[i + 1] == '*') {
                    val end = code.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                    addStyle(commentStyle, i, end)
                    i = end
                    continue
                }

                // Quoted string literals
                if (c == '"' || c == '\'') {
                    val quote = c
                    var j = i + 1
                    while (j < n) {
                        if (code[j] == '\\' && j + 1 < n) {
                            j += 2
                            continue
                        }
                        if (code[j] == quote) {
                            j++
                            break
                        }
                        if (code[j] == '\n') break
                        j++
                    }
                    addStyle(stringStyle, i, j)
                    i = j
                    continue
                }

                // Annotations / decorators
                if (c == '@' && i + 1 < n && code[i + 1].isLetter()) {
                    var j = i + 1
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
                    addStyle(annotationStyle, i, j)
                    i = j
                    continue
                }

                // Numbers
                if (c.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit())) {
                    val m = numberRegex.find(code.substring(i, minOf(n, i + 32)))
                    if (m != null) {
                        addStyle(numberStyle, i, i + m.value.length)
                        i += m.value.length
                        continue
                    }
                }

                // Identifiers / keywords
                if (c.isLetter() || c == '_') {
                    val m = identRegex.find(code.substring(i, minOf(n, i + 64)))
                    if (m != null) {
                        val word = m.value
                        if (word in commonKeywords) {
                            addStyle(keywordStyle, i, i + word.length)
                        }
                        i += word.length
                        continue
                    }
                }

                i++
            }
        }
    }
}

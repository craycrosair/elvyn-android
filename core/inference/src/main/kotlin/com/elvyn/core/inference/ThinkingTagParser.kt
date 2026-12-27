package com.elvyn.core.inference

/**
 * Hardened <think>...</think> reasoning-trace parser for Qwen3 / Qwen3.5.
 * Handles split streaming tags, nested tags, multiple thinking blocks,
 * orphan closing tags, and unclosed/interrupted streams without corrupting the final answer.
 */
data class ParsedChunk(val text: String, val isThinking: Boolean)

object ThinkingTagParser {
    private const val OPEN_TAG = "<think>"
    private const val CLOSE_TAG = "</think>"

    fun split(raw: String): Pair<String, String?> {
        if (!raw.contains(OPEN_TAG) && !raw.contains(CLOSE_TAG)) {
            return raw.trim() to null
        }
        val splitter = ThinkingStreamSplitter()
        val answer = StringBuilder()
        val thinking = StringBuilder()
        for (chunk in splitter.push(raw) + splitter.flush()) {
            if (chunk.isThinking) thinking.append(chunk.text) else answer.append(chunk.text)
        }
        return answer.toString().trim() to thinking.toString().trim().ifEmpty { null }
    }
}

class ThinkingStreamSplitter {
    private var thinkDepth = 0
    private val pending = StringBuilder()

    fun push(piece: String): List<ParsedChunk> {
        pending.append(piece)
        val out = mutableListOf<ParsedChunk>()
        while (pending.isNotEmpty()) {
            val openIdx = pending.indexOf("<think>")
            val closeIdx = pending.indexOf("</think>")

            val nextIdx: Int
            val isOpen: Boolean
            when {
                openIdx >= 0 && (closeIdx < 0 || openIdx < closeIdx) -> {
                    nextIdx = openIdx
                    isOpen = true
                }
                closeIdx >= 0 -> {
                    nextIdx = closeIdx
                    isOpen = false
                }
                else -> {
                    val hold = maxOf(
                        possibleTagPrefixLength(pending, "<think>"),
                        possibleTagPrefixLength(pending, "</think>"),
                    )
                    val emitLen = pending.length - hold
                    if (emitLen > 0) {
                        out += ParsedChunk(pending.substring(0, emitLen), thinkDepth > 0)
                        pending.delete(0, emitLen)
                    }
                    break
                }
            }

            if (nextIdx > 0) {
                out += ParsedChunk(pending.substring(0, nextIdx), thinkDepth > 0)
            }
            if (isOpen) {
                pending.delete(0, nextIdx + "<think>".length)
                thinkDepth++
            } else {
                pending.delete(0, nextIdx + "</think>".length)
                if (thinkDepth > 0) thinkDepth--
            }
        }
        return out
    }

    fun flush(): List<ParsedChunk> {
        if (pending.isEmpty()) return emptyList()
        val text = pending.toString()
        pending.clear()
        return listOf(ParsedChunk(text, thinkDepth > 0))
    }

    private fun possibleTagPrefixLength(buf: CharSequence, tag: String): Int {
        val maxCheck = minOf(buf.length, tag.length - 1)
        for (len in maxCheck downTo 1) {
            var match = true
            for (i in 0 until len) {
                if (buf[buf.length - len + i] != tag[i]) {
                    match = false
                    break
                }
            }
            if (match) return len
        }
        return 0
    }
}

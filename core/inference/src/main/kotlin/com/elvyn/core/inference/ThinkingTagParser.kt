package com.elvyn.core.inference

/**
 * Tells a model's thinking from its answer. Qwen writes <think>...</think> around it, Gemma 4 <|channel>thought...<channel|>.
 * Handles split streaming tags, nested tags, multiple thinking blocks,
 * orphan closing tags, and unclosed/interrupted streams without corrupting the final answer.
 */
data class ParsedChunk(val text: String, val isThinking: Boolean)

private class Tag(val text: String, val opens: Boolean)

private val TAGS = listOf(
    Tag("<think>", opens = true),
    Tag("</think>", opens = false),
    Tag("<|channel>thought", opens = true),
    Tag("<channel|>", opens = false),
)

object ThinkingTagParser {
    fun split(raw: String): Pair<String, String?> {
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
            val next = TAGS.filter { it.text in pending }.minByOrNull { pending.indexOf(it.text) }
            if (next == null) {
                val emitLen = pending.length - TAGS.maxOf { possibleTagPrefixLength(pending, it.text) }
                if (emitLen > 0) {
                    out += ParsedChunk(pending.substring(0, emitLen), thinkDepth > 0)
                    pending.delete(0, emitLen)
                }
                break
            }
            val at = pending.indexOf(next.text)
            if (at > 0) out += ParsedChunk(pending.substring(0, at), thinkDepth > 0)
            pending.delete(0, at + next.text.length)
            thinkDepth = if (next.opens) thinkDepth + 1 else maxOf(0, thinkDepth - 1)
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

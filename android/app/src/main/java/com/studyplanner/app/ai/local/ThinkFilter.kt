package com.studyplanner.app.ai.local

/**
 * Takes a model's streamed text and removes what the person must never see: Qwen's `<think>...</think>` reasoning
 * (however it is split across chunks, and even if the closing tag only arrives much later) and the chat-format
 * end-of-turn tokens such as `<|im_end|>`. The engine is told not to think, so this is the second line of defence.
 *
 * Feed each chunk to [feed] and show what it returns; call [finish] once at the end. A piece of text that might be the
 * start of a tag (a lone "<", "<thi") is held back until the next chunk shows what it is. Text inside an unfinished
 * `<think>` is dropped. Text after a finished think block loses its leading blank lines.
 */
class ThinkFilter {
    private var buf = StringBuilder()
    private var inside = false
    private var trimLeading = true

    fun feed(chunk: String): String {
        buf.append(chunk)
        val out = StringBuilder()
        var text = buf.toString()
        while (true) {
            if (inside) {
                val i = text.indexOf(CLOSE)
                if (i >= 0) {
                    text = text.substring(i + CLOSE.length)
                    inside = false
                    trimLeading = true
                    continue
                }
                text = text.takeLast(partialPrefixLength(text, listOf(CLOSE)))
                break
            }
            var at = -1
            var marker = ""
            for (m in MARKERS) {
                val i = text.indexOf(m)
                if (i >= 0 && (at < 0 || i < at)) { at = i; marker = m }
            }
            if (at >= 0) {
                emit(out, text.substring(0, at))
                text = text.substring(at + marker.length)
                if (marker == OPEN) inside = true
                continue
            }
            val hold = partialPrefixLength(text, MARKERS)
            emit(out, text.substring(0, text.length - hold))
            text = text.takeLast(hold)
            break
        }
        buf = StringBuilder(text)
        return out.toString()
    }

    /** The end of the stream: text held back as a possible tag was only text after all. Anything in an open think is dropped. */
    fun finish(): String {
        val rest = if (inside) "" else buf.toString()
        buf = StringBuilder()
        val out = StringBuilder()
        emit(out, rest)
        return out.toString()
    }

    private fun emit(out: StringBuilder, s: String) {
        if (s.isEmpty()) return
        val t = if (trimLeading) s.trimStart() else s
        if (t.isNotEmpty()) { trimLeading = false; out.append(t) }
    }

    /** Length of the longest end of [text] that is a proper start of one of [markers]. */
    private fun partialPrefixLength(text: String, markers: List<String>): Int {
        var best = 0
        for (m in markers) {
            val max = minOf(m.length - 1, text.length)
            for (len in max downTo best + 1) {
                if (text.endsWith(m.substring(0, len))) { best = len; break }
            }
        }
        return best
    }

    companion object {
        private const val OPEN = "<think>"
        private const val CLOSE = "</think>"

        /** Tags cut out of the visible text. A stray closing tag is dropped on its own. */
        private val MARKERS = listOf(OPEN, CLOSE, "<|im_end|>", "<|im_start|>", "<|endoftext|>")

        /** The same filtering for text that is already complete. */
        fun clean(text: String): String {
            val f = ThinkFilter()
            return (f.feed(text) + f.finish()).trim()
        }
    }
}

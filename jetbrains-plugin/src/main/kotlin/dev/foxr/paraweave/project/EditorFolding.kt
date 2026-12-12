package dev.foxr.paraweave.project

data class RegionMarker(val start: Int, val end: Int, val opening: Boolean, val name: String) {
    fun preview(open: String, close: String) = (if (opening) open else close).replace("{text}", name)
}
object RegionMarkers {
    fun collect(text: String): List<RegionMarker> {
        val names = ArrayDeque<String>()
        return EditorLexer.tokens(text).mapNotNull { token ->
        if (token.kind != LexKind.COMMENT || !token.text.startsWith("#")) return@mapNotNull null
        val lineStart = text.lastIndexOf('\n', (token.start - 1).coerceAtLeast(0)) + 1
        if (text.substring(lineStart, token.start).any { !it.isWhitespace() && it != '\uFEFF' }) return@mapNotNull null
        val keyword = when {
            token.text.startsWith("#endregion") -> "#endregion"
            token.text.startsWith("#region") -> "#region"
            else -> return@mapNotNull null
        }
        if (token.text.length > keyword.length && !token.text[keyword.length].isWhitespace()) return@mapNotNull null
        val opening = keyword == "#region"
        val name = if (opening) token.text.substring(keyword.length).trim().also { names.addLast(it) }
            else if (names.isNotEmpty()) names.removeLast() else ""
        RegionMarker(token.start, token.end, opening, name)
    }.toList()
    }
}

data class FoldRegion(val start: Int, val end: Int, val placeholder: String, val comment: Boolean = false)
object EditorFolding {
    fun regions(text: String, tabSize: Int = 4, comments: Boolean = true, sections: Boolean = true,
                checkCanceled: () -> Unit = {}): List<FoldRegion> {
        val result = mutableListOf<FoldRegion>(); val stack = mutableListOf<Lexeme>()
        val tokens = EditorLexer.tokens(text, checkCanceled = checkCanceled).toList()
        tokens.forEach { t ->
            if (t.kind == LexKind.OPEN) stack += t
            if (t.kind == LexKind.CLOSE) {
                val expected = "{[("["}])".indexOf(t.text[0])].toString()
                if (stack.lastOrNull()?.text == expected) {
                    val open = stack.removeAt(stack.lastIndex)
                    if (t.end - open.start > 2) result += FoldRegion(open.start, t.end, "${open.text} ... ${t.text}")
                }
            }
        }
        data class Line(val start: Int, val end: Int, val value: String) {
            val trimmed = value.trim()
            val kind = when { trimmed.startsWith("#") -> "#"; else -> "" }
            fun indent(): Int { var n = 0; for (c in value) { if (c == ' ') n++ else if (c == '\t') n += tabSize - n % tabSize else break }; return n }
        }
        val lines = mutableListOf<Line>(); var offset = 0
        text.split('\n').forEach { value -> lines += Line(offset, offset + value.trimEnd('\r').length, value.trimEnd('\r')); offset += value.length + 1 }
        // Only whole-line # comments qualify as section headers.
        val pure = tokens.filter { it.kind == LexKind.COMMENT }.mapTo(hashSetOf()) { it.start }
        fun isComment(l: Line) = l.kind.isNotEmpty() && l.start + l.value.indexOfFirst { !it.isWhitespace() } in pure
        // Explicit regions are pure line comments, independent of comment/section folding settings.
        fun marker(line: Line): Pair<Boolean, String>? {
            if (!isComment(line)) return null
            val value = line.trimmed
            for ((keyword, opening) in listOf("#region" to true, "#endregion" to false)) {
                if (value.startsWith(keyword) && (value.length == keyword.length || value[keyword.length].isWhitespace()))
                    return opening to value.substring(keyword.length).trim()
            }
            return null
        }
        val regionStack = ArrayDeque<Line>()
        lines.forEach { line ->
            checkCanceled()
            val mark = marker(line) ?: return@forEach
            if (mark.first) regionStack.addLast(line)
            else if (regionStack.isNotEmpty()) {
                val open = regionStack.removeLast()
                val title = marker(open)!!.second.ifEmpty { "region" }
                result += FoldRegion(open.start + open.value.indexOf('#'), line.end, title)
            }
        }
        var i = 0
        while (i < lines.size) {
            checkCanceled()
            val head = lines[i]
            if (!isComment(head) || marker(head) != null) { i++; continue }
            var j = i + 1
            while (j < lines.size && isComment(lines[j]) && marker(lines[j]) == null && lines[j].kind == head.kind) j++
            var end = j - 1
            if (sections && head.trimmed.startsWith("###")) {
                var k = j; var last = end
                while (k < lines.size) {
                    checkCanceled()
                    val line = lines[k]
                    if (line.trimmed.isNotEmpty()) { if (line.indent() <= head.indent()) break; last = k }
                    k++
                }
                end = last
            }
            if (end > i && (comments || sections && head.trimmed.startsWith("###")))
                result += FoldRegion(head.start + head.value.indexOfFirst { !it.isWhitespace() }, lines[end].end, head.trimmed + "...", true)
            i = j
        }
        // Drop crossing ranges, retain proper nesting. Sections own same-start comment blocks.
        val accepted = mutableListOf<FoldRegion>()
        val active = ArrayDeque<FoldRegion>()
        result.sortedWith(compareBy<FoldRegion> { it.start }.thenByDescending { it.end }).forEach { r ->
            checkCanceled()
            while (active.isNotEmpty() && active.last().end <= r.start) active.removeLast()
            val parent = active.lastOrNull()
            if (accepted.lastOrNull()?.start != r.start && (parent == null || r.end <= parent.end)) {
                accepted += r
                active.addLast(r)
            }
        }
        return accepted
    }
}


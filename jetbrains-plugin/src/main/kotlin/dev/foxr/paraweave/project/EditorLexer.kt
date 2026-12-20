package dev.foxr.paraweave.project

enum class LexKind { SPACE, COMMENT, STRING, FORMAT, NUMBER, WORD, DIRECTIVE, MACRO, SUFFIX, PARAMETER, OP, OPEN, CLOSE, BAD }
data class Lexeme(val kind: LexKind, val start: Int, val end: Int, val text: String)

/** A tolerant, lossless tokenizer for editor presentation. The engine owns syntax validation. */
object EditorLexer {
    private val number = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

    fun tokens(
        text: CharSequence,
        startOffset: Int = 0,
        endOffset: Int = text.length,
        checkCanceled: () -> Unit = {},
    ): Sequence<Lexeme> = sequence {
        var position = startOffset
        fun peek(ahead: Int = 0) = if (position + ahead < endOffset) text[position + ahead] else '\u0000'
        fun identifierChar(char: Char) = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '_'
        fun boundary() = peek().isWhitespace() || peek() in "{}[]()=<>!#\"'@&$%," ||
            peek() == ':' && (peek(1).isWhitespace() || peek(1) in ":{}[]()=<>!#\"'@&$%,\u0000") ||
            peek() == '+' && peek(1) == '='

        fun scanQuoted(): Boolean {
            val quote = text[position++]
            while (position < endOffset && peek() !in "\r\n") {
                val char = text[position++]
                if (char == quote) return true
                if (char == '\\' && position < endOffset && peek() !in "\r\n") position++
            }
            return false
        }

        fun scanDefaultCollection(): Boolean {
            val closing = ArrayDeque<Char>()
            do {
                if (position == endOffset) return false
                checkCanceled()
                when (val char = peek()) {
                    '{', '[', '(' -> {
                        closing.addLast(when (char) { '{' -> '}'; '[' -> ']'; else -> ')' })
                        position++
                    }
                    '}', ']', ')' -> {
                        if (closing.removeLast() != char) return false
                        position++
                    }
                    '"', '\'' -> if (!scanQuoted()) return false
                    '#' -> do position++ while (position < endOffset && peek() !in "\r\n")
                    else -> position++
                }
            } while (closing.isNotEmpty())
            return true
        }

        while (position < endOffset) {
            checkCanceled()
            val start = position
            val char = peek()
            val formatted = char == 'f' && peek(1) in "\"'"
            val kind = when {
                char.isWhitespace() || char == '\uFEFF' -> {
                    do position++ while (peek().isWhitespace() || peek() == '\uFEFF')
                    LexKind.SPACE
                }
                char == '#' -> {
                    do position++ while (position < endOffset && peek() !in "\r\n")
                    LexKind.COMMENT
                }
                char in "\"'" || formatted -> {
                    if (formatted) position++
                    if (!scanQuoted()) LexKind.BAD else if (formatted) LexKind.FORMAT else LexKind.STRING
                }
                char == '$' -> {
                    position++
                    if (peek() == '{') {
                        position++
                        while (identifierChar(peek())) position++
                        while (peek() in " \t") position++
                        if (peek() == '=') {
                            position++
                            while (peek() in " \t") position++
                            when (peek()) {
                                '[' -> if (scanDefaultCollection()) {
                                    while (peek().isWhitespace()) position++
                                }
                                '"', '\'' -> scanQuoted()
                                else -> while (position < endOffset && !peek().isWhitespace() && peek() != '}') position++
                            }
                            while (peek() in " \t") position++
                        }
                        if (peek() == '}') position++
                        LexKind.PARAMETER
                    } else LexKind.BAD
                }
                char == '&' || char == '@' -> {
                    position++
                    while (identifierChar(peek())) position++
                    if (char == '&') LexKind.DIRECTIVE else LexKind.MACRO
                }
                char == '%' -> {
                    position++
                    while (identifierChar(peek())) position++
                    LexKind.SUFFIX
                }
                char in "{[(" -> {
                    position++
                    LexKind.OPEN
                }
                char in "}])" -> {
                    position++
                    LexKind.CLOSE
                }
                char in ":=<>!," || char == '+' && peek(1) == '=' -> {
                    position++
                    if (char in "+<>!" && peek() == '=' || char == ':' && peek() == ':') position++
                    LexKind.OP
                }
                else -> {
                    do position++ while (position < endOffset && !boundary())
                    val word = text.subSequence(start, position)
                    if ((char.isDigit() || char == '-') && number.matches(word)) LexKind.NUMBER else LexKind.WORD
                }
            }
            yield(Lexeme(kind, start, position, text.subSequence(start, position).toString()))
        }
    }
}

internal val fileHeaderDirectives = setOf("loc", "output_name", "modifier_file")

internal data class EditorFileHeader(val endOffset: Int, val canAddMetadata: Boolean, val hasModifier: Boolean)

internal fun readEditorFileHeader(text: CharSequence, end: Int = text.length): EditorFileHeader {
    val tokens = EditorLexer.tokens(text, endOffset = end)
        .filter { it.kind != LexKind.SPACE && it.kind != LexKind.COMMENT }.iterator()
    fun next() = if (tokens.hasNext()) tokens.next() else null

    var offset = 0
    var hasModifier = false
    var token = next()
    if (token?.text == "{") {
        offset = token.end
        token = next()
    }
    while (token != null && token.kind == LexKind.DIRECTIVE && token.text.drop(1) in fileHeaderDirectives) {
        val assignment = next()
        if (assignment?.text != "=") return EditorFileHeader(assignment?.end ?: token.end, false, hasModifier)
        val value = next()
        if (value?.kind != LexKind.STRING) {
            return EditorFileHeader(value?.end ?: assignment.end, false, hasModifier)
        }
        offset = value.end
        hasModifier = hasModifier || token.text == "&modifier_file"
        token = next()
    }
    return EditorFileHeader(offset, token == null, hasModifier)
}

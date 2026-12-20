package dev.foxr.paraweave2

internal fun readQuotedLocalizationValue(source: SourceFile, offset: Int): Pair<String, Int> {
    val token = Lexer(source, native = false, startOffset = offset).localizationValue()
    return token.text to token.end
}

internal class Parser(
    private val source: SourceFile,
    private val native: Boolean = false,
    private val literalOnly: Boolean = false,
    startOffset: Int? = null,
) {
    private val lexer = Lexer(source, native, literalOnly = literalOnly, startOffset = startOffset)
    private var lookahead: Token? = null
    private val current: Token get() = lookahead ?: lexer.next().also { lookahead = it }
    private var previousEnd = 0
    private var depth = 0
    private var definitionDepth = 0
    private var hasModifier = false
    fun read(): Expr.Block {
        val block = if (current.kind == Kind.OPEN) block() else entries(Kind.END, Location(source, 0))
        expect(Kind.END, "end of file")
        return block
    }

    fun readModifierHeader(): Entry.ModifierFile? = readHeader(stopAtModifier = true).filterIsInstance<Entry.ModifierFile>().firstOrNull()

    fun readHeader(stopAtModifier: Boolean = false): List<Entry> {
        if (lexer.peekSignificant() == '{') take()
        depth = 1
        val header = mutableListOf<Entry>()
        // Recognize the next directive without tokenizing incomplete body text.
        while (lexer.startsHeaderDirective()) {
            val entry = instruction()
            header += entry
            if (stopAtModifier && entry is Entry.ModifierFile) break
        }
        return header
    }

    fun readCollectionDefault(): Pair<Expr, Int> {
        val value = value()
        return value to previousEnd
    }

    private fun entries(end: Kind, start: Location): Expr.Block {
        if (++depth > 160) start.fail("Block nesting limit exceeded")
        val entries = mutableListOf<Entry>()
        var hasPlacement = false
        var definedNames: MutableSet<String>? = null
        while (current.kind != end) {
            if (current.kind == Kind.END) here().fail("Unclosed block")
            val entry = if (current.kind == Kind.DIRECTIVE) instruction() else member()
            if (entry is Entry.Place) {
                if (hasPlacement) entry.at.fail(singlePlacement)
                hasPlacement = true
            }
            if (entry is Entry.Define) {
                val names = definedNames ?: hashSetOf<String>().also { definedNames = it }
                for ((name, definition) in entry.definitions) {
                    if (!names.add(name)) definition.at.fail("Duplicate definition '$name' in the same scope")
                }
            }
            entries += entry
            if (!native) requireWhitespace(end)
        }
        depth--
        return Expr.Block(entries, start)
    }

    private fun block(): Expr.Block {
        val start = at(expect(Kind.OPEN, "'{'"))
        val result = entries(Kind.CLOSE, start)
        expect(Kind.CLOSE, "'}'")
        return result
    }

    private fun member(): Entry {
        if (native && current.kind !in literalKinds) return Entry.Item(value())
        val key = key()
        val existing = if (current.kind == Kind.COLON) {
            val colon = take()
            if (current.kind != Kind.WORD || current.text != "existing") at(colon).fail(colonAssignment)
            take()
            if (literalOnly || !hasModifier) at(colon).fail("': existing' requires an '&modifier_file' header")
            true
        } else false
        if (current.kind != Kind.OPERATOR) {
            if (native) return Entry.Item(Expr.Atom(key.name))
            key.name.at.fail("Expected a member operator after the key")
        }
        val op = take().text
        if (literalOnly && op != "=") key.name.at.fail("An object default requires '=' for its members")
        val marker = current
        val value = if (marker.kind == Kind.DIRECTIVE && marker.text in setOf("delete", "bare")) {
            if (op != "=") at(marker).fail("The member marker requires '='")
            take()
            if (marker.text == "delete") Expr.Delete(at(marker)) else Expr.Bare(at(marker))
        } else {
            value()
        }
        return Entry.Field(key, op, value, existing)
    }

    private fun key(): Key {
        val name = name()
        val suffix = if (current.kind == Kind.PERCENT && current.start == previousEnd) {
            take()
            if (current.start != previousEnd) here().fail("Write the virtual suffix immediately after '%'")
            val suffix = name()
            if (suffix is Name.Literal) {
                if (suffix.text.isEmpty()) suffix.at.fail("A virtual suffix cannot be empty")
                if (!suffix.quoted && !bareSuffix.matches(suffix.text)) {
                    suffix.at.fail("Quote a virtual suffix that is not an identifier or an integer")
                }
            }
            suffix
        } else {
            null
        }
        return Key(name, suffix)
    }

    private fun value(): Expr =
        when (current.kind) {
            Kind.OPEN -> block()
            Kind.PAREN -> array(ArrayKind.BRACES, Kind.END_PAREN)
            Kind.LIST -> array(ArrayKind.BRACKETS, Kind.END_LIST)
            Kind.AT -> macro()
            Kind.WORD, Kind.PERCENT, Kind.PARAMETER -> {
                val firstKind = current.kind
                val value = bareName(allowPercent = true)
                val reference = (value as? Name.Formatted)?.parts?.singleOrNull() as? FormatPart.Parameter
                if (firstKind == Kind.PARAMETER && reference != null) {
                    Expr.Parameter(reference)
                } else {
                    requireScalarDefaults(value)
                    Expr.Atom(value)
                }
            }
            in literalKinds -> Expr.Atom(name())
            else -> here().fail("Expected a PDX value")
        }

    private fun array(kind: ArrayKind, end: Kind): Expr.Array {
        val start = at(take())
        if (++depth > 160) start.fail("Array nesting limit exceeded")
        val items = mutableListOf<Expr>()
        while (current.kind != end) {
            if (current.kind == Kind.END) here().fail("Unclosed array")
            items += value()
            requireWhitespace(end)
        }
        take()
        depth--
        return Expr.Array(kind, items, start)
    }

    private fun requireWhitespace(end: Kind) {
        if (current.kind == Kind.COMMA) here().fail("Separate data entries with whitespace")
        if (current.kind != end && current.kind != Kind.END && current.start == previousEnd) {
            here().fail("Expected whitespace between data entries")
        }
    }

    private fun macro(): Expr.Macro {
        val start = at(take())
        if (current.start != previousEnd) here().fail("Write the macro name immediately after '@'")
        val first = readIdentifier("macro name")
        val reference = if (accept(Kind.QUALIFY)) first else null
        val macro = if (reference == null) first else readIdentifier("macro name")
        val arguments = mutableListOf<MacroArgument>()
        if (current.kind == Kind.PAREN && current.start == previousEnd) {
            take()
            if (++depth > 160) start.fail("Macro argument nesting limit exceeded")
            val named = hashSetOf<String>()
            while (current.kind != Kind.END_PAREN) {
                val at = here()
                val name = if (current.kind == Kind.WORD && lexer.peekSignificant() == '=') {
                    readIdentifier("argument name").also {
                        assignment()
                        if (!named.add(it)) at.fail("Duplicate argument '$it'")
                    }
                } else {
                    if (named.isNotEmpty()) at.fail("Positional arguments must precede named arguments")
                    null
                }
                arguments += MacroArgument(name, value(), at)
                if (current.kind != Kind.END_PAREN) expect(Kind.COMMA, "',' or ')'")
            }
            take()
            depth--
        }
        return Expr.Macro(reference, macro, arguments, start)
    }

    private fun instruction(): Entry {
        val token = take()
        val start = at(token)
        assignment()
        return when (token.text) {
            "define" -> Entry.Define(definitionBlock(), start)
            "use" -> Entry.Use(value(), start)
            "bare" -> Entry.Bare(value(), start)
            "repeat" -> {
                val fields = fieldBlock()
                val invalid = fields.keys - setOf("items", "default", "template")
                if (invalid.isNotEmpty()) start.fail("Unknown repeat field '" + invalid.first() + "'")
                Entry.Repeat(
                    fields["items"] ?: start.fail("Repeat requires an 'items' field"),
                    fields["default"],
                    fields["template"] ?: start.fail("Repeat requires a 'template' field"),
                    start,
                )
            }
            "replace" -> {
                if (expect(Kind.WORD, "'true'").text != "true") start.fail("Use '&replace = true'")
                Entry.Replace(start)
            }
            "delete" -> Entry.Delete(list(::key), start)
            "keep" -> Entry.Keep(list(::key), start)
            "delete_all", "keep_all" -> {
                val names = list {
                    val name = name()
                    if (current.kind == Kind.PERCENT) {
                        here().fail("'&${token.text}' expects a key name without a virtual suffix")
                    }
                    name
                }
                if (token.text == "delete_all") Entry.DeleteAll(names, start) else Entry.KeepAll(names, start)
            }
            "unique" -> Entry.Unique(list(::key), start)
            "before", "after" -> {
                if (depth == 1) start.fail("'&${token.text}' belongs inside a keyed object")
                val kind = if (token.text == "before") PlacementKind.BEFORE else PlacementKind.AFTER
                Entry.Place(kind, key(), start)
            }
            "position" -> {
                if (depth == 1) start.fail("'&position' belongs inside a keyed object")
                val position = expect(Kind.WORD, "'first' or 'last' for '&position'")
                val kind = when (position.text) {
                    "first" -> PlacementKind.FIRST
                    "last" -> PlacementKind.LAST
                    else -> at(position).fail("'&position' requires 'first' or 'last'")
                }
                Entry.Place(kind, null, start)
            }
            "import" -> Entry.Import(list {
                val id = readString("quoted reference identifier")
                ImportId(id.text, at(id))
            }, start)
            "export" -> Entry.Export(readString("quoted reference identifier").text, start)
            "modifier_file" -> {
                if (depth != 1) start.fail("'&modifier_file' belongs in the data file header")
                val path = readString("quoted modifier file path").text
                hasModifier = true
                Entry.ModifierFile(path, start)
            }
            "loc", "output_name" -> {
                if (depth != 1) start.fail("'&${token.text}' belongs in the data file header")
                val value = readString("quoted value for '&${token.text}'").text
                if (token.text == "loc") Entry.Localization(value, start) else Entry.OutputName(value, start)
            }
            "get_object", "get_object_all" -> getObject(start, token.text == "get_object_all")
            else -> start.fail("Unknown directive '&" + token.text + "'")
        }
    }

    private fun definitionBlock(): Map<String, Definition> {
        val start = at(expect(Kind.OPEN, "'{' after '&define'"))
        if (++depth > 160) start.fail("Block nesting limit exceeded")
        val definitions = linkedMapOf<String, Definition>()
        while (current.kind != Kind.CLOSE) {
            val at = here()
            val name = readIdentifier("definition name")
            val parameters = if (accept(Kind.PAREN)) signature() else emptyMap()
            assignment()
            definitionDepth++
            val body = try {
                value()
            } finally {
                definitionDepth--
            }
            if (definitions.put(name, Definition(parameters, body, at)) != null) at.fail("Duplicate definition '$name' in the same scope")
            requireWhitespace(Kind.CLOSE)
        }
        take()
        depth--
        return definitions
    }

    private fun signature(): Map<String, FormalParameter> {
        val parameters = linkedMapOf<String, FormalParameter>()
        while (current.kind != Kind.END_PAREN) {
            val argAt = here()
            val parameter = readIdentifier("parameter name")
            val default = if (current.kind == Kind.OPERATOR && current.text == "=") {
                take()
                value().also { if (!it.isLiteralDefault()) it.at.fail("A signature default must be a literal value") }
            } else null
            if (parameters.put(parameter, FormalParameter(default)) != null) argAt.fail("Duplicate parameter '$parameter'")
            if (current.kind != Kind.END_PAREN) expect(Kind.COMMA, "',' or ')' in the parameter signature")
        }
        take()
        return parameters
    }

    private fun Expr.isLiteralDefault(): Boolean = when (this) {
        is Expr.Atom -> name is Name.Literal
        is Expr.Array -> items.all { it.isLiteralDefault() }
        is Expr.Block -> entries.all {
            it is Entry.Field && !it.existing && it.operator == "=" && it.key.name is Name.Literal &&
                (it.key.suffix == null || it.key.suffix is Name.Literal) && it.value.isLiteralDefault()
        }
        else -> false
    }

    private fun getObject(at: Location, all: Boolean): Entry.GetObject {
        val directive = if (all) "&get_object_all" else "&get_object"
        expect(Kind.OPEN, "'{' after '$directive'")
        if (++depth > 160) at.fail("Block nesting limit exceeded")
        val seen = hashSetOf<String>()
        var file: Expr? = null
        var path: List<Key>? = null
        var rename: Key? = null
        var overlay: Expr.Block? = null
        var filter: ObjectFilter? = null
        while (current.kind != Kind.CLOSE) {
            val fieldAt = here()
            val field = readIdentifier("$directive member name")
            if (!seen.add(field)) fieldAt.fail("Duplicate '$directive' member '$field'")
            assignment()
            when (field) {
                "file" -> file = value()
                "path" -> path = buildList {
                    add(key())
                    while (accept(Kind.QUALIFY)) add(key())
                }
                "rename" -> {
                    if (all) fieldAt.fail("'$directive' does not support 'rename'")
                    rename = key()
                }
                "filter" -> {
                    if (!all) fieldAt.fail("'$directive' does not support 'filter'")
                    filter = objectFilter()
                }
                "with" -> overlay = block()
                else -> fieldAt.fail("Unknown '$directive' member '$field'")
            }
            requireWhitespace(Kind.CLOSE)
        }
        take()
        depth--
        if (file == null && !hasModifier) at.fail("'$directive' requires a 'file' member outside a modifier file")
        if (path == null && !all) at.fail("'$directive' requires a 'path' member")
        return Entry.GetObject(file, path.orEmpty(), rename, overlay, all, filter, at)
    }

    private fun objectFilter(): ObjectFilter {
        val start = at(expect(Kind.OPEN, "'{' after 'filter'"))
        if (++depth > 160) start.fail("Block nesting limit exceeded")
        val members = mutableMapOf<String, List<Key>>()
        while (current.kind != Kind.CLOSE) {
            val memberAt = here()
            val name = readIdentifier("filter member name")
            if (name != "require" && name != "exclude") memberAt.fail("Unknown 'filter' member '$name'")
            if (name in members) memberAt.fail("Duplicate 'filter' member '$name'")
            assignment()
            members[name] = list(::key)
            requireWhitespace(Kind.CLOSE)
        }
        take()
        depth--
        return ObjectFilter(members["require"].orEmpty(), members["exclude"].orEmpty())
    }

    private fun fieldBlock(): Map<String, Expr> {
        val fields = linkedMapOf<String, Expr>()
        for (entry in block().entries) {
            val literal = (entry as? Entry.Field)?.key?.name as? Name.Literal
            if (entry !is Entry.Field || entry.existing || literal == null || literal.quoted || entry.key.suffix != null || entry.operator != "=") {
                entry.at.fail("Expected a named field with '='")
            }
            if (fields.put(literal.text, entry.value) != null) entry.at.fail("Duplicate field '" + literal.text + "'")
        }
        return fields
    }

    private fun <T> list(element: () -> T): List<T> {
        expect(Kind.LIST, "'['")
        val elements = mutableListOf<T>()
        while (current.kind != Kind.END_LIST) {
            if (current.kind == Kind.END) here().fail("Unclosed list")
            elements += element()
            accept(Kind.COMMA)
        }
        take()
        return elements
    }

    private fun readString(expected: String): Token {
        if (current.kind != Kind.QUOTED && current.kind != Kind.BARE_STRING) here().fail("Expected $expected")
        return take()
    }

    private fun readIdentifier(expected: String): String {
        val token = expect(Kind.WORD, expected)
        if (!identifier.matches(token.text)) at(token).fail("Invalid $expected '" + token.text + "'")
        return token.text
    }

    private fun assignment() {
        val operator = expect(Kind.OPERATOR, "'='")
        if (operator.text != "=") at(operator).fail("Expected '='")
    }

    private fun name(): Name {
        val token = current
        val start = at(token)
        return when (token.kind) {
            Kind.WORD, Kind.PARAMETER -> bareName(allowPercent = false).also(::requireScalarDefaults)
            Kind.BARE_STRING, Kind.QUOTED -> {
                take()
                Name.Literal(token.text, token.kind == Kind.QUOTED, start)
            }
            Kind.FORMAT_BARE, Kind.FORMAT_QUOTED -> {
                take()
                Name.Formatted(parseFormat(token), token.kind == Kind.FORMAT_QUOTED, start)
            }
            else -> start.fail("Expected a PDX key or value")
        }
    }

    private fun requireScalarDefaults(name: Name) {
        if (name !is Name.Formatted) return
        for (part in name.parts) {
            if (part is FormatPart.Parameter && part.defaultValue != null && part.defaultValue !is Expr.Atom) {
                part.at.fail("A collection default requires a standalone parameter reference")
            }
        }
    }

    private fun bareName(allowPercent: Boolean): Name {
        fun continues() = current.start == previousEnd &&
            (current.kind == Kind.WORD || current.kind == Kind.PARAMETER || allowPercent && current.kind == Kind.PERCENT)

        val first = take()
        val start = at(first)
        if (first.kind != Kind.PARAMETER && !continues()) return Name.Literal(first.text, false, start)

        val parts = mutableListOf<FormatPart>()
        var formatted = false
        fun add(token: Token) {
            if (token.kind == Kind.PARAMETER) {
                formatted = true
                parts += requireNotNull(token.parameter)
            } else {
                parts += FormatPart.Text(token.text)
            }
        }
        add(first)
        while (continues()) add(take())
        return if (formatted) {
            Name.Formatted(parts, false, start)
        } else {
            Name.Literal(parts.joinToString("") { (it as FormatPart.Text).text }, false, start)
        }
    }

    private fun parseFormat(token: Token): List<FormatPart> {
        val parts = mutableListOf<FormatPart>()
        val text = StringBuilder()
        val format = token.text
        val parameterLexer = Lexer(source, native = false, text = format) { offset ->
            token.offsets.getOrNull(offset) ?: token.end - 1
        }
        var index = 0
        fun flush() {
            if (text.isNotEmpty()) {
                parts += FormatPart.Text(text.toString())
                text.clear()
            }
        }
        while (index < format.length) {
            when {
                format.startsWith("$$", index) -> {
                    text.append('$')
                    index++
                }
                format[index] == '$' && format.getOrNull(index + 1) == '{' -> {
                    val parameter = parameterLexer.parameter(index, allowCollection = false)
                    flush()
                    parts += requireNotNull(parameter.parameter).also(::checkParameterReference)
                    index = parameter.end - 1
                }
                else -> text.append(format[index])
            }
            index++
        }
        flush()
        return parts
    }

    private fun here() = at(current)
    private fun at(token: Token) = Location(source, token.start)

    private fun expect(kind: Kind, expected: String): Token {
        if (current.kind == Kind.COLON) here().fail(colonAssignment)
        if (current.kind != kind) here().fail("Expected $expected")
        return take()
    }

    private fun accept(kind: Kind): Boolean {
        if (current.kind != kind) return false
        take()
        return true
    }

    private fun take(): Token {
        val token = current
        token.parameter?.let(::checkParameterReference)
        previousEnd = token.end
        lookahead = null
        return token
    }

    private fun checkParameterReference(parameter: FormatPart.Parameter) {
        if (definitionDepth > 0 && parameter.defaultValue != null) {
            parameter.at.fail("Declare parameter defaults in the '&define' signature")
        }
    }

    private companion object {
        const val colonAssignment = "Use '=' for EFDF assignment"
        val literalKinds = setOf(Kind.WORD, Kind.BARE_STRING, Kind.QUOTED, Kind.FORMAT_BARE, Kind.FORMAT_QUOTED)
    }
}

private enum class Kind {
    END, WORD, QUOTED, BARE_STRING, FORMAT_QUOTED, FORMAT_BARE, OPERATOR,
    OPEN, CLOSE, LIST, END_LIST, PAREN, END_PAREN, AT, PARAMETER, PERCENT, DIRECTIVE, QUALIFY, COLON, COMMA,
}

private data class Token(
    val kind: Kind,
    val start: Int,
    val end: Int,
    val text: String = "",
    val offsets: List<Int> = emptyList(),
    val parameter: FormatPart.Parameter? = null,
)

private class Lexer(
    private val source: SourceFile,
    private val native: Boolean,
    private val text: String = source.text,
    private val literalOnly: Boolean = false,
    startOffset: Int? = null,
    private val sourceOffset: (Int) -> Int = { it },
) {
    private var index = startOffset ?: if (text.startsWith('\uFEFF')) 1 else 0

    fun localizationValue(): Token {
        val start = index++
        check(text[start] == '"')
        return quoted(start, '"', formatted = false, localization = true)
    }

    fun peekSignificant(): Char {
        while (index < text.length) {
            when {
                text[index].isWhitespace() -> index++
                text[index] == '#' -> while (index < text.length && text[index] !in "\n\r") index++
                else -> return text[index]
            }
        }
        return '\u0000'
    }

    fun startsHeaderDirective(): Boolean {
        if (peekSignificant() != '&') return false
        val start = index + 1
        var end = start
        while (end < text.length && text[end].isDirectiveChar()) end++
        return text.substring(start, end) in headerDirectives
    }

    fun next(): Token {
        peekSignificant()
        if (index < text.length) {
            val start = index
            val char = text[index++]
            if (char == '"' || !native && char == '\'') return quoted(start, char, false)
            if (!native && char == 'f' && peek() in "\"'") {
                if (literalOnly) fail(start, "Collection defaults can contain only literal values")
                return quoted(start, text[index++], true)
            }
            when (char) {
                '{' -> return Token(Kind.OPEN, start, index)
                '}' -> return Token(Kind.CLOSE, start, index)
                '[' -> return Token(Kind.LIST, start, index)
                ']' -> return Token(Kind.END_LIST, start, index)
                '=', '>', '<', '!' -> {
                    if (char != '=' && peek() == '=') index++
                    if (char == '!' && index == start + 1) fail(start, "Expected '!='")
                    return Token(Kind.OPERATOR, start, index, text.substring(start, index))
                }
            }
            if (!native) {
                if (literalOnly && char in "@&$") fail(start, "Collection defaults can contain only literal values")
                when (char) {
                    '(' -> return Token(Kind.PAREN, start, index)
                    ')' -> return Token(Kind.END_PAREN, start, index)
                    '@' -> return Token(Kind.AT, start, index)
                    '$' -> return parameter(start)
                    '%' -> return Token(Kind.PERCENT, start, index, "%")
                    ',' -> return Token(Kind.COMMA, start, index)
                    ':' -> {
                        if (peek() == ':') {
                            index++
                            return Token(Kind.QUALIFY, start, index)
                        }
                        return Token(Kind.COLON, start, index)
                    }
                    '&' -> {
                        while (index < text.length && text[index].isDirectiveChar()) index++
                        if (index == start + 1) fail(start, "Expected a directive name after '&'")
                        return Token(Kind.DIRECTIVE, start, index, text.substring(start + 1, index))
                    }
                    '+' -> if (peek() == '=') {
                        index++
                        return Token(Kind.OPERATOR, start, index, "+=")
                    }
                }
            }
            while (index < text.length && wordContinues()) index++
            if (!native && char == '|' && index == start + 1) fail(start, "Fallback syntax is unavailable")
            return Token(Kind.WORD, start, index, text.substring(start, index))
        }
        return Token(Kind.END, index, index)
    }

    private fun wordContinues(): Boolean {
        val char = text[index]
        if (char.isWhitespace() || char in "{}[]=<>!#\"") return false
        if (native) return true
        if (char in "'@&\$%,()") return false
        return when (char) {
            ':' -> index + 1 < text.length && text[index + 1].let { !it.isWhitespace() && it !in ":{}=<>!#\"'@&\$[],()" }
            '+' -> index + 1 == text.length || text[index + 1] != '='
            else -> true
        }
    }

    fun parameter(start: Int, allowCollection: Boolean = true): Token {
        index = start + 1
        if (peek() != '{') fail(start, "Use a braced parameter reference or '%' for a virtual suffix")
        val nameStart = ++index
        while (peek().let { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }) index++
        val name = text.substring(nameStart, index)
        if (!identifier.matches(name)) fail(nameStart, "Expected a parameter name")
        skipParameterSpace()
        val default = if (peek() == '=') readParameterDefault(allowCollection) else null
        if (peek() != '}') fail(index, "Expected '}' after the parameter reference")
        index++
        return Token(Kind.PARAMETER, start, index, parameter = FormatPart.Parameter(name, default, location(start)))
    }

    private fun readParameterDefault(allowCollection: Boolean): Expr {
        index++
        skipParameterSpace()
        val start = index
        if (peek() == '[') {
            if (!allowCollection) fail(start, "A collection default requires a standalone parameter reference")
            val (value, end) = Parser(source, literalOnly = true, startOffset = start).readCollectionDefault()
            index = end
            while (peek().isWhitespace()) index++
            return value
        }
        val value = if (peek() in "\"'") {
            val literal = quoted(start, text[index++], formatted = false)
            Name.Literal(literal.text, literal.kind == Kind.QUOTED, location(start))
        } else {
            while (index < text.length && peek() != '}' && !peek().isWhitespace()) index++
            val number = text.substring(start, index)
            if (!defaultNumber.matches(number)) {
                fail(start, "A parameter default requires a number, quoted text, or a literal array in '[]'")
            }
            Name.Literal(number, quoted = false, location(start))
        }
        skipParameterSpace()
        return Expr.Atom(value)
    }

    private fun skipParameterSpace() {
        while (peek() == ' ' || peek() == '\t') index++
    }

    private fun quoted(start: Int, delimiter: Char, formatted: Boolean, localization: Boolean = false): Token {
        val value = StringBuilder()
        val offsets = if (formatted) mutableListOf<Int>() else null
        while (index < text.length) {
            val position = index
            val char = text[index++]
            if (char == delimiter && (!localization || endsLocalizationLine())) {
                val kind = when {
                    formatted && delimiter == '\'' -> Kind.FORMAT_BARE
                    formatted -> Kind.FORMAT_QUOTED
                    delimiter == '\'' -> Kind.BARE_STRING
                    else -> Kind.QUOTED
                }
                return Token(kind, start, index, value.toString(), offsets.orEmpty())
            }
            if (char.code < 32) fail(position, "Control character in string")
            offsets?.add(position)
            value.append(if (char == '\\') escape(position) else char)
        }
        fail(start, "Unclosed string")
    }

    private fun endsLocalizationLine(): Boolean {
        var tail = index
        while (tail < text.length && text[tail] in " \t") tail++
        return tail == text.length || text[tail] in "#\r\n"
    }

    private fun escape(start: Int): Char {
        if (index == text.length) fail(start, "Unclosed string escape")
        return when (val escaped = text[index++]) {
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'b' -> '\b'
            'f' -> '\u000c'
            '"', '\'', '\\', '/' -> escaped
            'u' -> {
                if (index + 4 > text.length) fail(start, "Expected four hexadecimal digits")
                val code = text.substring(index, index + 4).toIntOrNull(16)
                    ?: fail(start, "Expected four hexadecimal digits")
                index += 4
                code.toChar()
            }
            else -> if (native) {
                // Preserve original quoted PDX escapes as a backslash followed by the next character.
                index--
                '\\'
            } else {
                fail(start, "Unknown escape sequence")
            }
        }
    }

    private fun peek(): Char = text.getOrElse(index) { '\u0000' }
    private fun Char.isDirectiveChar(): Boolean = isLetterOrDigit() || this == '_'
    private fun location(offset: Int): Location = Location(source, sourceOffset(offset))
    private fun fail(offset: Int, message: String): Nothing = location(offset).fail(message)

    private companion object {
        val headerDirectives = setOf("loc", "output_name", "modifier_file")
        val defaultNumber = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    }
}

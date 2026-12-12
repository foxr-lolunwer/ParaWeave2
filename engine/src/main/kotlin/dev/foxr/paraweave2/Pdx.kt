package dev.foxr.paraweave2

internal fun isNativeWord(text: String): Boolean =
    text.isNotEmpty() && text.none { it.isWhitespace() || it.code < 32 || it in "{}=<>!#\"" }

internal class Lifter(private val forceVirtualKeys: Set<String>, virtualObjectKeys: Set<String>) {
    private val objectKeys = virtualObjectKeys.mapTo(hashSetOf()) { it.lowercase() }

    fun lift(block: Expr.Block): PdxValue.Block = liftBlock(block, nativeEmpty = false)

    private fun liftBlock(block: Expr.Block, nativeEmpty: Boolean): PdxValue.Block {
        val entries = block.entries.map { entry ->
            val atom = (entry as? Entry.Item)?.value as? Expr.Atom
            if (atom == null) entry else Entry.Field(Key(atom.name), "=", Expr.Bare(atom.at))
        }
        val fields = entries.filterIsInstance<Entry.Field>()
        val forcedObjects = fields.map { field ->
            val value = field.value as? Expr.Block
            field.key.name.literal().text.lowercase() in objectKeys && value != null && !isNativeArray(value)
        }
        val occurrences = HashMap<String, Int>()
        for (field in fields) {
            val name = field.key.name.literal().text
            occurrences[name] = (occurrences[name] ?: 0) + 1
        }

        val preferred = HashMap<String, MutableMap<String, Int>>()
        val named = arrayOfNulls<String>(fields.size)
        for ((index, field) in fields.withIndex()) {
            val name = field.key.name.literal().text
            if (occurrences.getValue(name) == 1 && name !in forceVirtualKeys && !forcedObjects[index]) continue
            val label = label(field.value) ?: continue
            named[index] = label
            val siblings = preferred.getOrPut(name) { hashMapOf() }
            siblings[label] = (siblings[label] ?: 0) + 1
        }

        val ambiguous = mutableSetOf<KeyId>()
        for ((name, labels) in preferred) {
            labels.filterValues { it > 1 }.keys.forEach { ambiguous += KeyId(name, it) }
        }

        val nextNumber = HashMap<KeyId, Int>()
        val originalKeys = hashMapOf<KeyId, KeyId>()
        var fieldIndex = 0
        val lifted = entries.map { entry ->
            when (entry) {
                is Entry.Field -> {
                    val name = entry.key.name.literal()
                    val autoForced = forcedObjects[fieldIndex]
                    val label = named[fieldIndex++]
                    val repeated = occurrences.getValue(name.text) > 1
                    val virtual = repeated || name.text in forceVirtualKeys || autoForced
                    val suffix = when {
                        !virtual -> null
                        label != null && preferred[name.text]?.get(label) == 1 -> label
                        else -> {
                            val group = KeyId(name.text, label)
                            val reserved = preferred[name.text].orEmpty()
                            var number = nextNumber.getOrDefault(group, 1)
                            var candidate: String
                            do {
                                candidate = if (label == null) number.toString() else "${label}_$number"
                                number++
                            } while (candidate in reserved)
                            nextNumber[group] = number
                            candidate
                        }
                    }
                    val key = KeyId(name.text, suffix)
                    if (!repeated && autoForced && name.text !in forceVirtualKeys) originalKeys[KeyId(name.text)] = key
                    PdxEntry.Field(key, name.quoted, entry.operator, liftValue(entry.value))
                }
                is Entry.Item -> PdxEntry.Item(liftValue(entry.value))
                else -> entry.at.fail("Expected a native PDX member")
            }
        }
        return PdxValue.Block(lifted, ambiguousKeys = ambiguous, nativeEmpty = nativeEmpty, originalKeys = originalKeys)
    }

    private fun label(value: Expr): String? {
        if (value !is Expr.Block) return null
        val field = value.entries.filterIsInstance<Entry.Field>().singleOrNull {
            it.operator == "=" && it.key.name.literal().text == "name"
        }
        return ((field?.value as? Expr.Atom)?.name as? Name.Literal)?.text?.takeIf {
            it.isNotEmpty() && it.none { char -> char.code < 32 }
        }
    }

    private fun liftValue(value: Expr): PdxValue = when (value) {
        is Expr.Atom -> value.name.literal().let { PdxValue.Atom(it.text, it.quoted) }
        is Expr.Block -> if (isNativeArray(value)) {
            PdxValue.Array(ArrayKind.BRACES, value.entries.map { liftValue((it as Entry.Item).value) })
        } else {
            liftBlock(value, nativeEmpty = value.entries.isEmpty())
        }
        is Expr.Bare -> PdxValue.Bare
        else -> value.at.fail("Expected a native PDX value")
    }

    private fun isNativeArray(value: Expr.Block): Boolean = value.entries.isNotEmpty() && value.entries.all { it is Entry.Item }

    private fun Name.literal(): Name.Literal = this as? Name.Literal ?: at.fail("Expected a literal PDX name")
}

internal fun render(block: PdxValue.Block, efdf: Boolean): String = PdxWriter(efdf).render(block)

private class PdxWriter(private val efdf: Boolean) {
    private val output = StringBuilder()

    fun render(block: PdxValue.Block): String {
        entries(block, 0)
        return output.toString()
    }

    private fun atom(text: String, quoted: Boolean, key: Boolean = false) {
        if (quoted) {
            output.appendQuoted(text, '"')
        } else if (efdf && (!isEfdfWord(text) || key && '%' in text)) {
            output.appendQuoted(text, '\'')
        } else {
            output.append(text)
        }
    }

    private fun entries(record: PdxValue.Block, level: Int) {
        for (entry in record.entries) {
            val value = when (entry) {
                is PdxEntry.Field -> {
                    if (entry.key in record.finalDeletes) continue
                    val current = entry.value ?: continue
                    val uniqueAt = record.finalUniques[entry.key]
                    if (uniqueAt == null) current else unique(current, entry.key, uniqueAt)
                }
                is PdxEntry.Item -> entry.value
            }
            indent(level)
            if (entry is PdxEntry.Field) {
                atom(entry.key.name, entry.quoted, key = true)
                val suffix = entry.key.suffix
                if (efdf && suffix != null) {
                    output.append('%')
                    if (bareSuffix.matches(suffix)) output.append(suffix) else output.appendQuoted(suffix, '"')
                }
                if (value == PdxValue.Bare) {
                    if (efdf) output.append(" = &bare")
                    output.append('\n')
                    continue
                }
                output.append(' ').append(entry.operator).append(' ')
            } else if (efdf) {
                output.append("&bare: ")
            }
            value(value, level)
            output.append('\n')
        }
    }

    private fun unique(value: PdxValue, key: KeyId, at: Location): PdxValue.Array {
        val array = value as? PdxValue.Array ?: at.fail("The '&unique' target '$key' must be an array")
        val seen = HashSet<PdxValue.Atom>()
        val items = array.items.filter {
            val item = it as? PdxValue.Atom ?: at.fail("The '&unique' target '$key' must contain only scalar elements")
            seen.add(item)
        }
        return array.copy(items = items)
    }

    private fun value(value: PdxValue, level: Int) {
        when (value) {
            is PdxValue.Atom -> atom(value.text, value.quoted)
            is PdxValue.Block -> {
                output.append('{')
                if (value.entries.any {
                        it is PdxEntry.Item || it is PdxEntry.Field && it.value != null && it.key !in value.finalDeletes
                    }
                ) {
                    output.append('\n')
                    entries(value, level + 1)
                    indent(level)
                }
                output.append('}')
            }
            is PdxValue.Array -> {
                val (open, close) = when {
                    value.kind == ArrayKind.BRACKETS -> '[' to ']'
                    efdf -> '(' to ')'
                    else -> '{' to '}'
                }
                output.append(open)
                if (!efdf && value.items.isNotEmpty()) {
                    if (open == '{') output.append(' ')
                    for ((index, item) in value.items.withIndex()) {
                        if (index > 0) output.append(' ')
                        value(item, level)
                    }
                    if (close == '}') output.append(' ')
                } else if (value.items.isNotEmpty()) {
                    output.append('\n')
                    for (item in value.items) {
                        indent(level + 1)
                        value(item, level + 1)
                        output.append('\n')
                    }
                    indent(level)
                }
                output.append(close)
            }
            PdxValue.Bare -> error("Bare marker outside a keyed entry")
        }
    }

    private fun indent(level: Int) {
        repeat(level) { output.append("    ") }
    }
}

private fun isEfdfWord(text: String): Boolean =
    isNativeWord(text) && text.none { it in "'@&\$[],()" } &&
        !text.startsWith(':') && !text.endsWith(':') && "::" !in text && text != "|"

private fun StringBuilder.appendQuoted(text: String, delimiter: Char) {
    append(delimiter)
    for (char in text) {
        when (char) {
            delimiter, '\\' -> append('\\').append(char)
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            else -> if (char.code < 32) {
                append("\\u").append(char.code.toString(16).padStart(4, '0'))
            } else {
                append(char)
            }
        }
    }
    append(delimiter)
}

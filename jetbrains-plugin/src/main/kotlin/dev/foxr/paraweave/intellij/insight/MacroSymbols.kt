package dev.foxr.paraweave.intellij.insight

import dev.foxr.paraweave.project.EditorLexer
import dev.foxr.paraweave.project.Lexeme
import dev.foxr.paraweave.project.LexKind

internal data class FormalSymbol(val name: String, val offset: Int, val default: String?) {
    val label get() = if (default == null) name else "$name = $default"
}

internal data class MacroSymbol(
    val name: String,
    val offset: Int,
    val parameters: List<FormalSymbol>,
    val scope: IntRange,
    val body: IntRange,
)

internal data class ArgumentSymbol(val name: String?, val token: Lexeme?, val span: IntRange)

internal data class MacroCall(
    val namespace: String?, val name: String, val token: Lexeme, val nameRange: IntRange,
    val open: Int?, val end: Int, val arguments: List<ArgumentSymbol>,
) {
    fun argumentAt(offset: Int): ArgumentSymbol? = arguments.firstOrNull { offset in it.span }
}

internal sealed interface MacroUsage {
    val range: IntRange
    data class Call(val call: MacroCall) : MacroUsage { override val range get() = call.nameRange }
    data class Argument(val call: MacroCall, val name: String, override val range: IntRange) : MacroUsage
    data class Parameter(val name: String, override val range: IntRange) : MacroUsage
}

internal data class MacroSymbols(
    val definitions: List<MacroSymbol>, val calls: List<MacroCall>, val usages: Map<Int, List<MacroUsage>>,
    val imports: Set<String>, val export: String?, val root: IntRange,
    private val repeatTemplates: List<IntRange>,
) {
    val declarations = definitions.flatMap { listOf(it.offset) + it.parameters.map(FormalSymbol::offset) }.toSet()
    fun callAt(offset: Int) = calls.filter { it.open != null && offset > it.open && offset <= it.end }.maxByOrNull { it.open!! }

    fun local(name: String, offset: Int): MacroSymbol? {
        val matches = definitions.filter { it.name == name && offset in it.scope }
        val closest = matches.maxByOrNull { it.scope.first } ?: return null
        return matches.singleOrNull { it.scope == closest.scope }
    }

    fun parameter(name: String, offset: Int): FormalSymbol? {
        val definition = definitions.filter { offset in it.body }.maxByOrNull { it.body.first } ?: return null
        if (name == "index" && repeatTemplates.any { offset in it && it.first >= definition.body.first }) return null
        return definition.parameters.firstOrNull { it.name == name }
    }
}

internal fun analyzeMacros(text: CharSequence, checkCanceled: () -> Unit = {}): MacroSymbols = MacroScanner(text, checkCanceled).scan()

private class MacroScanner(private val text: CharSequence, private val checkCanceled: () -> Unit) {
    private val tokens = EditorLexer.tokens(text, checkCanceled = checkCanceled)
        .filter { it.kind != LexKind.SPACE && it.kind != LexKind.COMMENT }.toList()
    private val groupEnd = IntArray(tokens.size) { tokens.size }
    private val enclosing = IntArray(tokens.size) { -1 }
    private fun token(index: Int) = tokens.getOrNull(index)
    private fun spelling(index: Int) = token(index)?.text
    private fun endAt(index: Int) = token(index)?.start ?: text.length

    fun scan(): MacroSymbols {
        val groups = ArrayDeque<Int>()
        val braces = ArrayDeque<Int>()
        for ((index, token) in tokens.withIndex()) {
            enclosing[index] = braces.lastOrNull() ?: -1
            if (token.kind == LexKind.OPEN) {
                groups.addLast(index)
                if (token.text == "{") braces.addLast(index)
            } else if (token.kind == LexKind.CLOSE) {
                val open = when (token.text) { "}" -> "{"; "]" -> "["; else -> "(" }
                while (groups.isNotEmpty()) {
                    val item = groups.removeLast()
                    groupEnd[item] = index
                    if (spelling(item) == "{") braces.removeLast()
                    if (spelling(item) == open) break
                }
            }
        }
        val fileRoot = if (spelling(0) == "{") 0 else -1
        val root = scope(fileRoot)
        val definitions = mutableListOf<MacroSymbol>()
        val calls = mutableListOf<MacroCall>()
        val usages = hashMapOf<Int, MutableList<MacroUsage>>()
        val imports = linkedSetOf<String>()
        val repeatTemplates = mutableListOf<IntRange>()
        var export: String? = null
        var exportCount = 0
        fun add(start: Int, usage: MacroUsage) { usages.getOrPut(start, ::mutableListOf).add(usage) }
        for ((index, token) in tokens.withIndex()) {
            checkCanceled()
            when (token.kind) {
                LexKind.DIRECTIVE -> when (token.text) {
                    "&define" -> if (spelling(index + 2) == "{") definitions += definitions(index + 2, scope(enclosing[index]))
                    "&repeat" -> if (spelling(index + 2) == "{") {
                        repeatTemplate(index + 2)?.let(repeatTemplates::add)
                    }
                    "&export" -> if (enclosing[index] == fileRoot) {
                        exportCount++
                        export = token(index + 2)?.quotedIdentifier()
                    }
                    "&import" -> if (enclosing[index] == fileRoot && spelling(index + 2) == "[") {
                        imports += tokens.subList(index + 3, groupEnd[index + 2]).mapNotNull { it.quotedIdentifier() }
                    }
                }
                LexKind.MACRO -> call(index)?.let { call ->
                    calls += call
                    add(call.token.start, MacroUsage.Call(call))
                    for (arg in call.arguments) {
                        val name = arg.name ?: continue
                        val key = arg.token ?: continue
                        add(key.start, MacroUsage.Argument(call, name, key.start until key.end))
                    }
                }
                LexKind.PARAMETER, LexKind.FORMAT -> {
                    val references = if (token.kind == LexKind.FORMAT) formatParameter else directParameter
                    for (match in references.findAll(token.text)) {
                        val group = checkNotNull(match.groups[1])
                        val start = token.start + group.range.first
                        add(token.start, MacroUsage.Parameter(group.value, start until start + group.value.length))
                    }
                }
                else -> Unit
            }
        }
        return MacroSymbols(definitions, calls, usages, imports, export.takeIf { exportCount == 1 }, root, repeatTemplates)
    }

    private fun scope(open: Int): IntRange = if (open < 0) 0..text.length else tokens[open].start..endAt(groupEnd[open])

    private fun repeatTemplate(open: Int): IntRange? {
        val limit = groupEnd[open]
        var index = open + 1
        while (index + 2 < limit) {
            if (spelling(index + 1) !in setOf("=", ":")) return null
            val value = index + 2
            val end = minOf(valueEnd(value), limit)
            if (spelling(index) == "template") return tokens[value].start until tokens[end - 1].end
            index = end
        }
        return null
    }

    private fun definitions(open: Int, scope: IntRange): List<MacroSymbol> = buildList {
        val limit = groupEnd[open]
        var index = open + 1
        while (index < limit) {
            val name = tokens[index]
            val signature = index + 1
            if (name.kind == LexKind.WORD && id.matches(name.text) && spelling(signature) == "(") {
                val close = groupEnd[signature]
                val body = close + 2
                if (close < limit && spelling(close) == ")" && spelling(close + 1) == "=" && body < limit) {
                    val end = minOf(valueEnd(body), limit)
                    val parameters = segments(signature).mapNotNull { (from, to) ->
                        val parameter = token(from)?.takeIf { from < to && it.kind == LexKind.WORD && id.matches(it.text) }
                            ?: return@mapNotNull null
                        val default = if (spelling(from + 1) == "=" && from + 2 < to) {
                            text.subSequence(tokens[from + 2].start, tokens[to - 1].end).toString()
                        } else null
                        FormalSymbol(parameter.text, parameter.start, default)
                    }
                    add(MacroSymbol(name.text, name.start, parameters, scope, tokens[body].start until tokens[end - 1].end))
                    index = end
                    continue
                }
            }
            index = nextTerm(index)
        }
    }

    private fun valueEnd(index: Int): Int {
        val value = tokens[index]
        if (value.kind == LexKind.OPEN) return nextTerm(index)
        if (value.kind == LexKind.MACRO) {
            val name = if (spelling(index + 1) == "::") index + 2 else index
            return if (spelling(name + 1) == "(") nextTerm(name + 1) else name + 1
        }
        var end = index + 1
        while (end < tokens.size && tokens[end].start == tokens[end - 1].end &&
            tokens[end].kind in setOf(LexKind.WORD, LexKind.PARAMETER, LexKind.SUFFIX)) end++
        return end
    }

    private fun nextTerm(index: Int): Int = if (token(index)?.kind == LexKind.OPEN) {
        if (token(groupEnd[index])?.kind == LexKind.CLOSE) groupEnd[index] + 1 else tokens.size
    } else index + 1

    private fun segments(open: Int): List<Pair<Int, Int>> = buildList {
        val limit = groupEnd[open]
        var start = open + 1
        var index = start
        while (index < limit) {
            if (spelling(index) == ",") {
                add(start to index)
                start = index + 1
            }
            index = nextTerm(index)
        }
        add(start to limit)
    }

    private fun call(index: Int): MacroCall? {
        val first = tokens[index]
        val qualified = spelling(index + 1) == "::"
        val nameToken = token(if (qualified) index + 2 else index) ?: return null
        val name = if (qualified) nameToken.text else first.text.drop(1)
        if (!id.matches(name)) return null
        val start = nameToken.start + if (qualified) 0 else 1
        val next = index + if (qualified) 3 else 1
        val open = token(next)?.takeIf { it.text == "(" && it.start == nameToken.end }
        val arguments = if (open == null) emptyList() else segments(next).map { (from, to) ->
            val firstToken = token(from)?.takeIf { from < to && it.kind == LexKind.WORD }
            val label = firstToken?.text?.takeIf { spelling(from + 1) == "=" }
            ArgumentSymbol(label, firstToken, tokens[from - 1].end..endAt(to))
        }
        return MacroCall(
            first.text.drop(1).takeIf { qualified }, name, nameToken, start until nameToken.end,
            open?.start, if (open == null) nameToken.end else endAt(groupEnd[next]), arguments,
        )
    }

    private fun Lexeme.quotedIdentifier(): String? {
        if (kind != LexKind.STRING || !text.startsWith('"')) return null
        return escape.replace(text.substring(1, text.lastIndex)) { match ->
            if (match.value.length == 6) match.value.substring(2).toInt(16).toChar().toString() else match.value
        }.takeIf(id::matches)
    }

    private companion object {
        val id = Regex("[A-Za-z_][A-Za-z_0-9]*")
        val escape = Regex("\\\\(?:u[0-9A-Fa-f]{4}|.)")
        val directParameter = Regex("^\\$\\{([A-Za-z_][A-Za-z_0-9]*)")
        val formatParameter = Regex("(?<!\\$)(?:\\$\\$)*\\$\\{([A-Za-z_][A-Za-z_0-9]*)")
    }
}

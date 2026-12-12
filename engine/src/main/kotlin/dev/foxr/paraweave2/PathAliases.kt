package dev.foxr.paraweave2

import java.nio.file.InvalidPathException
import java.nio.file.Path

private fun validAlias(name: String): Boolean =
    name.isNotBlank() && name == name.trim() && name.none { it.isISOControl() || it in "{}/\\" }

internal fun parseAliases(source: SourceFile): Map<String, Path> {
    val aliases = linkedMapOf<String, Path>()
    for (entry in Parser(source).read().entries) {
        val key = (entry as? Entry.Field)?.key
        val alias = (key?.name as? Name.Literal)?.text
        if (entry !is Entry.Field || entry.operator != "=" || key?.suffix != null ||
            alias == null || !validAlias(alias)
        ) {
            entry.at.fail("Expected a path alias assignment")
        }
        val value = (entry.value as? Expr.Atom)?.name as? Name.Literal
        if (value == null || !value.quoted) entry.value.at.fail("Expected a double-quoted absolute directory path")
        val path = try {
            Path.of(value.text)
        } catch (_: InvalidPathException) {
            value.at.fail("Invalid directory path '" + value.text + "'")
        }
        if (!path.isAbsolute) value.at.fail("Path alias '$alias' requires an absolute directory path")
        if (aliases.putIfAbsent(alias, path.normalize()) != null) entry.at.fail("Duplicate path alias '$alias'")
    }
    return aliases.toMap()
}

internal fun expandModifierPath(modifier: Entry.ModifierFile, aliases: Map<String, Path>): String {
    val template = modifier.path
    val first = template.indexOf("!{")
    if (first < 0) return template
    return buildString {
        var offset = 0
        var open = first
        while (open >= 0) {
            append(template, offset, open)
            val close = template.indexOf('}', open + 2)
            if (close < 0) modifier.at.fail("Unclosed path alias in '&modifier_file'")
            val alias = template.substring(open + 2, close)
            if (!validAlias(alias)) modifier.at.fail("Invalid path alias '$alias' in '&modifier_file'")
            val directory = aliases[alias] ?: modifier.at.fail("Unknown path alias '$alias' in '&modifier_file'")
            if (!directory.isAbsolute) modifier.at.fail("Path alias '$alias' requires an absolute directory path")
            append(directory.toString().replace(directory.fileSystem.separator, "/").trimEnd('/'))
            offset = close + 1
            open = template.indexOf("!{", offset)
        }
        append(template, offset, template.length)
    }.also { if (it.isBlank()) modifier.at.fail("The expanded modifier file path is empty") }
}

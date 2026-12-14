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

internal fun resolveInputPath(template: String, at: Location, directive: String, aliases: Map<String, Path>): Path {
    if (template.isBlank()) at.fail("The path in '$directive' is empty")
    val expanded = expandInputPath(template, at, directive, aliases)
    val target = try {
        Path.of(expanded)
    } catch (_: InvalidPathException) {
        at.fail("Invalid path '$expanded' in '$directive'")
    }
    val parent = sourcePath(at.source.name)?.parent ?: Path.of("").toAbsolutePath()
    return parent.resolve(target).normalize()
}

internal fun sourcePath(name: String): Path? = try {
    Path.of(name).toAbsolutePath().normalize()
} catch (_: InvalidPathException) {
    null
}

internal fun expandInputPath(template: String, at: Location, directive: String, aliases: Map<String, Path>): String {
    val first = template.indexOf("!{")
    if (first < 0) return template
    return buildString {
        var offset = 0
        var open = first
        while (open >= 0) {
            append(template, offset, open)
            val close = template.indexOf('}', open + 2)
            if (close < 0) at.fail("Unclosed path alias in '$directive'")
            val alias = template.substring(open + 2, close)
            if (!validAlias(alias)) at.fail("Invalid path alias '$alias' in '$directive'")
            val directory = aliases[alias] ?: at.fail("Unknown path alias '$alias' in '$directive'")
            if (!directory.isAbsolute) at.fail("Path alias '$alias' requires an absolute directory path")
            append(directory.toString().replace(directory.fileSystem.separator, "/").trimEnd('/'))
            offset = close + 1
            open = template.indexOf("!{", offset)
        }
        append(template, offset, template.length)
    }.also { if (it.isBlank()) at.fail("The expanded path in '$directive' is empty") }
}

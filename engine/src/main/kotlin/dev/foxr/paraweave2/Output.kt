package dev.foxr.paraweave2

internal data class OutputTarget(val name: String, val language: String?, val at: Location) {
    fun render(block: PdxValue.Block): String =
        if (language == null) dev.foxr.paraweave2.render(block, efdf = false) else renderLocalization(block, language, at)
}

private val languageCode = Regex("[a-z][a-z0-9_]*")
private val localizationKey = Regex("[A-Za-z0-9_.-]+")
private val localizationHeader = Regex("l_($languageCode):[ \\t]*(#.*)?")
private val localizationEntry = Regex("($localizationKey):[ \\t]*[0-9]*[ \\t]*(?=\")")

internal fun liftLocalization(source: SourceFile): EngineResult {
    val output = StringBuilder()
    val keys = hashSetOf<String>()
    var language: String? = null
    var offset = 0
    for (raw in source.text.splitToSequence('\n')) {
        val lineOffset = offset
        offset += raw.length + 1
        val line = raw.trimEnd()
        val start = if (lineOffset == 0 && line.startsWith('\uFEFF')) 1 else 0
        val first = (start until line.length).firstOrNull { !line[it].isWhitespace() }
        if (first == null) {
            output.append('\n')
            continue
        }
        if (line[first] == '#') {
            output.append(line.substring(first)).append('\n')
            continue
        }
        val at = Location(source, lineOffset + first)
        val header = localizationHeader.matchEntire(line.substring(first))
        if (header != null) {
            if (language != null) at.fail("Lift one HOI4 localization language per file")
            val code = header.groupValues[1]
            if (code.startsWith("l_")) at.fail("Invalid HOI4 localization language 'l_$code'")
            language = code
            output.append("&loc = ").appendQuoted(code, '"')
            header.groups[2]?.value?.let { output.append(' ').append(it) }
            output.append('\n')
            continue
        }
        if (language == null) at.fail("Expected a HOI4 localization language header such as 'l_english:'")

        val entry = localizationEntry.matchAt(line, first)
            ?: at.fail("Expected a HOI4 localization entry such as 'KEY:0 \"Text\"'")
        val key = entry.groupValues[1]
        if (!keys.add(key)) at.fail("Duplicate HOI4 localization key '$key'")
        val (value, end) = readQuotedLocalizationValue(source, lineOffset + entry.range.last + 1)
        val trailing = line.substring(end - lineOffset).trimStart()
        output.append(key).append(" = ").appendQuoted(value, '"')
        if (trailing.isNotEmpty()) output.append(' ').append(trailing)
        output.append('\n')
    }
    val code = language ?: Location(source, 0).fail("Expected a HOI4 localization language header such as 'l_english:'")
    val stem = source.name.replace('\\', '/').substringAfterLast('/').dropLast(4)
    val suffix = "_l_$code"
    val name = if (stem.endsWith(suffix, true)) stem.dropLast(suffix.length) else stem
    return EngineResult(output.toString().trimEnd() + "\n", outputName = "$name.yml.efdf")
}

internal fun outputTarget(source: SourceFile, entries: List<Entry>): OutputTarget {
    val sourceName = source.name.replace('\\', '/').substringAfterLast('/')
    val filename = if (sourceName.endsWith(".efdf", true)) sourceName.dropLast(5) else sourceName
    val format = filename.substringAfterLast('.', "")
    val loc = entries.filterIsInstance<Entry.Localization>()
    val output = entries.filterIsInstance<Entry.OutputName>()
    loc.getOrNull(1)?.at?.fail("Duplicate '&loc'")
    output.getOrNull(1)?.at?.fail("Duplicate '&output_name'")
    val language = loc.firstOrNull()
    val custom = output.firstOrNull()
    if (sourceName.endsWith(".yml.efdf", true)) {
        if (language == null) Location(source, 0).fail("A '.yml.efdf' file requires '&loc' in its header")
        if (!languageCode.matches(language.code) || language.code.startsWith("l_")) {
            language.at.fail("Use a language code without 'l_' in '&loc', for example 'simp_chinese'")
        }
    } else if (language != null) {
        language.at.fail("'&loc' is only allowed in '.yml.efdf' files")
    }
    if (custom != null) {
        if (custom.stem.isBlank() || custom.stem.any { it.isISOControl() || it in "./\\:<>\"|?*" }) {
            custom.at.fail("'&output_name' requires a file name without a directory or extension")
        }
        if (custom.stem.first().isWhitespace()) custom.at.fail("'&output_name' must not start with whitespace")
        if (format.isEmpty() && custom.stem.last().isWhitespace()) {
            custom.at.fail("'&output_name' must not end with whitespace when the output has no extension")
        }
    }
    val stem = custom?.stem ?: if (format.isEmpty()) filename else filename.dropLast(format.length + 1)
    val name = when {
        language != null -> "${stem}_l_${language.code}.yml"
        custom == null -> filename
        format.isNotEmpty() -> "$stem.$format"
        else -> stem
    }
    return OutputTarget(name, language?.code, language?.at ?: Location(source, 0))
}

private fun renderLocalization(block: PdxValue.Block, language: String, at: Location): String = buildString {
    val keys = hashSetOf<String>()
    append('\uFEFF').append("l_").append(language).append(":\n")
    for (entry in block.entries) {
        if (entry !is PdxEntry.Field) at.fail("HOI4 localization requires named, top-level entries")
        val value = block.outputValue(entry) ?: continue
        val key = entry.key.name
        if (!localizationKey.matches(key)) at.fail("Invalid HOI4 localization key '$key'")
        if (!keys.add(key)) at.fail("Duplicate HOI4 localization key '$key' after removing virtual suffixes")
        if (entry.operator != "=" || value !is PdxValue.Atom || !value.quoted) {
            at.fail("HOI4 localization entry '$key' requires a double-quoted string")
        }
        append(' ').append(key).append(": ")
        appendQuoted(value.text, '"')
        append('\n')
    }
}

package dev.foxr.paraweave2

internal data class OutputTarget(val name: String, val language: String?, val at: Location) {
    fun render(block: PdxValue.Block): String =
        if (language == null) dev.foxr.paraweave2.render(block, efdf = false) else renderLocalization(block, language, at)
}

private val languageCode = Regex("[a-z][a-z0-9_]*")
private val localizationKey = Regex("[A-Za-z0-9_.-]+")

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
    if (custom != null && (custom.stem.isBlank() || custom.stem != custom.stem.trim() ||
            custom.stem.any { it.isISOControl() || it in "./\\:<>\"|?*" })
    ) {
        custom.at.fail("'&output_name' requires a file name without a directory or extension")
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
        if (block.omits(entry.key) || entry.value == null) continue
        val key = entry.key.name
        if (!localizationKey.matches(key)) at.fail("Invalid HOI4 localization key '$key'")
        if (!keys.add(key)) at.fail("Duplicate HOI4 localization key '$key' after removing virtual suffixes")
        val value = entry.value
        if (entry.operator != "=" || value !is PdxValue.Atom || !value.quoted) {
            at.fail("HOI4 localization entry '$key' requires a double-quoted string")
        }
        append(' ').append(key).append(": ")
        appendQuoted(value.text, '"')
        append('\n')
    }
}

package dev.foxr.paraweave2

internal fun inspectVirtualObjects(body: Expr.Block, objectKeys: Set<String>): List<Diagnostic> {
    val keys = objectKeys.mapTo(hashSetOf()) { it.lowercase() }
    return buildList { inspectObjectValues(body, keys, this) }
}

private fun inspectObjectValues(
    value: Expr,
    keys: Set<String>,
    diagnostics: MutableList<Diagnostic>,
    repeatTemplate: Boolean = false,
) {
    when (value) {
        is Expr.Block -> for (entry in value.entries) {
            when (entry) {
                is Entry.Field -> {
                    val name = entry.key.name as? Name.Literal
                    if (entry.operator == "=" && entry.value is Expr.Block) {
                        val message = when {
                            repeatTemplate && !entry.key.name.referencesParameter() && !entry.key.suffix.referencesParameter() ->
                                "&repeat 模板的顶层对象完整键应引用变量（键名或虚拟后缀），避免子对象合并到同一个顶层对象下。如果需要为顶层对象批量添加成员，推荐将 &repeat 作为顶层对象成员。"
                            entry.key.suffix == null && name != null && name.text.lowercase() in keys ->
                                "Add a virtual key to the repeatable object '${name.text}'"
                            else -> null
                        }
                        if (message != null) {
                            diagnostics += entry.key.name.at.diagnostic(message, DiagnosticSeverity.WEAK_WARNING)
                        }
                    }
                    inspectObjectValues(entry.value, keys, diagnostics)
                }
                is Entry.Define -> entry.definitions.values.forEach { inspectObjectValues(it.body, keys, diagnostics) }
                is Entry.Use -> inspectObjectValues(entry.value, keys, diagnostics, repeatTemplate)
                is Entry.Bare -> inspectObjectValues(entry.value, keys, diagnostics)
                is Entry.Repeat -> inspectObjectValues(entry.template, keys, diagnostics, repeatTemplate = true)
                is Entry.GetObject -> entry.overlay?.let { inspectObjectValues(it, keys, diagnostics) }
                else -> Unit
            }
        }
        is Expr.Array -> value.items.forEach { inspectObjectValues(it, keys, diagnostics, repeatTemplate) }
        is Expr.Macro -> value.arguments.forEach { inspectObjectValues(it.value, keys, diagnostics) }
        else -> Unit
    }
}

private fun Name?.referencesParameter(): Boolean = this is Name.Formatted && parts.any { it is FormatPart.Parameter }

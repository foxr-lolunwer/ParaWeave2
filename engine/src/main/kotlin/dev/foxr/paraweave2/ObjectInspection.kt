package dev.foxr.paraweave2

internal fun inspectVirtualObjects(body: Expr.Block, objectKeys: Set<String>): List<Diagnostic> {
    if (objectKeys.isEmpty()) return emptyList()
    val keys = objectKeys.mapTo(hashSetOf()) { it.lowercase() }
    return buildList { inspectObjectValues(body, keys, this) }
}

private fun inspectObjectValues(value: Expr, keys: Set<String>, diagnostics: MutableList<Diagnostic>) {
    when (value) {
        is Expr.Block -> for (entry in value.entries) {
            when (entry) {
                is Entry.Field -> {
                    val name = entry.key.name as? Name.Literal
                    if (name != null && entry.key.suffix == null && entry.operator == "=" &&
                        entry.value is Expr.Block && name.text.lowercase() in keys
                    ) {
                        diagnostics += name.at.diagnostic(
                            "Add a virtual key to the repeatable object '${name.text}'",
                            DiagnosticSeverity.WEAK_WARNING,
                        )
                    }
                    inspectObjectValues(entry.value, keys, diagnostics)
                }
                is Entry.Define -> entry.definitions.values.forEach { inspectObjectValues(it.body, keys, diagnostics) }
                is Entry.Use -> inspectObjectValues(entry.value, keys, diagnostics)
                is Entry.Bare -> inspectObjectValues(entry.value, keys, diagnostics)
                is Entry.Repeat -> inspectObjectValues(entry.template, keys, diagnostics)
                is Entry.GetObject -> entry.overlay?.let { inspectObjectValues(it, keys, diagnostics) }
                else -> Unit
            }
        }
        is Expr.Array -> value.items.forEach { inspectObjectValues(it, keys, diagnostics) }
        is Expr.Macro -> value.arguments.values.forEach { inspectObjectValues(it, keys, diagnostics) }
        else -> Unit
    }
}

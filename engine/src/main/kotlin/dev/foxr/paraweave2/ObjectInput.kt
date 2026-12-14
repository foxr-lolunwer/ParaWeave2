package dev.foxr.paraweave2

import java.nio.file.Path

internal sealed interface ObjectMember {
    data class Native(val field: PdxEntry.Field) : ObjectMember
    data class Efdf(val field: Entry.Field) : ObjectMember
}

internal data class ObjectInput(val file: Path, val member: ObjectMember)

internal fun selectNativeObject(root: PdxValue.Block, path: List<KeyId>, at: Location): ObjectMember.Native {
    var block = root
    var selected: PdxEntry.Field? = null
    for (key in path) {
        if (key in block.ambiguousKeys) at.fail("Ambiguous object member '$key'; use a disambiguated key from lift")
        val field = block.entries.filterIsInstance<PdxEntry.Field>().firstOrNull { it.key == key }
            ?: missingObject(path, key, at)
        block = field.value as? PdxValue.Block ?: at.fail("Member '$key' in '&get_object' is not an object")
        selected = field
    }
    return ObjectMember.Native(checkNotNull(selected))
}

internal fun selectEfdfObject(root: Expr.Block, path: List<KeyId>, at: Location): ObjectMember.Efdf {
    var block = root
    var selected: Entry.Field? = null
    for ((index, key) in path.withIndex()) {
        val matches = block.entries.filterIsInstance<Entry.Field>().filter { field ->
            (field.key.name as? Name.Literal)?.text == key.name &&
                (field.key.suffix == null && key.suffix == null ||
                    field.key.suffix is Name.Literal && field.key.suffix.text == key.suffix)
        }
        if (matches.size > 1) at.fail("Ambiguous object member '$key' in the EFDF source")
        val field = matches.singleOrNull() ?: missingObject(path, key, at)
        if (field.operator != "=") at.fail("Member '$key' in '&get_object' must use '='")
        if (index < path.lastIndex) {
            block = field.value as? Expr.Block ?: at.fail("Member '$key' needs an explicit object block to traverse its children")
        }
        selected = field
    }
    return ObjectMember.Efdf(checkNotNull(selected))
}

private fun missingObject(path: List<KeyId>, key: KeyId, at: Location): Nothing =
    at.fail("Object path '${path.joinToString("::")}' was not found at '$key'")

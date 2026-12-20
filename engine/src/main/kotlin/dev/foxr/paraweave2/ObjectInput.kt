package dev.foxr.paraweave2

import java.nio.file.Path

internal sealed interface ObjectMember {
    data class Native(val field: PdxEntry.Field) : ObjectMember
    data class Efdf(val field: Entry.Field) : ObjectMember
}

internal sealed interface ObjectInput {
    val file: Path
    val modifierBase: Boolean get() = false

    data class Native(override val file: Path, val root: PdxValue.Block, override val modifierBase: Boolean = false) : ObjectInput
    data class Efdf(override val file: Path, val root: Expr.Block) : ObjectInput
}

internal data class ObjectFilterKeys(val require: Set<KeyId>, val exclude: Set<KeyId>) {
    fun matches(keys: () -> Set<KeyId>): Boolean {
        if (require.isEmpty() && exclude.isEmpty()) return true
        val members = keys()
        return members.containsAll(require) && exclude.none { it in members }
    }
}

internal fun ObjectInput.selectObjects(
    path: List<KeyId>, all: Boolean, filter: ObjectFilterKeys?, at: Location,
): List<ObjectMember> = when (this) {
    is ObjectInput.Native -> {
        var block = root
        var selected: PdxEntry.Field? = null
        val directive = if (all) "&get_object_all" else "&get_object"
        for (key in path) {
            if (key in block.ambiguousKeys) at.fail("Ambiguous object member '$key'; use a disambiguated key from lift")
            val field = block.visibleMembers().firstOrNull { it.key == key } ?: missingObject(path, key, at)
            block = field.value as? PdxValue.Block ?: at.fail("Member '$key' in '$directive' is not an object")
            selected = field
        }
        if (!all) listOf(ObjectMember.Native(checkNotNull(selected))) else {
            block.visibleMembers().mapNotNull { field ->
                val value = field.value as? PdxValue.Block ?: return@mapNotNull null
                if (field.operator != "=" || filter?.matches { value.visibleMembers().mapTo(hashSetOf()) { it.key } } == false) return@mapNotNull null
                ObjectMember.Native(field)
            }.toList()
        }
    }
    is ObjectInput.Efdf -> {
        var block = root
        var selected: Entry.Field? = null
        val directive = if (all) "&get_object_all" else "&get_object"
        for ((index, key) in path.withIndex()) {
            val matches = block.entries.filterIsInstance<Entry.Field>().filter { it.key.literalId() == key }
            if (matches.size > 1) at.fail("Ambiguous object member '$key' in the EFDF source")
            val field = matches.singleOrNull() ?: missingObject(path, key, at)
            if (field.operator != "=") at.fail("Member '$key' in '$directive' must use '='")
            if (all || index < path.lastIndex) {
                block = field.value as? Expr.Block ?: at.fail("Member '$key' needs an explicit object block to traverse its children")
            }
            selected = field
        }
        if (!all) listOf(ObjectMember.Efdf(checkNotNull(selected))) else {
            block.entries.filterIsInstance<Entry.Field>().mapNotNull { field ->
                val value = field.value as? Expr.Block ?: return@mapNotNull null
                if (field.operator != "=" || filter?.matches { value.literalMemberKeys() } == false) return@mapNotNull null
                ObjectMember.Efdf(field)
            }
        }
    }
}

private fun PdxValue.Block.visibleMembers() = entries.asSequence().filterIsInstance<PdxEntry.Field>()
    .filter { it.value != null && !omits(it.key) }

private fun Expr.Block.literalMemberKeys(): Set<KeyId> = entries.filterIsInstance<Entry.Field>().mapNotNullTo(hashSetOf()) {
    if (it.value is Expr.Delete) null else it.key.literalId()
}

private fun Key.literalId(): KeyId? {
    val literalName = name.literalText() ?: return null
    val literalSuffix = suffix?.let { it.literalText() ?: return null }
    return KeyId(literalName, literalSuffix)
}

private fun Name.literalText(): String? = when (this) {
    is Name.Literal -> text
    is Name.Formatted -> if (parts.any { it is FormatPart.Parameter }) null
        else parts.joinToString("") { (it as FormatPart.Text).text }
}

private fun missingObject(path: List<KeyId>, key: KeyId, at: Location): Nothing =
    at.fail("Object path '${path.joinToString("::")}' was not found at '$key'")

package dev.foxr.paraweave2

internal data class ObjectPlacement(val side: PlacementSide, val anchor: KeyId, val at: Location) {
    fun requireKeyedObject(): Nothing = at.fail("'${side.directive}' belongs inside a keyed object")
}

internal fun orderPlacedObjects(
    block: PdxValue.Block,
    base: PdxValue.Block?,
    keyed: Boolean = false,
): PdxValue.Block {
    if (!keyed) block.placement?.requireKeyedObject()
    val baseFields = base?.visibleFields().orEmpty()
    val ordered = orderSiblings(block, baseFields)
    val entries = ordered.map { entry ->
        when (entry) {
            is PdxEntry.Field -> if (block.omits(entry.key)) entry else {
                entry.copy(value = entry.value?.let { orderValue(it, baseFields[entry.key]?.value, keyed = true) })
            }
            is PdxEntry.Item -> entry.copy(value = orderValue(entry.value, null, keyed = false))
        }
    }
    return block.copy(entries = entries, placement = null)
}

private fun orderValue(value: PdxValue, base: PdxValue?, keyed: Boolean): PdxValue = when (value) {
    is PdxValue.Block -> orderPlacedObjects(value, base as? PdxValue.Block, keyed)
    is PdxValue.Array -> value.copy(items = value.items.map { orderValue(it, null, keyed = false) })
    else -> value
}

private fun PdxValue.Block.visibleFields(): Map<KeyId, PdxEntry.Field> = entries.asSequence()
    .filterIsInstance<PdxEntry.Field>()
    .filter { it.value != null && !omits(it.key) }
    .associateBy { it.key }

private fun orderSiblings(block: PdxValue.Block, baseFields: Map<KeyId, PdxEntry.Field>): List<PdxEntry> {
    val placed = linkedMapOf<KeyId, ObjectPlacement>()
    for (entry in block.entries) {
        if (entry !is PdxEntry.Field || block.omits(entry.key)) continue
        val position = (entry.value as? PdxValue.Block)?.placement ?: continue
        placed[entry.key] = position
    }
    if (placed.isEmpty()) return block.entries

    val fields = block.visibleFields()
    val before = hashMapOf<KeyId, MutableList<PdxEntry.Field>>()
    val after = hashMapOf<KeyId, MutableList<PdxEntry.Field>>()
    for ((key, position) in placed) {
        val anchor = block.originalKeys[position.anchor] ?: position.anchor
        if (key in baseFields) position.at.fail("Only new objects can use '${position.side.directive}': '$key' already exists")
        if (anchor in block.ambiguousKeys) position.at.fail("Ambiguous insertion anchor '$anchor'; use a disambiguated key from lift")
        val target = fields[anchor] ?: position.at.fail("Insertion anchor '$anchor' is missing or deleted, or excluded by a keep directive")
        if (target.value !is PdxValue.Block) position.at.fail("Insertion anchor '$anchor' must be an object")
        val group = if (position.side == PlacementSide.BEFORE) before else after
        group.getOrPut(anchor, ::mutableListOf).add(fields.getValue(key))
    }

    val result = ArrayList<PdxEntry>(block.entries.size)
    val expanded = hashSetOf<KeyId>()
    val pending = ArrayDeque<PdxEntry>()
    // Only unplaced members lead their own group. Expand each group's before/member/after order without recursion.
    for (entry in block.entries) {
        if (entry is PdxEntry.Field && entry.key in placed) continue
        pending.addLast(entry)
        while (pending.isNotEmpty()) {
            val member = pending.removeLast()
            if (member is PdxEntry.Field && expanded.add(member.key)) {
                after[member.key]?.asReversed()?.forEach(pending::addLast)
                pending.addLast(member)
                before[member.key]?.asReversed()?.forEach(pending::addLast)
            } else {
                result.add(member)
            }
        }
    }
    val cycle = placed.entries.firstOrNull { it.key !in expanded }
    cycle?.value?.at?.fail("Cyclic object insertion involving '${cycle.key}'")
    return result
}

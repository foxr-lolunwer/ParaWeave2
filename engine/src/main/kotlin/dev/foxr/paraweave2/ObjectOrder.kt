package dev.foxr.paraweave2

internal data class ObjectPlacement(val kind: PlacementKind, val anchor: KeyId?, val at: Location) {
    fun requireKeyedObject(): Nothing = at.fail("'${kind.directive}' belongs inside a keyed object")
}

internal fun orderPlacedObjects(
    block: PdxValue.Block,
    keyed: Boolean = false,
): PdxValue.Block {
    if (!keyed) block.placement?.requireKeyedObject()
    val ordered = orderSiblings(block)
    val entries = ordered.map { entry ->
        when (entry) {
            is PdxEntry.Field -> if (block.omits(entry.key)) entry else {
                entry.copy(value = entry.value?.let { orderValue(it, keyed = true) })
            }
            is PdxEntry.Item -> entry.copy(value = orderValue(entry.value, keyed = false))
        }
    }
    return block.copy(entries = entries, placement = null)
}

private fun orderValue(value: PdxValue, keyed: Boolean): PdxValue = when (value) {
    is PdxValue.Block -> orderPlacedObjects(value, keyed)
    is PdxValue.Array -> value.copy(items = value.items.map { orderValue(it, keyed = false) })
    else -> value
}

private fun PdxValue.Block.visibleFields(): Map<KeyId, PdxEntry.Field> = entries.asSequence()
    .filterIsInstance<PdxEntry.Field>()
    .filter { it.value != null && !omits(it.key) }
    .associateBy { it.key }

private fun orderSiblings(block: PdxValue.Block): List<PdxEntry> {
    val placed = linkedMapOf<KeyId, ObjectPlacement>()
    for (entry in block.entries) {
        if (entry !is PdxEntry.Field || block.omits(entry.key)) continue
        val position = (entry.value as? PdxValue.Block)?.placement ?: continue
        placed[entry.key] = position
    }
    if (placed.isEmpty()) return block.entries

    val fields = block.visibleFields()
    val first = mutableListOf<PdxEntry.Field>()
    val last = mutableListOf<PdxEntry.Field>()
    val before = hashMapOf<KeyId, MutableList<PdxEntry.Field>>()
    val after = hashMapOf<KeyId, MutableList<PdxEntry.Field>>()
    for ((key, position) in placed) {
        val member = fields.getValue(key)
        when (position.kind) {
            PlacementKind.FIRST -> first.add(member)
            PlacementKind.LAST -> last.add(member)
            PlacementKind.BEFORE, PlacementKind.AFTER -> {
                val requested = checkNotNull(position.anchor)
                val anchor = block.originalKeys[requested] ?: requested
                if (anchor in block.ambiguousKeys) position.at.fail("Ambiguous insertion anchor '$anchor'; use a disambiguated key from lift")
                if (anchor !in fields) position.at.fail("Insertion anchor '$anchor' is missing or deleted, or excluded by a keep directive")
                val group = if (position.kind == PlacementKind.BEFORE) before else after
                group.getOrPut(anchor, ::mutableListOf).add(member)
            }
        }
    }

    val result = ArrayList<PdxEntry>(block.entries.size)
    val expanded = hashSetOf<KeyId>()
    val pending = ArrayDeque<PdxEntry>()
    val roots = sequence {
        yieldAll(first)
        yieldAll(block.entries.asSequence().filterNot { it is PdxEntry.Field && it.key in placed })
        yieldAll(last)
    }
    // A relative insertion follows its anchor into the first, regular, or last group.
    for (entry in roots) {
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

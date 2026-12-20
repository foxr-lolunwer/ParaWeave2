package dev.foxr.paraweave2

internal sealed interface PdxValue {
    data class Atom(val text: String, val quoted: Boolean) : PdxValue
    data class Array(val kind: ArrayKind, val items: List<PdxValue>) : PdxValue
    data object Bare : PdxValue
    data class Block(
        val entries: List<PdxEntry>,
        val finalDeletes: Set<KeyId> = emptySet(),
        val ambiguousKeys: Set<KeyId> = emptySet(),
        val nativeEmpty: Boolean = false,
        val finalUniques: Map<KeyId, Location> = emptyMap(),
        val placement: ObjectPlacement? = null,
        val originalKeys: Map<KeyId, KeyId> = emptyMap(),
        val finalDeleteNames: Set<String> = emptySet(),
        val finalKeep: KeepSelection? = null,
        val removalOrigin: ExistingRemovalOrigin? = null,
    ) : PdxValue {
        fun omits(key: KeyId): Boolean = key.name in finalDeleteNames || key in finalDeletes ||
            finalKeep?.let { key !in it.keys && key.name !in it.names } == true

        val hasPendingAppends: Boolean = entries.any {
            it is PdxEntry.Field && (it.appendAt != null || (it.value as? Block)?.hasPendingAppends == true)
        }
    }
}

internal data class KeepSelection(val keys: Set<KeyId>, val names: Set<String>)

internal enum class ExistingRemoval(val explanation: String) {
    REPLACE("is unavailable after '&replace = true' cleared its parent or an ancestor"),
    DELETE("is unavailable after '= &delete' removed the member or an ancestor"),
}

internal data class ExistingRemovalOrigin(val session: Any, val cause: ExistingRemoval)

internal sealed interface PdxEntry {
    data class Field(
        val key: KeyId,
        val quoted: Boolean,
        val operator: String,
        // A tombstone retains its location in the ordered record until output.
        val value: PdxValue?,
        // A template fragment can have an append whose destination is not known yet.
        val appendAt: Location? = null,
    ) : PdxEntry

    data class Item(val value: PdxValue) : PdxEntry
}

internal class Scope(val parent: Scope?, val definitions: Map<String, Definition>) {
    fun find(name: String): Scope? {
        var scope: Scope? = this
        while (scope != null) {
            if (name in scope.definitions) return scope
            scope = scope.parent
        }
        return null
    }
}

internal fun definitions(block: Expr.Block): Map<String, Definition> {
    var result: MutableMap<String, Definition>? = null
    for (entry in block.entries) {
        if (entry !is Entry.Define) continue
        val local = result ?: linkedMapOf<String, Definition>().also { result = it }
        for ((name, value) in entry.definitions) {
            if (local.put(name, value) != null) value.at.fail("Duplicate definition '$name' in the same scope")
        }
    }
    return result.orEmpty()
}

private data class Context(
    val scope: Scope?,
    val references: Map<String, Scope>,
    val parameters: Map<String, PdxValue> = emptyMap(),
)

private data class ObjectDestination(
    val path: List<KeyId> = emptyList(),
    val fallback: ((KeyId) -> PdxEntry.Field?)? = null,
    val session: Any? = null,
    val fallbackRemoval: ((KeyId) -> ExistingRemoval?)? = null,
    val ancestorRemoval: ExistingRemoval? = null,
)

private val rootDestination = ObjectDestination()

internal class Evaluator(
    private val references: Map<String, Scope>,
    private val readObject: (String?, String, Location) -> ObjectInput,
) {
    private val activeMacros = mutableSetOf<Pair<Scope, String>>()
    private val activeObjects = mutableSetOf<Triple<java.nio.file.Path, List<KeyId>, Boolean>>()
    private var depth = 0
    private var visitedEntries = 0
    private var hasPlacements = false
    private var modifierBase: PdxValue.Block? = null
    private val existingSession = Any()

    fun build(block: Expr.Block, base: PdxValue.Block? = null): PdxValue.Block {
        modifierBase = base
        val record = Record(base, destination = ObjectDestination(session = existingSession.takeIf { base != null }))
        apply(block, Context(null, references), record)
        val result = record.finish()
        return if (hasPlacements) orderPlacedObjects(result) else result
    }

    private fun apply(block: Expr.Block, context: Context, record: Record) {
        val local = definitions(block)
        val ctx = if (local.isEmpty()) context else context.copy(scope = Scope(context.scope, local))
        for (entry in block.entries) {
            visit(entry.at)
            when (entry) {
                is Entry.Define -> Unit
                is Entry.Field -> write(entry, ctx, record)
                is Entry.Item -> record.add(PdxEntry.Item(evaluate(entry.value, ctx)))
                is Entry.Bare -> record.add(PdxEntry.Item(evaluate(entry.value, ctx)))
                is Entry.Use -> expand(entry.value, ctx, record)
                is Entry.Repeat -> repeat(entry, ctx, record)
                is Entry.GetObject -> getObject(entry, ctx, record)
                is Entry.Replace -> record.clear()
                is Entry.Delete -> entry.keys.forEach {
                    val key = record.canonicalKey(resolveKey(it, ctx))
                    record.requireUnambiguous(key, it.name.at)
                    record.finalDeletes += key
                }
                is Entry.DeleteAll -> entry.names.mapTo(record.finalDeleteNames) { resolveName(it, ctx).first }
                is Entry.Keep -> record.keep(entry.at, keys = entry.keys.map { resolveKey(it, ctx) })
                is Entry.KeepAll -> record.keep(entry.at, names = entry.names.map { resolveName(it, ctx).first })
                is Entry.Unique -> entry.keys.forEach {
                    record.markUnique(record.canonicalKey(resolveKey(it, ctx)), it.name.at)
                }
                is Entry.Place -> {
                    record.place(ObjectPlacement(entry.kind, entry.anchor?.let { resolveKey(it, ctx) }, entry.at))
                    hasPlacements = true
                }
                is Entry.Import -> entry.at.fail("'&import' is allowed only at the data file root")
                is Entry.Export -> entry.at.fail("'&export' is allowed only at the reference file root")
                is Entry.ModifierFile -> entry.at.fail("'&modifier_file' belongs in the data file header")
                is Entry.Localization, is Entry.OutputName -> entry.at.fail("Output metadata belongs in the data file header")
            }
        }
    }

    private fun getObject(entry: Entry.GetObject, context: Context, record: Record) = withinDepth(entry.at) {
        val file = entry.file?.let { expression ->
            val value = evaluate(expression, context) as? PdxValue.Atom
            if (value == null || !value.quoted) expression.at.fail("'${entry.directive}' requires a quoted file path")
            value.text
        }
        val path = entry.path.map { resolveKey(it, context) }
        val input = readObject(file, entry.directive, entry.at)
        val binding = Triple(input.file, path, entry.all)
        if (!activeObjects.add(binding)) entry.at.fail("Cyclic '${entry.directive}' dependency: ${input.file}::${path.joinToString("::")}")
        try {
            val filter = entry.filter?.let {
                ObjectFilterKeys(it.require.mapTo(hashSetOf()) { key -> resolveKey(key, context) },
                    it.exclude.mapTo(hashSetOf()) { key -> resolveKey(key, context) })
            }
            val parentPath = if (entry.all) path else path.dropLast(1)
            val sameLevel = input.modifierBase && record.session != null && parentPath == record.path
            for (member in input.selectObjects(path, entry.all, filter, entry.at)) {
                visit(entry.at)
                writeObject(member, entry, context, record, sameLevel)
            }
        } finally {
            activeObjects -= binding
        }
    }

    private fun writeObject(member: ObjectMember, entry: Entry.GetObject, context: Context, record: Record, sameLevel: Boolean) {
        val (sourceKey, sourceQuoted) = when (member) {
            is ObjectMember.Native -> member.field.key to member.field.quoted
            is ObjectMember.Efdf -> {
                val (name, quoted) = resolveName(member.field.key.name, context)
                KeyId(name, member.field.key.suffix?.let { resolveSuffix(it, context) }) to quoted
            }
        }
        val rename = entry.rename
        val key = record.canonicalKey(rename?.let { resolveKey(it, context) } ?: sourceKey)
        val quoted = rename?.let { resolveName(it.name, context).second } ?: sourceQuoted
        validateName(key.name, quoted, entry.at)
        record.requireUnambiguous(key, entry.at)
        val existing = record.field(key)?.value as? PdxValue.Block
        val destination = record.childDestination(key)
        val inPlace = sameLevel && key == sourceKey && record.liveField(key)?.value is PdxValue.Block
        val selected = if (inPlace) {
            if (entry.overlay == null) return
            existing
        } else when (member) {
            is ObjectMember.Native -> {
                val block = member.field.value as PdxValue.Block
                if (existing == null) block else Record(existing, record.deferAppends).apply {
                    applyResolved(block, entry.at)
                }.finish()
            }
            is ObjectMember.Efdf -> evaluate(member.field.value, context, existing, record.deferAppends, destination) as? PdxValue.Block
                ?: entry.at.fail("Selected member '$sourceKey' is not an object")
        }
        val value = entry.overlay?.let { evaluate(it, context, selected, record.deferAppends, destination) } ?: selected
        record.write(PdxEntry.Field(key, quoted, "=", value))
    }

    private fun write(field: Entry.Field, context: Context, record: Record) {
        val (name, quoted) = resolveName(field.key.name, context)
        val requested = KeyId(name, field.key.suffix?.let { resolveSuffix(it, context) })
        val key = record.canonicalKey(requested)
        validateName(name, quoted, field.at)
        if (field.existing) requireExisting(record, requested, field.at)
        record.requireUnambiguous(key, field.at)
        if (field.operator == "+=") {
            record.append(key, quoted, evaluate(field.value, context), field.at)
            return
        }
        val existing = record.field(key)?.value
        val value = when {
            field.value is Expr.Delete -> null
            field.value is Expr.Bare -> PdxValue.Bare
            field.operator == "=" -> {
                val path = if (field.value is Expr.Block || field.value is Expr.Macro) record.childDestination(key) else rootDestination
                evaluate(field.value, context, existing as? PdxValue.Block, record.deferAppends, path)
            }
            else -> evaluate(field.value, context).also {
                if (it !is PdxValue.Atom) field.value.at.fail("A comparison requires a scalar PDX value")
            }
        }
        record.write(PdxEntry.Field(key, quoted, field.operator, value))
    }

    private fun requireExisting(record: Record, requested: KeyId, at: Location) {
        val path = record.path + requested
        fun fail(reason: String): Nothing {
            val fullPath = path.joinToString("::", transform = KeyId::pathSegment)
            throw EngineFailure(at.diagnostic("': existing' target $fullPath $reason"), existingTarget = true)
        }
        var block = modifierBase ?: fail("requires an '&modifier_file' header")
        for ((index, requested) in path.withIndex()) {
            val key = if (index == path.lastIndex) requested else block.originalKeys[requested] ?: requested
            val segment = key.pathSegment()
            if (key in block.ambiguousKeys) fail("is ambiguous at $segment; use a disambiguated key from lift")
            val member = block.visibleField(key) ?: fail("was not found in the modifier base at $segment")
            if (index < path.lastIndex) {
                block = member.value as? PdxValue.Block ?: fail("is not an object in the modifier base at $segment")
            }
        }
        if (record.liveField(requested)?.value == null) {
            fail(record.removalCause(requested)?.explanation ?: "is no longer present at this location")
        }
    }

    private fun evaluate(
        expression: Expr,
        context: Context,
        base: PdxValue.Block? = null,
        deferAppends: Boolean = false,
        destination: ObjectDestination = rootDestination,
    ): PdxValue =
        withinDepth(expression.at) {
            when (expression) {
                is Expr.Atom -> {
                    val (text, quoted) = resolveName(expression.name, context)
                    validateName(text, quoted, expression.at)
                    PdxValue.Atom(text, quoted)
                }
                is Expr.Parameter -> {
                    val value = parameter(expression.reference, context)
                    if (value is PdxValue.Block && base != null) {
                        Record(base, deferAppends).apply { applyResolved(value, expression.at) }.finish()
                    } else {
                        value
                    }
                }
                is Expr.Block -> {
                    val record = Record(base, deferAppends, destination)
                    apply(expression, context, record)
                    record.finish()
                }
                is Expr.Array -> {
                    val items = expression.items.map {
                        visit(it.at)
                        evaluate(it, context)
                    }
                    PdxValue.Array(expression.kind, items)
                }
                is Expr.Macro -> invoke(expression, context) { body, ctx -> evaluate(body, ctx, base, deferAppends, destination) }
                is Expr.Delete -> expression.at.fail("The delete marker requires a keyed member")
                is Expr.Bare -> expression.at.fail("The bare marker requires a keyed member")
            }
        }

    private fun expand(expression: Expr, context: Context, record: Record) {
        withinDepth(expression.at) {
            when (expression) {
                is Expr.Block -> {
                    val fragment = Record(null, deferAppends = true, ObjectDestination(
                        record.path, record::liveField, record.session, record::removalCause,
                    ))
                    apply(expression, context, fragment)
                    record.applyResolved(fragment.finish(), expression.at)
                }
                is Expr.Array -> expression.items.forEach { expand(it, context, record) }
                is Expr.Macro -> invoke(expression, context) { body, ctx -> expand(body, ctx, record) }
                is Expr.Parameter -> expandResolved(parameter(expression.reference, context), expression.at, record)
                else -> expression.at.fail("Expected an object or an array of objects to expand")
            }
        }
    }

    private fun expandResolved(value: PdxValue, at: Location, record: Record) {
        withinDepth(at) {
            when (value) {
                is PdxValue.Block -> record.applyResolved(value, at)
                is PdxValue.Array -> value.items.forEach { expandResolved(it, at, record) }
                else -> at.fail("Expected an object or an array of objects to expand")
            }
        }
    }

    private fun repeat(repeat: Entry.Repeat, context: Context, record: Record) {
        val items = evaluate(repeat.items, context) as? PdxValue.Array
            ?: repeat.items.at.fail("Repeat items must be an array of objects")
        if (items.items.isEmpty()) return
        val defaults = repeat.defaults?.let { namedValues(evaluate(it, context), it.at) }.orEmpty()
        val contexts = items.items.mapIndexed { index, item ->
            val parameters = context.parameters + defaults + namedValues(item, repeat.items.at)
            context.copy(parameters = parameters + ("index" to PdxValue.Atom(index.toString(), false)))
        }
        val template = repeat.template
        if (template is Expr.Array) {
            for (entry in template.items) {
                for (ctx in contexts) expand(entry, ctx, record)
            }
        } else {
            for (ctx in contexts) expand(template, ctx, record)
        }
    }

    private fun namedValues(value: PdxValue, at: Location): Map<String, PdxValue> {
        if (value !is PdxValue.Block) at.fail("Repeat parameters must be an object")
        value.placement?.requireKeyedObject()
        val result = linkedMapOf<String, PdxValue>()
        for (entry in value.entries) {
            if (entry !is PdxEntry.Field || entry.key.suffix != null || !identifier.matches(entry.key.name)) {
                at.fail("Repeat parameters require identifier keys")
            }
            if (!value.omits(entry.key)) entry.value?.let { result[entry.key.name] = it }
        }
        return result
    }

    private fun <T> invoke(macro: Expr.Macro, caller: Context, run: (Expr, Context) -> T): T {
        val scope = if (macro.reference == null) {
            caller.scope?.find(macro.name)
        } else {
            caller.references[macro.reference]
                ?: macro.at.fail("Reference '" + macro.reference + "' was not imported")
        }
        val definition = scope?.definitions?.get(macro.name) ?: macro.at.fail("Unknown definition '" + macro.name + "'")
        val binding = scope to macro.name
        if (binding in activeMacros) macro.at.fail("Recursive definition '" + macro.name + "'")
        val positional = definition.parameters.keys.iterator()
        val supplied = linkedMapOf<String, Expr>()
        for (argument in macro.arguments) {
            val name = argument.name ?: if (positional.hasNext()) positional.next()
                else argument.at.fail("Too many positional arguments for '${macro.name}'")
            if (name !in definition.parameters) argument.at.fail("Unknown argument '$name' for '${macro.name}'")
            if (supplied.put(name, argument.value) != null) argument.at.fail("Duplicate argument '$name'")
        }
        val missing = definition.parameters.entries.firstOrNull { (name, parameter) ->
            parameter.defaultValue == null && name !in supplied
        }
        if (missing != null) macro.at.fail("Missing required argument '${missing.key}' for '${macro.name}'")
        val arguments = supplied.mapValuesTo(linkedMapOf()) { (_, value) -> evaluate(value, caller) }
        for ((name, parameter) in definition.parameters) {
            if (name !in arguments) {
                arguments[name] = evaluate(requireNotNull(parameter.defaultValue), Context(scope, emptyMap()))
            }
        }
        activeMacros += binding
        try {
            return run(
                definition.body,
                Context(scope, if (macro.reference == null) caller.references else emptyMap(), arguments),
            )
        } finally {
            activeMacros -= binding
        }
    }

    private fun resolveKey(key: Key, context: Context): KeyId =
        KeyId(resolveName(key.name, context).first, key.suffix?.let { resolveSuffix(it, context) })

    private fun resolveSuffix(name: Name, context: Context): String {
        val suffix = resolveName(name, context).first
        if (suffix.isEmpty()) name.at.fail("A virtual suffix cannot be empty")
        return suffix
    }

    private fun resolveName(name: Name, context: Context): Pair<String, Boolean> = when (name) {
        is Name.Literal -> name.text to name.quoted
        is Name.Formatted -> buildString {
            for (part in name.parts) {
                when (part) {
                    is FormatPart.Text -> append(part.text)
                    is FormatPart.Parameter -> {
                        val value = parameter(part, context)
                        if (value !is PdxValue.Atom) part.at.fail("Format parameters must be scalar")
                        append(value.text)
                    }
                }
            }
        } to name.quoted
    }

    private fun parameter(reference: FormatPart.Parameter, context: Context): PdxValue {
        context.parameters[reference.name]?.let { return it }
        val default = reference.defaultValue ?: reference.at.fail("Unknown parameter '" + reference.name + "'")
        return evaluate(default, context)
    }

    private fun validateName(text: String, quoted: Boolean, at: Location) {
        if (!quoted && !isNativeWord(text)) at.fail("Expected a single unquoted PDX token")
    }

    private fun visit(at: Location) {
        if (++visitedEntries > 2_000_000) at.fail("Generated entry limit exceeded")
    }

    private fun <T> withinDepth(at: Location, work: () -> T): T {
        if (++depth > 160) at.fail("Expansion nesting limit exceeded")
        try {
            return work()
        } finally {
            depth--
        }
    }
}

private fun PdxValue.Block.visibleField(key: KeyId): PdxEntry.Field? = entries.firstNotNullOfOrNull { entry ->
    (entry as? PdxEntry.Field)?.takeIf { it.key == key && it.value != null && !omits(key) }
}

private fun PdxValue.Block.removalCause(key: KeyId, session: Any?): ExistingRemoval? {
    val member = entries.firstNotNullOfOrNull { (it as? PdxEntry.Field)?.takeIf { field -> field.key == key } }
    if (member != null) return ExistingRemoval.DELETE.takeIf { member.value == null }
    return removalOrigin?.takeIf { it.session === session }?.cause
}

private fun KeyId.pathSegment() = buildString {
    if (isNativeWord(name) && name.none { it in ":%'@&\$[],()" }) append(name) else appendQuoted(name, '"')
    suffix?.let {
        append('%')
        if (bareSuffix.matches(it)) append(it) else appendQuoted(it, '"')
    }
}

private class Record(
    base: PdxValue.Block?, val deferAppends: Boolean = false, private val destination: ObjectDestination = rootDestination,
) {
    private class MutableKeepSelection(base: KeepSelection? = null) {
        val keys = base?.keys.orEmpty().toMutableSet()
        val names = base?.names.orEmpty().toMutableSet()
    }

    private val entries = base?.entries.orEmpty().toMutableList()
    private val positions = HashMap<KeyId, Int>()
    val finalDeletes = base?.finalDeletes.orEmpty().toMutableSet()
    val finalDeleteNames = base?.finalDeleteNames.orEmpty().toMutableSet()
    private var keepSelection = base?.finalKeep?.let(::MutableKeepSelection)
    private var ambiguousKeys = base?.ambiguousKeys.orEmpty()
    private val finalUniques = base?.finalUniques.orEmpty().toMutableMap()
    private var placement = base?.placement
    private var originalKeys = base?.originalKeys.orEmpty()
    private var appendedItems: MutableMap<KeyId, MutableList<PdxValue>>? = null
    // Removal provenance is valid only in the modifier currently being evaluated.
    private var removalOrigin = destination.ancestorRemoval?.let { cause ->
        destination.session?.let { ExistingRemovalOrigin(it, cause) }
    } ?: base?.removalOrigin

    init {
        entries.forEachIndexed { index, entry ->
            if (entry is PdxEntry.Field) positions[entry.key] = index
        }
    }

    fun field(key: KeyId): PdxEntry.Field? = positions[key]?.let { entries[it] as PdxEntry.Field }

    fun canonicalKey(key: KeyId): KeyId = originalKeys[key] ?: key

    val path get() = destination.path
    val session get() = destination.session

    fun liveField(key: KeyId): PdxEntry.Field? = field(canonicalKey(key)) ?: destination.fallback?.invoke(key)

    fun removalCause(key: KeyId): ExistingRemoval? {
        val local = field(canonicalKey(key))
        if (local != null) return ExistingRemoval.DELETE.takeIf { local.value == null }
        if (destination.fallback?.invoke(key)?.value != null) return null
        return destination.fallbackRemoval?.invoke(key) ?: removalOrigin?.takeIf { it.session === session }?.cause
    }

    fun childDestination(key: KeyId): ObjectDestination {
        val local = field(key)
        val inherited = if (local == null || local.value is PdxValue.Block) {
            destination.fallback?.invoke(key)?.value as? PdxValue.Block
        } else null
        return ObjectDestination(
            path + key,
            inherited?.let { block -> { block.visibleField(block.originalKeys[it] ?: it) } },
            session,
            inherited?.let { block -> { block.removalCause(block.originalKeys[it] ?: it, session) } },
            if (local?.value == null) removalCause(key) else null,
        )
    }

    fun requireUnambiguous(key: KeyId, at: Location) {
        if (key in ambiguousKeys) at.fail("Ambiguous original member '$key'; use a disambiguated key from lift")
    }

    fun keep(at: Location, keys: Iterable<KeyId> = emptyList(), names: Iterable<String> = emptyList()) {
        val selection = keepSelection ?: MutableKeepSelection().also { keepSelection = it }
        for (member in keys) {
            val key = canonicalKey(member)
            requireUnambiguous(key, at)
            selection.keys += key
        }
        selection.names += names
    }

    fun markUnique(key: KeyId, at: Location) {
        requireUnambiguous(key, at)
        finalUniques.putIfAbsent(key, at)
    }

    fun place(position: ObjectPlacement) {
        if (placement != null) position.at.fail(singlePlacement)
        placement = position
    }

    fun add(item: PdxEntry.Item) {
        entries += item
    }

    fun write(field: PdxEntry.Field) {
        appendedItems?.remove(field.key)
        store(field)
    }

    private fun store(field: PdxEntry.Field) {
        val index = positions.putIfAbsent(field.key, entries.size)
        if (index == null) entries += field else entries[index] = field
    }

    fun append(key: KeyId, quoted: Boolean, new: PdxValue?, at: Location) {
        if (new !is PdxValue.Array) at.fail("'+=' requires an array on the right")
        val current = field(key)
        val previous = when (val old = current?.value) {
            null -> emptyList()
            is PdxValue.Array -> {
                if (old.kind != new.kind) at.fail("'+=' requires the same array type on both sides")
                old.items
            }
            is PdxValue.Block -> {
                if (!old.nativeEmpty || new.kind != ArrayKind.BRACES) at.fail("'+=' requires an array on the left")
                emptyList()
            }
            else -> at.fail("'+=' requires an array on the left")
        }
        val pending = if (deferAppends && current == null) at else current?.appendAt
        val buffers = appendedItems ?: hashMapOf<KeyId, MutableList<PdxValue>>().also { appendedItems = it }
        val items = buffers.getOrPut(key) { previous.toMutableList() }
        items.addAll(new.items)
        store(PdxEntry.Field(key, quoted, "=", new.copy(items = items), pending))
    }

    fun applyResolved(record: PdxValue.Block, at: Location) {
        for (entry in record.entries) {
            when (entry) {
                is PdxEntry.Item -> add(entry)
                is PdxEntry.Field -> {
                    val key = canonicalKey(entry.key)
                    requireUnambiguous(key, at)
                    val appendAt = entry.appendAt
                    if (appendAt != null) {
                        append(key, entry.quoted, entry.value, appendAt)
                        continue
                    }
                    val old = field(key)?.value as? PdxValue.Block
                    val new = entry.value
                    val value = if (entry.operator == "=" && new is PdxValue.Block &&
                        (old != null || (!deferAppends && new.hasPendingAppends))
                    ) {
                        Record(old, deferAppends).apply { applyResolved(new, at) }.finish()
                    } else {
                        new
                    }
                    write(entry.copy(key = key, value = value))
                }
            }
        }
        for (member in record.finalDeletes) {
            val key = canonicalKey(member)
            requireUnambiguous(key, at)
            finalDeletes += key
        }
        finalDeleteNames += record.finalDeleteNames
        record.finalKeep?.let { keep(at, it.keys, it.names) }
        for ((key, location) in record.finalUniques) markUnique(canonicalKey(key), location)
        record.placement?.let(::place)
    }

    fun clear() {
        // Detached template resets apply within the fragment.
        if (!deferAppends) removalOrigin = session?.let { ExistingRemovalOrigin(it, ExistingRemoval.REPLACE) }
        entries.clear()
        positions.clear()
        finalDeletes.clear()
        finalDeleteNames.clear()
        keepSelection = null
        finalUniques.clear()
        appendedItems = null
        ambiguousKeys = emptySet()
        originalKeys = emptyMap()
    }

    private fun snapshotEntries(): List<PdxEntry> {
        val buffers = appendedItems ?: return entries.toList()
        return entries.map { entry ->
            if (entry !is PdxEntry.Field || entry.key !in buffers) entry else {
                val array = entry.value as PdxValue.Array
                entry.copy(value = array.copy(items = array.items.toList()))
            }
        }
    }

    fun finish() = PdxValue.Block(
        snapshotEntries(), finalDeletes.toSet(), ambiguousKeys, finalUniques = finalUniques.toMap(), placement = placement,
        originalKeys = originalKeys, finalDeleteNames = finalDeleteNames.toSet(),
        finalKeep = keepSelection?.let { KeepSelection(it.keys.toSet(), it.names.toSet()) },
        removalOrigin = removalOrigin,
    )
}

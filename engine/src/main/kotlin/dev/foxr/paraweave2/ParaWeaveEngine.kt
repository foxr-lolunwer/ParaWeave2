package dev.foxr.paraweave2

import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Callers provide data and reference snapshots and decide where to publish the result. */
object ParaWeaveEngine {
    @JvmStatic
    @JvmOverloads
    fun lift(
        original: SourceFile,
        forceVirtualKeys: Set<String> = emptySet(),
        virtualObjectKeys: Set<String> = emptySet(),
    ): EngineResult = result {
        render(liftOriginal(original, forceVirtualKeys, virtualObjectKeys), efdf = true)
    }

    @JvmStatic
    @JvmOverloads
    fun compile(
        source: SourceFile,
        references: List<SourceFile> = emptyList(),
        options: CompileOptions = CompileOptions(),
    ): EngineResult {
        val index = ReferenceIndex.build(references)
        return withReferenceDiagnostics(index, CompileSession(index, options, listOf(source)).compile(source))
    }

    @JvmStatic
    @JvmOverloads
    fun compileAll(
        sources: List<SourceFile>,
        references: List<SourceFile> = emptyList(),
        parallelism: Int = Runtime.getRuntime().availableProcessors(),
        options: CompileOptions = CompileOptions(),
    ): BatchResult {
        require(parallelism > 0) { "Parallelism must be positive" }
        val index = ReferenceIndex.build(references)
        val session = CompileSession(index, options, sources)
        val workers = minOf(parallelism, sources.size)
        val files = if (workers <= 1) {
            sources.map(session::compile)
        } else {
            Executors.newFixedThreadPool(workers).use { executor ->
                executor.invokeAll(sources.map { source ->
                    Callable { session.compile(source) }
                }).map { it.get() }
            }
        }
        return BatchResult(files, index.diagnostics)
    }

    @Deprecated("Use &modifier_file with compile or compileAll")
    @JvmStatic
    @JvmOverloads
    fun patch(
        original: SourceFile,
        overlay: SourceFile,
        references: List<SourceFile> = emptyList(),
        forceVirtualKeys: Set<String> = emptySet(),
    ): EngineResult {
        val index = ReferenceIndex.build(references)
        val warnings = linkedSetOf<Diagnostic>()
        val inputs = linkedSetOf<Path>()
        val compiled = result {
            val base = liftOriginal(original, forceVirtualKeys)
            return@result CompileSession(index, CompileOptions(forceVirtualKeys), listOf(overlay))
                .renderOverlay(overlay, base, warnings, inputs)
        }
        return withReferenceDiagnostics(index, compiled.copy(diagnostics = warnings.toList() + compiled.diagnostics, modifierInputs = inputs))
    }

    @JvmStatic
    @JvmOverloads
    fun validateSyntax(source: SourceFile, virtualObjectKeys: Set<String> = emptySet()): List<Diagnostic> = try {
        when {
            source.name.endsWith(".paths.efdf", true) -> {
                parseAliases(source)
                emptyList()
            }
            source.name.endsWith(".mod.efdf", true) -> {
                Parser(source).read()
                emptyList()
            }
            else -> parseData(source).let { data ->
                data.placementWarnings + inspectVirtualObjects(data.body, virtualObjectKeys)
            }
        }
    } catch (failure: EngineFailure) {
        listOf(failure.diagnostic)
    }

    @JvmStatic
    @JvmOverloads
    fun resolveModifierInput(source: SourceFile, pathAliases: Map<String, Path> = emptyMap()): ModifierInputResult = try {
        val modifier = Parser(source).readModifierHeader()
        ModifierInputResult(modifier?.let { resolveModifierPath(it, pathAliases) })
    } catch (failure: EngineFailure) {
        ModifierInputResult(null, listOf(failure.diagnostic))
    }

    @JvmStatic
    fun readOutputFile(source: SourceFile): OutputFileResult = try {
        if (isConfigurationFile(source.name) || source.name.endsWith(".ref.efdf", true)) {
            OutputFileResult(null)
        } else {
            OutputFileResult(outputTarget(source, Parser(source).readHeader()).name)
        }
    } catch (failure: EngineFailure) {
        OutputFileResult(null, listOf(failure.diagnostic))
    }

    @JvmStatic
    fun validateReference(source: SourceFile): List<Diagnostic> = readReference(source).diagnostics

    @JvmStatic
    fun readReference(source: SourceFile): ReferenceResult {
        val index = ReferenceIndex.build(listOf(source))
        return ReferenceResult(index.singleExportName, index.diagnostics)
    }

    @JvmStatic
    fun readPathTable(source: SourceFile): PathTableResult = try {
        PathTableResult(parseAliases(source))
    } catch (failure: EngineFailure) {
        PathTableResult(emptyMap(), listOf(failure.diagnostic))
    }

    @JvmStatic
    fun isConfigurationFile(name: String): Boolean =
        name.endsWith(".paths.efdf", true) || name.endsWith(".mod.efdf", true)

    @JvmStatic
    fun isReference(source: SourceFile): Boolean {
        if (source.name.endsWith(".ref.efdf", true)) return true
        if ("&export" !in source.text) return false
        return try {
            Parser(source).read().entries.any { it is Entry.Export }
        } catch (_: EngineFailure) {
            false
        }
    }

    private fun withReferenceDiagnostics(index: ReferenceIndex, result: EngineResult): EngineResult =
        if (result.successful) result else result.copy(diagnostics = (result.diagnostics + index.diagnostics).distinct())

    private fun result(parse: () -> String): EngineResult = try {
        EngineResult(parse())
    } catch (failure: EngineFailure) {
        EngineResult(null, listOf(failure.diagnostic))
    }
}

private fun liftOriginal(source: SourceFile, forced: Set<String>, virtualObjects: Set<String> = emptySet()): PdxValue.Block {
    if (source.name.endsWith(".yml", true) || source.name.endsWith(".yaml", true)) {
        Location(source, 0).fail("Native YAML input is unavailable; write HOI4 localization in a '.yml.efdf' file")
    }
    return Lifter(forced, virtualObjects).lift(Parser(source, native = true).read())
}

private data class DataFile(
    val body: Expr.Block,
    val imports: List<ImportId>,
    val modifier: Entry.ModifierFile?,
    val placementWarnings: List<Diagnostic>,
    val output: OutputTarget,
)

private fun parseData(source: SourceFile): DataFile {
    if (ParaWeaveEngine.isConfigurationFile(source.name)) Location(source, 0).fail("A configuration file has no PDX output")
    val parser = Parser(source)
    val root = parser.read()
    val imports = mutableListOf<ImportId>()
    val entries = mutableListOf<Entry>()
    var modifier: Entry.ModifierFile? = null
    for (entry in root.entries) {
        when (entry) {
            is Entry.Import -> imports += entry.ids
            is Entry.ModifierFile -> {
                if (modifier != null) entry.at.fail("Duplicate '&modifier_file'")
                if (entries.any { it !is Entry.Define }) entry.at.fail("'&modifier_file' belongs in the data file header")
                if (entry.path.isBlank()) entry.at.fail("The modifier file path is empty")
                modifier = entry
            }
            is Entry.Export -> entry.at.fail("A reference file has no PDX output")
            is Entry.Localization, is Entry.OutputName -> {
                if (entries.any { it !is Entry.Define }) entry.at.fail("Output metadata belongs in the data file header")
            }
            else -> entries += entry
        }
    }
    val placementWarnings = if (modifier == null) parser.inactivePlacementWarnings() else emptyList()
    return DataFile(root.copy(entries = entries), imports, modifier, placementWarnings, outputTarget(source, root.entries))
}

private class CompileSession(
    private val references: ReferenceIndex,
    private val options: CompileOptions,
    sources: List<SourceFile>,
) {
    private val snapshots = sources.mapNotNull { source ->
        sourcePath(source.name)?.let { it to source.text }
    }.toMap()
    private val bases = ConcurrentHashMap<Path, Result<Base>>()
    private val objectSources = ConcurrentHashMap<Path, Result<ObjectSource>>()
    private val dependencySnapshots = ConcurrentHashMap<Path, Result<SourceFile>>()

    private sealed interface Base {
        data class Native(val block: PdxValue.Block) : Base
        data class Efdf(val data: DataFile) : Base
    }

    private sealed interface ObjectSource {
        data class Native(val block: PdxValue.Block) : ObjectSource
        data class Efdf(val block: Expr.Block) : ObjectSource
    }

    fun compile(source: SourceFile): EngineResult {
        val inputs = linkedSetOf<Path>()
        val warnings = linkedSetOf<Diagnostic>()
        return try {
            val active = linkedSetOf<Path>()
            sourcePath(source.name)?.let { active.add(it) }
            val parsed = parseData(source)
            val block = build(parsed, active, inputs, warnings)
            EngineResult(parsed.output.render(block), warnings.toList(), inputs, parsed.output.name)
        } catch (failure: EngineFailure) {
            EngineResult(null, warnings.toList() + failure.diagnostic, inputs)
        }
    }

    fun renderOverlay(source: SourceFile, base: PdxValue.Block, warnings: MutableSet<Diagnostic>, inputs: MutableSet<Path>): String {
        val parsed = parseData(source)
        parsed.modifier?.at?.fail("The deprecated patch API requires an overlay without '&modifier_file'")
        return parsed.output.render(apply(parsed, base, warnings, inputs))
    }

    private fun build(
        data: DataFile,
        active: MutableSet<Path>,
        inputs: MutableSet<Path>,
        warnings: MutableSet<Diagnostic>,
    ): PdxValue.Block {
        val modifier = data.modifier ?: return apply(data, null, warnings, inputs)
        val path = resolveModifierPath(modifier, options.pathAliases)
        inputs.add(path)
        if (!active.add(path)) modifier.at.fail("Cyclic '&modifier_file' dependency: $path")
        if (active.size > 160) modifier.at.fail("Modifier file nesting limit exceeded")
        try {
            val base = try {
                bases.computeIfAbsent(path, ::loadBase).getOrThrow()
            } catch (error: IOException) {
                modifier.at.fail("Cannot read modifier file '$path': " + error.message)
            } catch (error: SecurityException) {
                modifier.at.fail("Cannot access modifier file '$path': " + error.message)
            }
            val block = when (base) {
                is Base.Native -> base.block
                is Base.Efdf -> build(base.data, active, inputs, warnings)
            }
            return apply(data, block, warnings, inputs)
        } finally {
            active.remove(path)
        }
    }

    private fun loadBase(path: Path): Result<Base> {
        return try {
            val source = readSource(path)
            val base = if (path.toString().endsWith(".efdf", ignoreCase = true)) {
                Base.Efdf(parseData(source))
            } else {
                Base.Native(liftOriginal(source, options.forceVirtualKeys, options.virtualObjectKeys(path)))
            }
            Result.success(base)
        } catch (error: IOException) {
            Result.failure(error)
        } catch (error: SecurityException) {
            Result.failure(error)
        } catch (error: EngineFailure) {
            Result.failure(error)
        }
    }

    private fun readSource(path: Path): SourceFile = dependencySnapshots.computeIfAbsent(path) {
        runCatching { SourceFile(path.toString(), snapshots[path] ?: options.readFile(path)) }
    }.getOrThrow()

    private fun readObject(file: String, keys: List<KeyId>, at: Location, inputs: MutableSet<Path>): ObjectInput {
        val path = resolveInputPath(file, at, "&get_object", options.pathAliases)
        inputs.add(path)
        val source = try {
            objectSources.computeIfAbsent(path) {
                runCatching {
                    val input = readSource(path)
                    if (path.toString().endsWith(".efdf", true)) ObjectSource.Efdf(Parser(input).read())
                    else ObjectSource.Native(liftOriginal(input, options.forceVirtualKeys, options.virtualObjectKeys(path)))
                }
            }.getOrThrow()
        } catch (error: IOException) {
            at.fail("Cannot read object source '$path': ${error.message}")
        } catch (error: SecurityException) {
            at.fail("Cannot access object source '$path': ${error.message}")
        }
        val member = when (source) {
            is ObjectSource.Native -> selectNativeObject(source.block, keys, at)
            is ObjectSource.Efdf -> selectEfdfObject(source.block, keys, at)
        }
        return ObjectInput(path, member)
    }

    private fun apply(
        data: DataFile, base: PdxValue.Block?, warnings: MutableSet<Diagnostic>, inputs: MutableSet<Path>,
    ): PdxValue.Block {
        warnings += data.placementWarnings
        val imports = data.imports.associate { import ->
            if (!identifier.matches(import.id)) import.at.fail("Invalid reference identifier '" + import.id + "'")
            import.id to references.resolve(import)
        }
        return Evaluator(imports, placeObjects = data.modifier != null, warn = { warnings.add(it) },
            readObject = { file, keys, at -> readObject(file, keys, at, inputs) }).build(data.body, base)
    }

}

private fun resolveModifierPath(modifier: Entry.ModifierFile, aliases: Map<String, Path>): Path =
    resolveInputPath(modifier.path, modifier.at, "&modifier_file", aliases)

private class ReferenceIndex(
    private val modules: Map<String, Scope>,
    private val ambiguous: Set<String>,
    val diagnostics: List<Diagnostic>,
    val singleExportName: String?,
) {
    fun resolve(import: ImportId): Scope {
        if (import.id in ambiguous) import.at.fail("Ambiguous reference identifier '" + import.id + "'")
        return modules[import.id] ?: import.at.fail("Reference '" + import.id + "' was not provided")
    }

    companion object {
        fun build(sources: List<SourceFile>): ReferenceIndex {
            val modules = linkedMapOf<String, Scope>()
            val declarations = linkedMapOf<String, Location>()
            val ambiguous = mutableSetOf<String>()
            val diagnostics = mutableListOf<Diagnostic>()
            for (source in sources) {
                try {
                    val root = Parser(source).read()
                    val exports = root.entries.filterIsInstance<Entry.Export>()
                    if (exports.size != 1) root.at.fail("A reference file requires one root '&export'")
                    val export = exports.single()
                    if (!identifier.matches(export.id)) export.at.fail("Invalid reference identifier '" + export.id + "'")
                    val first = declarations.putIfAbsent(export.id, export.at)
                    if (first != null) {
                        ambiguous += export.id
                        diagnostics += export.at.diagnostic("Duplicate reference identifier '" + export.id + "' in " + first.source.name)
                    }

                    for (entry in root.entries) {
                        if (entry !is Entry.Export && entry !is Entry.Define) {
                            entry.at.fail("A reference file can contain only root '&export' and '&define'")
                        }
                    }
                    val scope = Scope(null, definitions(root))
                    if (first == null) modules[export.id] = scope
                } catch (failure: EngineFailure) {
                    diagnostics += failure.diagnostic
                }
            }
            return ReferenceIndex(modules, ambiguous, diagnostics, declarations.keys.singleOrNull())
        }
    }
}

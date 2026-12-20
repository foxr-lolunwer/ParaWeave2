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
    ): EngineResult = try {
        if (original.name.endsWith(".yml", true)) {
            liftLocalization(original)
        } else {
            EngineResult(render(liftOriginal(original, forceVirtualKeys, virtualObjectKeys), efdf = true))
        }
    } catch (failure: EngineFailure) {
        EngineResult(null, listOf(failure.diagnostic))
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
                inspectVirtualObjects(data.body, virtualObjectKeys)
            }
        }
    } catch (failure: EngineFailure) {
        listOf(failure.diagnostic)
    }

    /** Checks the first failing ': existing' target using the same inputs and evaluation order as compilation. */
    @JvmStatic
    fun validateExistingTargets(source: SourceFile, references: List<SourceFile>, options: CompileOptions): List<Diagnostic> =
        CompileSession(ReferenceIndex.build(references), options, listOf(source)).validateExistingTargets(source)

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
    fun validateReference(source: SourceFile): List<Diagnostic> =
        ReferenceIndex.build(listOf(source), inspectDeclarations = true).diagnostics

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
    val output: OutputTarget,
)

private fun parseData(source: SourceFile): DataFile {
    if (ParaWeaveEngine.isConfigurationFile(source.name)) Location(source, 0).fail("A configuration file has no PDX output")
    if (source.name.endsWith(".ref.efdf", true)) Location(source, 0).fail("A reference file has no PDX output")
    val root = Parser(source).read()
    val imports = mutableListOf<ImportId>()
    val entries = mutableListOf<Entry>()
    var modifier: Entry.ModifierFile? = null
    var inHeader = true
    for (entry in root.entries) {
        when (entry) {
            is Entry.Import -> {
                inHeader = false
                imports += entry.ids
            }
            is Entry.ModifierFile -> {
                if (modifier != null) entry.at.fail("Duplicate '&modifier_file'")
                if (!inHeader) entry.at.fail("'&modifier_file' belongs in the data file header")
                if (entry.path.isBlank()) entry.at.fail("The modifier file path is empty")
                modifier = entry
            }
            is Entry.Export -> entry.at.fail("A reference file has no PDX output")
            is Entry.Localization, is Entry.OutputName -> {
                if (!inHeader) {
                    val directive = if (entry is Entry.Localization) "&loc" else "&output_name"
                    entry.at.fail("'$directive' belongs in the data file header")
                }
            }
            else -> {
                inHeader = false
                entries += entry
            }
        }
    }
    return DataFile(root.copy(entries = entries), imports, modifier, outputTarget(source, root.entries))
}

private class CompileSession(
    private val references: ReferenceIndex,
    private val options: CompileOptions,
    sources: List<SourceFile>,
) {
    private val snapshots = sources.mapNotNull { source ->
        sourcePath(source.name)?.let { it to source.text }
    }.toMap()
    private val efdfBases = ConcurrentHashMap<Path, Result<DataFile>>()
    private val nativeInputs = ConcurrentHashMap<Path, Result<PdxValue.Block>>()
    private val efdfObjects = ConcurrentHashMap<Path, Result<Expr.Block>>()
    private val dependencySnapshots = ConcurrentHashMap<Path, Result<SourceFile>>()

    fun compile(source: SourceFile): EngineResult {
        val inputs = linkedSetOf<Path>()
        return try {
            val active = linkedSetOf<Path>()
            sourcePath(source.name)?.let { active.add(it) }
            val parsed = parseData(source)
            val block = build(parsed, active, inputs)
            EngineResult(parsed.output.render(block), modifierInputs = inputs, outputName = parsed.output.name)
        } catch (failure: EngineFailure) {
            EngineResult(null, listOf(failure.diagnostic), inputs)
        }
    }

    fun validateExistingTargets(source: SourceFile): List<Diagnostic> = try {
        val active = linkedSetOf<Path>()
        sourcePath(source.name)?.let { active.add(it) }
        build(parseData(source), active, linkedSetOf())
        emptyList()
    } catch (failure: EngineFailure) {
        if (failure.existingTarget && failure.diagnostic.source == source.name) listOf(failure.diagnostic) else emptyList()
    }

    private fun build(
        data: DataFile,
        active: MutableSet<Path>,
        inputs: MutableSet<Path>,
    ): PdxValue.Block {
        val imports = resolveImports(data)
        val modifier = data.modifier ?: return apply(data, null, imports, inputs)
        val path = resolveModifierPath(modifier, options.pathAliases)
        inputs.add(path)
        if (!active.add(path)) modifier.at.fail("Cyclic '&modifier_file' dependency: $path")
        if (active.size > 160) modifier.at.fail("Modifier file nesting limit exceeded")
        try {
            val block = try {
                if (path.isEfdf()) {
                    val base = efdfBases.computeIfAbsent(path) { runCatching { parseData(readSource(it)) } }.getOrThrow()
                    build(base, active, inputs)
                } else {
                    nativeInput(path)
                }
            } catch (error: IOException) {
                modifier.at.fail("Cannot read modifier file '$path': " + error.message)
            } catch (error: SecurityException) {
                modifier.at.fail("Cannot access modifier file '$path': " + error.message)
            }
            return apply(data, block, imports, inputs, path)
        } finally {
            active.remove(path)
        }
    }

    private fun Path.isEfdf(): Boolean = toString().endsWith(".efdf", true)

    private fun nativeInput(path: Path): PdxValue.Block = nativeInputs.computeIfAbsent(path) {
        runCatching { liftOriginal(readSource(it), options.forceVirtualKeys, options.virtualObjectKeys(it)) }
    }.getOrThrow()

    private fun readSource(path: Path): SourceFile = dependencySnapshots.computeIfAbsent(path) {
        runCatching { SourceFile(path.toString(), snapshots[path] ?: options.readFile(path)) }
    }.getOrThrow()

    private fun readObject(
        file: String?, directive: String, at: Location, inputs: MutableSet<Path>,
        modifierPath: Path?, base: PdxValue.Block?,
    ): ObjectInput {
        val path = if (file != null) resolveInputPath(file, at, directive, options.pathAliases)
            else modifierPath ?: at.fail("'$directive' requires a 'file' member outside a modifier file")
        inputs.add(path)
        if (path == modifierPath && base != null) return ObjectInput.Native(path, base, modifierBase = true)
        return try {
            if (path.isEfdf()) {
                val root = efdfObjects.computeIfAbsent(path) { runCatching { Parser(readSource(it)).read() } }.getOrThrow()
                ObjectInput.Efdf(path, root)
            } else {
                ObjectInput.Native(path, nativeInput(path))
            }
        } catch (error: IOException) {
            at.fail("Cannot read object source '$path': ${error.message}")
        } catch (error: SecurityException) {
            at.fail("Cannot access object source '$path': ${error.message}")
        }
    }

    private fun resolveImports(data: DataFile): Map<String, Scope> = data.imports.associate { import ->
        if (!identifier.matches(import.id)) import.at.fail("Invalid reference identifier '" + import.id + "'")
        import.id to references.resolve(import)
    }

    private fun apply(
        data: DataFile, base: PdxValue.Block?, imports: Map<String, Scope>,
        inputs: MutableSet<Path>, modifierPath: Path? = null,
    ): PdxValue.Block {
        return Evaluator(imports) { file, directive, at ->
            readObject(file, directive, at, inputs, modifierPath, base)
        }.build(data.body, base)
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
        fun build(sources: List<SourceFile>, inspectDeclarations: Boolean = false): ReferenceIndex {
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
                    if (inspectDeclarations) diagnostics += inspectVirtualObjects(root, emptySet())
                } catch (failure: EngineFailure) {
                    diagnostics += failure.diagnostic
                }
            }
            return ReferenceIndex(modules, ambiguous, diagnostics, declarations.keys.singleOrNull())
        }
    }
}

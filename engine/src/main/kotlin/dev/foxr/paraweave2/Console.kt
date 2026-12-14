package dev.foxr.paraweave2

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val status = try {
        Console.run(args.toList())
    } catch (error: IOException) {
        System.err.println(error.message)
        2
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        2
    }
    if (status != 0) exitProcess(status)
}

private object Console {
    fun run(args: List<String>): Int {
        if (args == listOf("--version")) {
            println("ParaWeaveEngine " + (javaClass.`package`.implementationVersion ?: "development"))
            return 0
        }
        if (args.isEmpty() || args[0] in setOf("help", "--help", "-h")) {
            println(usage)
            return 0
        }

        val command = args[0]
        val options = Options.parse(args.drop(1))
        val paths = options.inputs
        require(command in setOf("lift", "compile", "compile-all")) { "Unknown command '$command'" }
        require(options.references.isEmpty() || command != "lift") { "'--reference' is unavailable for lift" }
        require(options.paths == null || command != "lift") { "'--paths' is unavailable for lift" }
        require(command == "compile-all" || options.root == null && options.jobs == null) {
            "'--root' and '--jobs' require compile-all"
        }

        val aliases = options.paths?.let { path ->
            require(path.fileName.toString().endsWith(".paths.efdf", true)) { "Expected a '*.paths.efdf' path table: $path" }
            val table = ParaWeaveEngine.readPathTable(read(path))
            table.diagnostics.forEach(::printDiagnostic)
            if (table.diagnostics.isNotEmpty()) return 1
            table.aliases
        }.orEmpty()
        val compilation = CompileOptions(forceVirtualKeys = options.virtualKeys, pathAliases = aliases)
        if (command == "compile-all") return compileAll(options, compilation)
        require(paths.size == 1) { "Provide one input file" }
        val input = read(paths[0])
        val references = options.references.map(::read)
        val result = if (command == "lift") {
            ParaWeaveEngine.lift(input, options.virtualKeys)
        } else {
            ParaWeaveEngine.compile(input, references, compilation)
        }
        result.diagnostics.forEach(::printDiagnostic)
        val text = result.text ?: return 1
        if (options.output == null) {
            System.out.write(text.toByteArray(Charsets.UTF_8))
            System.out.flush()
        } else {
            val protected = protectedInputs(options) + result.modifierInputs
            require(options.output.toAbsolutePath().normalize() !in protected) {
                "The output would overwrite a source input: " + options.output
            }
            publish(options.output, text)
        }
        return 0
    }

    private fun compileAll(options: Options, compilation: CompileOptions): Int {
        require(options.inputs.isNotEmpty()) { "Provide at least one EFDF input file" }
        val output = requireNotNull(options.output) { "Provide an output directory with '--output'" }
        val inputs = options.inputs.filterNot {
            val name = it.fileName.toString()
            ParaWeaveEngine.isConfigurationFile(name) || name.endsWith(".ref.efdf", true)
        }
        val root = options.root?.toAbsolutePath()?.normalize()
        val relatives = inputs.map { path ->
            val name = path.fileName.toString()
            require(name.length > 5 && name.endsWith(".efdf", ignoreCase = true)) {
                "An input must end in .efdf: $path"
            }
            if (root == null) {
                path.fileName
            } else {
                val absolute = path.toAbsolutePath().normalize()
                require(absolute.startsWith(root)) { "Input is outside '--root': $path" }
                root.relativize(absolute)
            }
        }

        val readable = mutableListOf<Pair<SourceFile, Path>>()
        var failed = false
        for ((index, path) in inputs.withIndex()) {
            try {
                val source = read(path)
                if (!ParaWeaveEngine.isReference(source)) readable += source to relatives[index]
            } catch (error: IOException) {
                failed = true
                System.err.println(path.toString() + ": " + error.message)
            }
        }
        val sources = readable.map { it.first }
        val result = ParaWeaveEngine.compileAll(
            sources,
            options.references.map(::read),
            options.jobs ?: Runtime.getRuntime().availableProcessors(),
            compilation,
        )
        result.referenceDiagnostics.forEach(::printDiagnostic)
        failed = failed || result.referenceDiagnostics.isNotEmpty()
        val destinations = result.files.mapIndexed { index, file ->
            file.outputName?.let { output.resolve(readable[index].second.resolveSibling(it)).normalize() }
        }
        val outputPaths = destinations.filterNotNull().map { it.toAbsolutePath().toString().lowercase(Locale.ROOT) }
        require(outputPaths.distinct().size == outputPaths.size) {
            "Multiple inputs map to the same output path. Use distinct output names or '--root' to preserve source subdirectories."
        }
        val protected = result.files.flatMapTo(protectedInputs(options)) { it.modifierInputs }
        for ((index, file) in result.files.withIndex()) {
            file.diagnostics.forEach(::printDiagnostic)
            val text = file.text
            if (text == null) {
                failed = true
            } else {
                val destination = requireNotNull(destinations[index])
                if (destination.toAbsolutePath().normalize() in protected) {
                    failed = true
                    System.err.println("The output would overwrite a source input: $destination")
                    continue
                }
                try {
                    publish(destination, text)
                } catch (error: IOException) {
                    failed = true
                    System.err.println(destination.toString() + ": " + error.message)
                }
            }
        }
        return if (failed) 1 else 0
    }

    private fun protectedInputs(options: Options): MutableSet<Path> =
        (options.inputs + options.references + listOfNotNull(options.paths)).mapTo(hashSetOf()) {
            it.toAbsolutePath().normalize()
        }

    private fun read(path: Path) = SourceFile(path.toString(), Files.readString(path, Charsets.UTF_8))

    private fun publish(path: Path, text: String) {
        val destination = path.toAbsolutePath().normalize()
        Files.createDirectories(destination.parent)
        val temporary = Files.createTempFile(destination.parent, ".paraweave-", ".tmp")
        try {
            Files.writeString(temporary, text, Charsets.UTF_8)
            try {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun printDiagnostic(value: Diagnostic) {
        val warning = if (value.severity == DiagnosticSeverity.WARNING) "warning: " else ""
        System.err.println(value.source + ":" + value.line + ":" + value.column + ": " + warning + value.message)
    }

    private val usage = """
        ParaWeaveEngine 2

          paraweave --version
          paraweave lift <original> [-o file] [--virtual-key name]...
          paraweave compile <source.efdf> [-o file] [--reference file]... [--virtual-key name]... [--paths file.paths.efdf]
          paraweave compile-all <source.efdf>... -o directory [--root path] [--jobs n] [--reference file]... [--paths file.paths.efdf]

        Inputs and outputs use UTF-8. A single result goes to stdout unless -o is supplied.
    """.trimIndent()
}

private data class Options(
    val inputs: List<Path>,
    val references: List<Path>,
    val virtualKeys: Set<String>,
    val output: Path?,
    val root: Path?,
    val jobs: Int?,
    val paths: Path?,
) {
    companion object {
        fun parse(args: List<String>): Options {
            val inputs = mutableListOf<Path>()
            val references = mutableListOf<Path>()
            val virtualKeys = linkedSetOf<String>()
            var output: Path? = null
            var root: Path? = null
            var jobs: Int? = null
            var paths: Path? = null
            var index = 0
            fun optionValue(option: String): String {
                require(index < args.size) { "Missing value for '$option'" }
                return args[index++]
            }
            while (index < args.size) {
                val arg = args[index++]
                when (arg) {
                    "--" -> {
                        inputs += args.drop(index).map(Path::of)
                        break
                    }
                    "-o", "--output" -> output = Path.of(optionValue(arg))
                    "--root" -> root = Path.of(optionValue(arg))
                    "--reference", "-r" -> references.add(Path.of(optionValue(arg)))
                    "--paths" -> {
                        require(paths == null) { "Provide only one path table with '--paths'" }
                        paths = Path.of(optionValue(arg))
                    }
                    "--virtual-key" -> virtualKeys += optionValue(arg)
                    "--jobs" -> {
                        jobs = optionValue(arg).toIntOrNull()
                        require(jobs != null && jobs > 0) { "'--jobs' requires a positive integer" }
                    }
                    else -> {
                        require(!arg.startsWith('-')) { "Unknown option '$arg'" }
                        inputs.add(Path.of(arg))
                    }
                }
            }
            return Options(inputs, references, virtualKeys, output, root, jobs, paths)
        }
    }
}

package dev.foxr.paraweave.intellij.preview

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.util.messages.Topic
import dev.foxr.paraweave.intellij.Hoi4Objects
import dev.foxr.paraweave2.CompileOptions
import dev.foxr.paraweave2.Diagnostic
import dev.foxr.paraweave2.DiagnosticSeverity
import dev.foxr.paraweave2.EngineResult
import dev.foxr.paraweave2.ParaWeaveEngine
import dev.foxr.paraweave2.SourceFile
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.name

class ReferenceSetting(var path: String = "", var enabled: Boolean = true)

@Service(Service.Level.PROJECT)
@State(name = "ParaWeaveReferenceFiles", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ReferenceSettings(private val project: Project) : PersistentStateComponent<ReferenceSettings.StateData> {
    internal val modifications = SimpleModificationTracker()
    class StateData {
        var references: MutableList<ReferenceSetting> = mutableListOf()
        var pathTable: String = ""
    }

    private var data = StateData()

    override fun getState() = data
    override fun loadState(state: StateData) {
        data = state
        modifications.incModificationCount()
    }

    fun snapshot() = data.references.map { ReferenceSetting(it.path, it.enabled) }

    var pathTable: String
        get() = data.pathTable
        set(value) {
            if (data.pathTable == value) return
            data.pathTable = value
            notifyChange()
        }

    fun replace(references: List<ReferenceSetting>) {
        data.references = references.map { ReferenceSetting(it.path, it.enabled) }.toMutableList()
        notifyChange()
    }

    internal fun setReferenceEnabled(path: String, enabled: Boolean) {
        val reference = data.references.find { it.path == path } ?: return
        if (reference.enabled == enabled) return
        reference.enabled = enabled
        notifyChange()
    }

    internal fun addReferences(paths: List<Path>) {
        val root = projectRoot(project) ?: return
        val items = snapshot().toMutableList()
        val known = items.mapNotNullTo(hashSetOf()) { item ->
            runCatching { root.resolve(item.path).normalize() }.getOrNull()
        }
        for (path in paths) {
            if (known.add(path)) items += ReferenceSetting(storedPath(root, path))
        }
        if (items.size != data.references.size) replace(items)
    }

    internal fun selectPathTable(path: Path) {
        val root = projectRoot(project) ?: return
        pathTable = storedPath(root, path)
    }

    private fun storedPath(root: Path, path: Path): String =
        if (path.startsWith(root)) root.relativize(path).toString() else path.toString()

    private fun notifyChange() {
        modifications.incModificationCount()
        project.messageBus.syncPublisher(CompilationInputsListener.TOPIC).inputsChanged()
    }
}

internal fun interface CompilationInputsListener {
    fun inputsChanged()

    companion object {
        val TOPIC = Topic.create("ParaWeave compilation inputs", CompilationInputsListener::class.java)
    }
}

internal data class ReferenceRow(
    val setting: ReferenceSetting,
    val resolvedPath: String,
    val exportName: String? = null,
    val source: SourceFile? = null,
    val issue: String? = null,
) {
    val active: Boolean get() = setting.enabled && source != null
}

internal data class PathTableStatus(val setting: String, val options: CompileOptions, val issue: String? = null)

private const val EFDF_SUFFIX = ".efdf"

internal fun canCompilePath(name: String): Boolean =
    name.length > EFDF_SUFFIX.length && name.endsWith(EFDF_SUFFIX, true) && !isReferenceOrConfigurationName(name)

internal fun isReferenceOrConfigurationName(name: String): Boolean =
    isReferenceFileName(name) || ParaWeaveEngine.isConfigurationFile(name)

internal fun isReferenceFileName(name: String): Boolean = name.endsWith(".ref.efdf", true)

internal fun unsavedCompilationFiles(): Map<Path, String> {
    val manager = FileDocumentManager.getInstance()
    return manager.unsavedDocuments.mapNotNull { document ->
        manager.getFile(document)?.let(::localPath)?.let { it to document.immutableCharSequence.toString() }
    }.toMap()
}

internal fun configuredInputPaths(root: Path, references: List<ReferenceSetting>, pathTable: String): Set<Path> =
    (references.map { it.path } + pathTable).filter { it.isNotBlank() }.mapNotNullTo(hashSetOf()) {
        runCatching { root.resolve(it).normalize() }.getOrNull()
    }

internal class CompilationFiles(private val root: Path, private val unsaved: Map<Path, String>) {
    val options = CompileOptions(virtualObjectKeys = { Hoi4Objects.keys(it.name) }, readFile = ::readText)

    fun pathTable(setting: String): PathTableStatus {
        if (setting.isBlank()) return PathTableStatus(setting, options)
        return try {
            val path = root.resolve(setting).normalize()
            if (!path.name.endsWith(".paths.efdf", true)) {
                PathTableStatus(setting, options, "Expected a '*.paths.efdf' path table")
            } else {
                val table = ParaWeaveEngine.readPathTable(source(path))
                PathTableStatus(setting, options.copy(pathAliases = table.aliases), table.diagnostics.firstOrNull()?.shown())
            }
        } catch (_: IllegalArgumentException) {
            PathTableStatus(setting, options, "Invalid path table path")
        } catch (_: IOException) {
            PathTableStatus(setting, options, "Path table is missing or unreadable")
        } catch (_: SecurityException) {
            PathTableStatus(setting, options, "Path table access denied")
        }
    }

    fun references(entries: List<ReferenceSetting>): List<ReferenceRow> = entries.map { entry ->
        val path = try {
            root.resolve(entry.path).normalize()
        } catch (_: IllegalArgumentException) {
            return@map ReferenceRow(entry, entry.path, issue = "Invalid path")
        }
        val resolvedPath = path.toString()
        try {
            if (!path.name.endsWith(".efdf", true) || ParaWeaveEngine.isConfigurationFile(path.name)) {
                ReferenceRow(entry, resolvedPath, issue = "Expected an EFDF reference file")
            } else {
                val source = SourceFile(resolvedPath, readText(path))
                val info = ParaWeaveEngine.readReference(source)
                val issue = info.diagnostics.firstOrNull()?.message
                ReferenceRow(entry, resolvedPath, info.exportName, source.takeIf { issue == null }, issue)
            }
        } catch (_: IOException) {
            ReferenceRow(entry, resolvedPath, issue = "File missing or unreadable")
        } catch (_: SecurityException) {
            ReferenceRow(entry, resolvedPath, issue = "File access denied")
        }
    }

    fun source(path: Path) = SourceFile(path.toString(), readText(path))

    fun previewModifier(path: Path): EngineResult {
        val source = source(path)
        return if (path.name.endsWith(EFDF_SUFFIX, true)) EngineResult(source.text) else liftSource(source)
    }

    fun projectFiles(): List<Path> = Files.walk(root).use { paths ->
        paths.filter { !isPreviewPath(it) && Files.isRegularFile(it) && canCompilePath(it.name) }.sorted().toList()
    }

    fun outputPath(input: Path, result: EngineResult): Path = input.resolveSibling(requireNotNull(result.outputName))

    fun publish(input: Path, result: EngineResult, protectedInputs: Set<Path>): Path {
        val path = outputPath(input, result)
        if (path == input || path in protectedInputs || path.name.endsWith(EFDF_SUFFIX, true) && Files.exists(path)) {
            throw IOException("Output would overwrite a source input: $path")
        }
        if (path in unsaved) throw IOException("Output has unsaved changes: $path")
        replaceOutput(path, requireNotNull(result.text))
        return path
    }

    private fun readText(path: Path): String = unsaved[path] ?: Files.readString(path, Charsets.UTF_8)
}

internal fun replaceOutput(path: Path, text: String) {
    val temp = Files.createTempFile(path.parent, ".paraweave-", ".tmp")
    try {
        Files.writeString(temp, text, Charsets.UTF_8)
        try {
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temp)
    }
}

internal fun Diagnostic.shown(): String {
    val warning = if (severity == DiagnosticSeverity.WARNING) "warning: " else ""
    return "$source:$line:$column: $warning$message"
}

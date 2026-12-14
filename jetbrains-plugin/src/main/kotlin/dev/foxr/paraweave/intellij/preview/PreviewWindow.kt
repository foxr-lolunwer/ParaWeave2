package dev.foxr.paraweave.intellij.preview

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import dev.foxr.paraweave.intellij.EfdfBundle
import dev.foxr.paraweave.project.EditorLexer
import dev.foxr.paraweave.project.LexKind
import dev.foxr.paraweave2.ParaWeaveEngine
import dev.foxr.paraweave2.SourceFile
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.name
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.Timer

class PreviewWindow : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = CompilationPanel(project)
        val factory = ContentFactory.getInstance()
        val preview = factory.createContent(panel.preview, "Preview", false)
        preview.setDisposer(panel)
        toolWindow.contentManager.addContent(preview)
        toolWindow.contentManager.addContent(factory.createContent(panel.references, "References", false))
        toolWindow.contentManager.addContent(factory.createContent(panel.paths, "Paths", false))
    }
}

private class CompilationPanel(private val project: Project) : Disposable {
    private val settings = project.service<ReferenceSettings>()
    private val previews = project.service<EditorPreviews>()
    private val output = CompilationOutput()
    private val previewButton = JButton("Preview")
    private val fileButton = JButton("Compile File")
    private val modButton = JButton("Compile Mod")
    private val liftButton = JButton("Lift File")
    private val openBaseButton = JButton(EfdfBundle.message("preview.openBase"))
    private val liftBaseButton = JButton(EfdfBundle.message("preview.liftBase"))
    private val refList = ReferenceList()
    private val removeButton = JButton("Remove")
    private val pathStatus = JLabel("No path table selected")
    private val clearPath = JButton("Clear")
    private var busy = false
    private var disposed = false
    private var referenceRevision = 0
    private var configuredInputsChanged = false
    private var watchedInputs = root()?.let { configuredInputPaths(it, settings.snapshot(), settings.pathTable) }.orEmpty()
    private val editorUpdate = Timer(180) {
        if (configuredInputsChanged) {
            configuredInputsChanged = false
            refreshReferences()
        }
        updateCompileButtons()
    }.apply { isRepeats = false }

    val preview = JPanel(BorderLayout()).apply {
        add(JPanel(java.awt.GridLayout(0, 1)).apply {
            add(JPanel(FlowLayout(FlowLayout.LEADING)).apply {
                add(previewButton)
                add(fileButton)
            })
            add(JPanel(FlowLayout(FlowLayout.LEADING)).apply {
                add(modButton)
                add(liftButton)
            })
            add(JPanel(FlowLayout(FlowLayout.LEADING)).apply {
                add(openBaseButton)
                add(liftBaseButton)
            })
        }, BorderLayout.NORTH)
        add(output, BorderLayout.CENTER)
    }

    val references = JPanel(BorderLayout()).apply {
        add(JPanel(FlowLayout(FlowLayout.LEADING)).apply {
            add(JButton("Add…").apply { addActionListener { addReferences() } })
            add(removeButton)
            add(JButton("Refresh").apply { addActionListener { refreshReferences() } })
        }, BorderLayout.NORTH)
        add(JBScrollPane(refList), BorderLayout.CENTER)
    }

    val paths = JPanel(BorderLayout()).apply {
        add(JPanel(BorderLayout()).apply {
            add(JPanel(FlowLayout(FlowLayout.LEADING)).apply {
                add(JButton("Select Path Table…").apply { addActionListener { selectPathTable() } })
                add(clearPath)
            }, BorderLayout.NORTH)
            add(pathStatus, BorderLayout.CENTER)
        }, BorderLayout.NORTH)
    }

    init {
        refList.addListSelectionListener { updateReferenceButtons() }
        removeButton.addActionListener {
            val removed = refList.selectedPaths()
            settings.replace(settings.snapshot().filterNot { it.path in removed })
        }
        refList.setCheckBoxListListener { index, enabled ->
            val row = refList.getItemAt(index) ?: return@setCheckBoxListListener
            if (row.source != null) settings.setReferenceEnabled(row.setting.path, enabled)
        }
        previewButton.addActionListener { compile(Mode.PREVIEW) }
        fileButton.addActionListener { compile(Mode.FILE) }
        modButton.addActionListener { compile(Mode.MOD) }
        liftButton.addActionListener { currentFile()?.let { performLift(project, it) } }
        openBaseButton.addActionListener { loadModifier(previewLift = false) }
        liftBaseButton.addActionListener { loadModifier(previewLift = true) }
        clearPath.isEnabled = settings.pathTable.isNotBlank()
        clearPath.addActionListener {
            settings.pathTable = ""
        }
        val connection = project.messageBus.connect(this)
        connection.subscribe(CompilationInputsListener.TOPIC, CompilationInputsListener {
            watchedInputs = root()?.let { configuredInputPaths(it, settings.snapshot(), settings.pathTable) }.orEmpty()
            refreshReferences()
        })
        connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: com.intellij.openapi.fileEditor.FileEditorManagerEvent) {
                updateCompileButtons()
            }
        })
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (!ApplicationManager.getApplication().isDispatchThread) return
                val changed = FileDocumentManager.getInstance().getFile(event.document) ?: return
                val configured = localPath(changed)?.let { it in watchedInputs } == true
                if (configured || changed == selected()) {
                    configuredInputsChanged = configuredInputsChanged || configured
                    editorUpdate.restart()
                }
            }
        }, this)
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val projectRoot = root() ?: return
                val paths = configuredInputPaths(projectRoot, settings.snapshot(), settings.pathTable)
                if (paths.isEmpty() || events.none { event ->
                        val changed = runCatching { Path.of(event.path).toAbsolutePath().normalize() }.getOrNull()
                        changed != null && paths.any { it.startsWith(changed) }
                    }
                ) return
                ApplicationManager.getApplication().invokeLater {
                    if (!disposed && !project.isDisposed) refreshReferences()
                }
            }
        })
        updateCompileButtons()
        updateReferenceButtons()
        refreshReferences()
    }

    override fun dispose() {
        disposed = true
        editorUpdate.stop()
    }

    private fun selectPathTable() {
        val root = root() ?: return
        val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
            .withTitle("Select an EFDF path table")
            .withFileFilter { it.name.endsWith(".paths.efdf", true) }
        val path = FileChooser.chooseFiles(descriptor, project, chooserStart(root)).singleOrNull()?.let(::localPath) ?: return
        settings.selectPathTable(path)
    }

    private fun addReferences() {
        val root = root() ?: return
        val descriptor = FileChooserDescriptor(true, false, false, false, false, true)
            .withTitle("Add EFDF reference files")
            .withFileFilter { it.name.endsWith(".efdf", true) }
        val selection = FileChooser.chooseFiles(descriptor, project, chooserStart(root))
        settings.addReferences(selection.mapNotNull(::localPath))
    }

    private fun refreshReferences() {
        val root = root() ?: return
        val revision = ++referenceRevision
        val files = CompilationFiles(root, unsaved())
        val entries = settings.snapshot()
        val table = settings.pathTable
        val app = ApplicationManager.getApplication()
        app.executeOnPooledThread {
            val checked = files.references(entries)
            val status = files.pathTable(table)
            app.invokeLater {
                if (!disposed && !project.isDisposed && revision == referenceRevision) showInputs(checked, status)
            }
        }
    }

    private fun showInputs(checked: List<ReferenceRow>, table: PathTableStatus) {
        clearPath.isEnabled = table.setting.isNotBlank()
        pathStatus.text = when {
            table.setting.isBlank() -> "No path table selected"
            table.issue != null -> table.setting + " — " + table.issue
            else -> table.setting + " — " + table.options.pathAliases.size + " aliases"
        }
        pathStatus.toolTipText = pathStatus.text
        refList.showRows(checked)
        updateReferenceButtons()
    }

    private fun updateReferenceButtons() {
        removeButton.isEnabled = !refList.isSelectionEmpty
    }

    private fun updateCompileButtons() {
        val enabled = !busy && selected() != null
        previewButton.isEnabled = enabled
        fileButton.isEnabled = enabled
        modButton.isEnabled = !busy && root() != null
        liftButton.isEnabled = !busy && currentFile()?.let(::liftablePath) != null
        val hasBase = enabled && selected()?.let(::hasModifierDirective) == true
        openBaseButton.isEnabled = hasBase
        liftBaseButton.isEnabled = hasBase
    }

    private fun hasModifierDirective(file: VirtualFile): Boolean {
        val text = FileDocumentManager.getInstance().getCachedDocument(file)?.immutableCharSequence ?: return false
        if ("&modifier_file" !in text) return false
        return EditorLexer.tokens(text).any { it.kind == LexKind.DIRECTIVE && it.text == "&modifier_file" }
    }

    private fun root(): Path? = projectRoot(project)

    private fun currentFile(): VirtualFile? = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()

    private fun selected(): VirtualFile? {
        val file = currentFile() ?: return null
        val path = localPath(file) ?: return null
        val source = if (isPreviewPath(path)) previews.sourceFor(file) else file
        return source?.takeIf { canCompilePath(it.name) }
    }

    private fun unsaved(): Map<Path, String> {
        val manager = FileDocumentManager.getInstance()
        return manager.unsavedDocuments.mapNotNull { document ->
            manager.getFile(document)?.let(::localPath)?.let { it to document.immutableCharSequence.toString() }
        }.toMap()
    }

    private enum class Mode { PREVIEW, FILE, MOD }

    private data class JobResult(
        val text: String,
        val problems: List<String>,
        val written: List<Path>,
        val references: List<ReferenceRow>,
        val pathTable: PathTableStatus,
        val preview: StagedPreview? = null,
    )

    private fun loadModifier(previewLift: Boolean) {
        if (busy) return
        val root = root() ?: return
        val source = selected() ?: return
        val path = localPath(source) ?: return
        val files = CompilationFiles(root, unsaved())
        val pathTable = settings.pathTable
        output.showResult("")
        busy = true
        updateCompileButtons()
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, EfdfBundle.message("preview.liftedBase"), true) {
            private var opened: VirtualFile? = null
            private var preview: StagedPreview? = null
            private var problems = emptyList<String>()

            override fun run(indicator: ProgressIndicator) {
                val table = files.pathTable(pathTable)
                val resolved = ParaWeaveEngine.resolveModifierInput(files.source(path), table.options.pathAliases)
                val base = resolved.path
                if (base == null) {
                    problems = listOfNotNull(table.issue) + resolved.diagnostics.map { it.previewMessage() }
                    if (problems.isEmpty()) problems = listOf(EfdfBundle.message("preview.noBase"))
                    return
                }
                indicator.checkCanceled()
                if (previewLift) {
                    val lifted = files.previewModifier(base)
                    problems = lifted.diagnostics.map { it.previewMessage() }
                    val text = lifted.text
                    if (text != null) {
                        val name = if (base.name.endsWith(".efdf", true)) base.name else "${base.name}.efdf"
                        indicator.checkCanceled()
                        preview = previews.write(PreviewKind.LIFTED, name, text)
                    }
                } else {
                    opened = if (Files.isRegularFile(base)) {
                        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(base)
                    } else null
                    if (opened == null) problems = listOf("${EfdfBundle.message("preview.missingBase")}\n$base")
                }
            }

            override fun onSuccess() {
                if (disposed) return
                val file = opened
                if (file != null && file.isValid) {
                    FileEditorManager.getInstance(project).openFile(file, true)
                } else {
                    val staged = preview
                    if (staged != null) previews.open(staged, source)
                    output.showResult(previewStatus(staged, path), problems)
                }
            }

            override fun onThrowable(error: Throwable) {
                if (!disposed) output.showResult("", listOf(error.message ?: error.javaClass.simpleName))
            }

            override fun onFinished() {
                busy = false
                if (!disposed) updateCompileButtons()
            }
        })
    }

    private fun previewStatus(preview: StagedPreview?, source: Path?): String =
        if (preview == null || source == null) "" else "${EfdfBundle.message("preview.opened")}\n$source"

    private fun compile(mode: Mode) {
        if (busy) return
        val root = root() ?: return
        val selected = selected()
        val currentPath = selected?.let(::localPath)
        if (mode != Mode.MOD && currentPath == null) return
        val files = CompilationFiles(root, unsaved())
        val entries = settings.snapshot()
        val pathTable = settings.pathTable
        val configuredInputs = configuredInputPaths(root, entries, pathTable)
        val revision = ++referenceRevision
        output.showResult("")
        busy = true
        updateCompileButtons()
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "ParaWeave compilation", true) {
            private lateinit var result: JobResult

            override fun run(indicator: ProgressIndicator) {
                val checked = files.references(entries)
                val table = files.pathTable(pathTable)
                if (table.issue != null) {
                    result = JobResult("", listOf("${table.setting}\n${table.issue}"), emptyList(), checked, table)
                    return
                }
                val refs = checked.filter { it.active }.mapNotNull { it.source }
                val problems = mutableListOf<String>()
                val written = mutableListOf<Path>()
                fun publish(path: Path, compiled: dev.foxr.paraweave2.EngineResult, inputs: Set<Path>) {
                    indicator.checkCanceled()
                    try {
                        written.add(files.publish(path, compiled, inputs))
                    } catch (error: IOException) {
                        problems += (error.message ?: path.toString())
                    }
                }

                if (mode == Mode.MOD) {
                    val inputs = files.projectFiles().mapNotNull { path ->
                        indicator.checkCanceled()
                        try {
                            val source = files.source(path)
                            if (ParaWeaveEngine.isReference(source)) null else path to source
                        } catch (error: IOException) {
                            problems += (error.message ?: path.toString())
                            null
                        }
                    }
                    val batch = ParaWeaveEngine.compileAll(inputs.map { it.second }, refs, options = table.options)
                    val protected = batch.files.flatMapTo(configuredInputs.toMutableSet()) { it.modifierInputs }
                    inputs.mapTo(protected) { it.first }
                    problems += batch.referenceDiagnostics.map { it.previewMessage() }
                    val jobs = inputs.zip(batch.files)
                    val duplicates = jobs.filter { it.second.successful }
                        .groupBy { files.outputPath(it.first.first, it.second).toString().lowercase(Locale.ROOT) }
                        .filterValues { it.size > 1 }
                    if (duplicates.isNotEmpty()) {
                        problems += duplicates.keys.map { "Multiple inputs map to the same output path: $it" }
                    }
                    for ((input, compiled) in jobs) {
                        problems += compiled.diagnostics.map { it.previewMessage() }
                        if (compiled.successful && duplicates.isEmpty()) publish(input.first, compiled, protected)
                    }
                    result = JobResult("Compiled ${written.size} / ${inputs.size} files.", problems, written, checked, table)
                    return
                }

                val path = requireNotNull(currentPath)
                val source = files.source(path)
                if (ParaWeaveEngine.isReference(source)) {
                    result = JobResult("", listOf("Reference files have no PDX output."), emptyList(), checked, table)
                    return
                }
                val compiled = ParaWeaveEngine.compile(source, refs, table.options)
                problems += compiled.diagnostics.map { it.previewMessage() }
                var preview: StagedPreview? = null
                val text = compiled.text
                if (text != null) {
                    if (mode == Mode.PREVIEW) {
                        indicator.checkCanceled()
                        preview = previews.write(PreviewKind.COMPILED, requireNotNull(compiled.outputName), text)
                    } else {
                        publish(path, compiled, configuredInputs + compiled.modifierInputs)
                    }
                }
                val heading = if (mode == Mode.PREVIEW) previewStatus(preview, path)
                    else written.firstOrNull()?.let { "Compiled $it" }.orEmpty()
                result = JobResult(heading, problems, written, checked, table, preview)
            }

            override fun onSuccess() {
                if (disposed) return
                val preview = result.preview
                if (preview != null && selected != null) previews.open(preview, selected)
                output.showResult(result.text, result.problems)
                if (revision == referenceRevision) showInputs(result.references, result.pathTable)
                if (result.written.isNotEmpty()) {
                    LocalFileSystem.getInstance().refreshIoFiles(result.written.map { it.toFile() }, true, false, null)
                }
            }

            override fun onThrowable(error: Throwable) {
                if (!disposed) output.showResult("", listOf(error.message ?: error.javaClass.simpleName))
            }

            override fun onFinished() {
                busy = false
                if (!disposed) updateCompileButtons()
            }
        })
    }

}

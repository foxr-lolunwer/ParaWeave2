package dev.foxr.paraweave.intellij.preview

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import java.nio.file.Path

class AddReferenceFilesAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = event.project?.let(::projectRoot) != null &&
            selectedReferences(event).isNotEmpty()
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val paths = selectedReferences(event)
        if (paths.isEmpty()) return
        project.service<ReferenceSettings>().addReferences(paths)
        showInputTab(project, "References")
    }

    private fun selectedReferences(event: AnActionEvent): List<Path> {
        val files = selectedFiles(event)
        if (files.any { !isReferenceFileName(it.name) }) return emptyList()
        return files.mapNotNull(::localPath)
    }
}

class SelectPathTableAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = event.project?.let(::projectRoot) != null &&
            selectedTable(event) != null
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val path = selectedTable(event) ?: return
        project.service<ReferenceSettings>().selectPathTable(path)
        showInputTab(project, "Paths")
    }

    private fun selectedTable(event: AnActionEvent): Path? =
        selectedFiles(event).singleOrNull()?.takeIf { it.name.endsWith(".paths.efdf", true) }?.let(::localPath)
}

internal fun projectRoot(project: Project): Path? = project.basePath?.let { Path.of(it).toAbsolutePath().normalize() }

internal fun localPath(file: VirtualFile): Path? =
    if (file.isValid && file.isInLocalFileSystem && !file.isDirectory) Path.of(file.path).toAbsolutePath().normalize() else null

internal fun chooserStart(root: Path): VirtualFile? = LocalFileSystem.getInstance().findFileByNioFile(root)

internal fun selectedFiles(event: AnActionEvent): List<VirtualFile> =
    event.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.takeIf { it.isNotEmpty() }?.toList()
        ?: listOfNotNull(event.getData(CommonDataKeys.VIRTUAL_FILE))

private fun showInputTab(project: Project, name: String) {
    val window = ToolWindowManager.getInstance(project).getToolWindow("ParaWeave") ?: return
    window.show {
        val tabs = window.contentManager
        tabs.contents.firstOrNull { it.displayName == name }?.let { tabs.setSelectedContent(it) }
    }
}

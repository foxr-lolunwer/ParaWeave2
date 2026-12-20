package dev.foxr.paraweave.intellij.preview

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import dev.foxr.paraweave.intellij.Hoi4Objects
import dev.foxr.paraweave2.ParaWeaveEngine
import dev.foxr.paraweave2.SourceFile
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.extension
import kotlin.io.path.name

class LiftFileAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = event.project != null && source(event)?.let(::liftablePath) != null
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val file = source(event) ?: return
        performLift(project, file)
    }

    private fun source(event: AnActionEvent) = if (event.place == ActionPlaces.EDITOR_POPUP) {
        event.getData(CommonDataKeys.VIRTUAL_FILE)
    } else {
        selectedFiles(event).singleOrNull()
    }
}

internal val liftableExtensions = listOf("txt", "gfx", "gui", "yml")

internal fun liftablePath(file: VirtualFile): Path? =
    localPath(file)?.takeIf { !isPreviewPath(it) && it.extension.lowercase() in liftableExtensions }

internal fun performLift(project: Project, file: VirtualFile) {
    val source = liftablePath(file) ?: return
    val documents = FileDocumentManager.getInstance()
    val editorText = documents.getCachedDocument(file)?.takeIf(documents::isDocumentUnsaved)?.immutableCharSequence
    ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Lifting " + file.name + " to EFDF", true) {
        private lateinit var output: Path

        override fun run(indicator: ProgressIndicator) {
            output = liftFile(source, editorText?.toString(), indicator::checkCanceled)
        }

        override fun onSuccess() {
            LocalFileSystem.getInstance().refreshIoFiles(listOf(output.toFile()), true, false, null)
            notify(project, "EFDF file created", output.toString(), NotificationType.INFORMATION)
        }

        override fun onThrowable(error: Throwable) {
            val detail = if (error is FileAlreadyExistsException) {
                "The target EFDF file already exists: " + error.file
            } else {
                error.message ?: source.toString()
            }
            notify(project, "Could not lift " + file.name, detail, NotificationType.ERROR)
        }
    })
}

internal fun liftFile(source: Path, editorText: String? = null, beforeWrite: () -> Unit = {}): Path {
    val defaultOutput = source.resolveSibling(source.name + ".efdf")
    if (!source.extension.equals("yml", true) && Files.exists(defaultOutput, LinkOption.NOFOLLOW_LINKS)) {
        throw FileAlreadyExistsException(defaultOutput.toString())
    }

    val text = editorText ?: Files.readString(source)
    val result = liftSource(SourceFile(source.toString(), text))
    val contents = result.text ?: throw IOException(result.diagnostics.joinToString("\n") { it.shown() })
    val output = result.outputName?.let(source::resolveSibling) ?: defaultOutput
    if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw FileAlreadyExistsException(output.toString())
    beforeWrite()
    val stream = Files.newOutputStream(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    try {
        stream.use { it.write(contents.toByteArray()) }
    } catch (error: IOException) {
        try {
            Files.deleteIfExists(output)
        } catch (cleanup: IOException) {
            error.addSuppressed(cleanup)
        }
        throw error
    }
    return output
}

internal fun liftSource(source: SourceFile) = ParaWeaveEngine.lift(source, virtualObjectKeys = Hoi4Objects.keys(source.name))

private fun notify(project: Project, title: String, content: String, type: NotificationType) {
    val message = StringUtil.escapeXmlEntities(content).replace("\n", "<br>")
    NotificationGroupManager.getInstance().getNotificationGroup("ParaWeave")
        .createNotification(StringUtil.escapeXmlEntities(title), message, type).notify(project)
}

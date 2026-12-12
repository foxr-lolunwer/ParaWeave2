package dev.foxr.paraweave.intellij.preview

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.WritingAccessProvider
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.name

private val previewRoot: Path get() = PathManager.getSystemDir().resolve("paraweave-previews").toAbsolutePath().normalize()

internal fun isPreviewPath(path: Path): Boolean = path.startsWith(previewRoot)

internal enum class PreviewKind(private val stem: String) {
    COMPILED("compiled-preview"), LIFTED("lifted-preview");

    fun owns(name: String): Boolean = name.startsWith("$stem.")

    fun fileName(payloadName: String): String {
        val name = payloadName.lowercase()
        val efdf = name.endsWith(".efdf")
        val extension = name.removeSuffix(".efdf").substringAfterLast('.', "").takeIf(extensionPattern::matches)
        val suffix = when {
            efdf && extension != null -> "$extension.efdf"
            efdf -> "efdf"
            else -> extension ?: "txt"
        }
        return "$stem.$suffix"
    }

    private companion object {
        val extensionPattern = Regex("[a-z0-9]{1,16}")
    }
}

internal data class StagedPreview(val kind: PreviewKind, val file: VirtualFile, val superseded: List<VirtualFile>)

@Service(Service.Level.PROJECT)
internal class EditorPreviews(private val project: Project) {
    private val directory get() = previewRoot.resolve(project.locationHash)
    private val sources = mutableMapOf<VirtualFile, VirtualFile>()

    fun sourceFor(file: VirtualFile): VirtualFile? = sources[file]?.takeIf { it.isValid }

    /** Writes on the compilation worker. The editor is opened on the EDT once the file is visible to the VFS. */
    fun write(kind: PreviewKind, payloadName: String, text: String): StagedPreview {
        val folder = Files.createDirectories(directory)
        val path = folder.resolve(kind.fileName(payloadName))
        replaceOutput(path, text)
        val fileSystem = LocalFileSystem.getInstance()
        val file = fileSystem.refreshAndFindFileByNioFile(path) ?: throw IOException("Could not open preview: $path")
        file.refresh(false, false)

        val superseded = Files.newDirectoryStream(folder) { candidate ->
            candidate != path && kind.owns(candidate.name) && Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
        }.use { previous ->
            previous.mapNotNull { oldPath ->
                val oldFile = fileSystem.findFileByNioFile(oldPath)
                Files.deleteIfExists(oldPath)
                oldFile
            }
        }
        return StagedPreview(kind, file, superseded)
    }

    fun open(preview: StagedPreview, source: VirtualFile) {
        val file = preview.file
        file.charset = Charsets.UTF_8
        val documents = FileDocumentManager.getInstance()
        documents.getCachedDocument(file)?.let { documents.reloadFromDisk(it, project) }
        documents.getDocument(file)?.setReadOnly(true)

        sources.keys.removeIf { preview.kind.owns(it.name) }
        sources[file] = source
        val editors = FileEditorManager.getInstance(project)
        preview.superseded.forEach(editors::closeFile)
        editors.openFile(file, true)
    }
}

class PreviewWritingAccess : WritingAccessProvider() {
    override fun isPotentiallyWritable(file: VirtualFile): Boolean = localPath(file)?.let(::isPreviewPath) != true

    override fun requestWriting(files: Collection<VirtualFile>): Collection<VirtualFile> =
        files.filterNot(::isPotentiallyWritable)
}

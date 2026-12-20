package dev.foxr.paraweave.intellij.projectview

import com.intellij.ide.projectView.ProjectViewSettings
import com.intellij.ide.projectView.TreeStructureProvider
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.FileNodeWithNestedFileNodes
import com.intellij.ide.projectView.impl.nodes.PsiFileNode
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import dev.foxr.paraweave.intellij.preview.canCompilePath
import dev.foxr.paraweave.intellij.preview.isReferenceOrConfigurationName
import dev.foxr.paraweave.project.readEditorFileHeader
import dev.foxr.paraweave2.ParaWeaveEngine
import dev.foxr.paraweave2.SourceFile
import java.io.IOException

class EfdfNestingProvider : TreeStructureProvider, DumbAware {
    override fun modify(
        parent: AbstractTreeNode<*>,
        children: Collection<AbstractTreeNode<*>>,
        settings: ViewSettings,
    ): Collection<AbstractTreeNode<*>> {
        if (parent is PsiFileNode || (settings as? ProjectViewSettings)?.isUseFileNestingRules != true) return children

        val files = children.filterIsInstance<PsiFileNode>().mapNotNull { node ->
            node.virtualFile?.takeIf { it.isInLocalFileSystem && !isReferenceOrConfigurationName(it.name) }
                ?.let { it to node }
        }.toMap()
        val outputs = mutableMapOf<PsiFileNode, PsiFileNode>()
        for ((file, node) in files) {
            if (!canCompilePath(file.name)) continue
            val name = expectedOutputName(file) ?: continue
            val outputFile = file.parent?.findChild(name) ?: continue
            if (outputFile == file) continue
            val outputNode = files[outputFile] ?: continue
            outputs[node] = outputNode
        }
        val shared = outputs.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        outputs.values.removeAll(shared)
        if (outputs.isEmpty()) return children

        fun nest(source: PsiFileNode): PsiFileNode {
            val output = outputs[source] ?: return source
            return EfdfSourceNode(source, nest(output))
        }

        val nested = outputs.values.toHashSet()
        return children.filterNot { it in nested }.map { node ->
            if (node is PsiFileNode) nest(node) else node
        }
    }
}

internal fun expectedOutputName(file: VirtualFile): String? = try {
    val document = FileDocumentManager.getInstance().getCachedDocument(file)
    val stamp = document?.modificationStamp ?: file.modificationStamp
    val fromEditor = document != null
    val cached = file.getUserData(outputNames)
    if (cached != null && cached.stamp == stamp && cached.fromEditor == fromEditor && cached.fileName == file.name) {
        cached.output
    } else {
        val text = document?.immutableCharSequence ?: VfsUtilCore.loadText(file)
        val header = text.subSequence(0, readEditorFileHeader(text).endOffset).toString()
        val output = if (cached?.fileName == file.name && cached.header == header) {
            cached.output
        } else {
            ParaWeaveEngine.readOutputFile(SourceFile(file.path, header)).name
        }
        file.putUserData(outputNames, CachedOutput(file.name, stamp, fromEditor, header, output))
        output
    }
} catch (_: IOException) {
    null
}

private data class CachedOutput(
    val fileName: String,
    val stamp: Long,
    val fromEditor: Boolean,
    val header: String,
    val output: String?,
)

private val outputNames = Key.create<CachedOutput>("paraweave.output.name")

private class EfdfSourceNode(source: PsiFileNode, private val output: PsiFileNode) :
    PsiFileNode(source.project, requireNotNull(source.value), source.settings), FileNodeWithNestedFileNodes {

    override fun isAlwaysShowPlus() = true

    override fun expandOnDoubleClick() = false

    override fun getNestedFileNodes(): Collection<AbstractTreeNode<*>> = listOf(output)

    override fun getChildrenImpl(): Collection<AbstractTreeNode<*>> = nestedFileNodes + super.getChildrenImpl().orEmpty()

    override fun contains(file: VirtualFile) = super.contains(file) || output.contains(file)
}

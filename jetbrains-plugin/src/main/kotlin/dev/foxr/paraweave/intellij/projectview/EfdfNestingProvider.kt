package dev.foxr.paraweave.intellij.projectview

import com.intellij.ide.projectView.ProjectViewSettings
import com.intellij.ide.projectView.TreeStructureProvider
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.FileNodeWithNestedFileNodes
import com.intellij.ide.projectView.impl.nodes.PsiFileNode
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import dev.foxr.paraweave.intellij.preview.canCompilePath
import dev.foxr.paraweave.intellij.preview.isReferenceOrConfigurationName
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
            val name = outputName(file) ?: continue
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

    private fun outputName(file: VirtualFile): String? = try {
        val text = FileDocumentManager.getInstance().getCachedDocument(file)?.immutableCharSequence?.toString()
            ?: VfsUtilCore.loadText(file)
        ParaWeaveEngine.readOutputFile(SourceFile(file.path, text)).name
    } catch (_: IOException) {
        null
    }
}

private class EfdfSourceNode(source: PsiFileNode, private val output: PsiFileNode) :
    PsiFileNode(source.project, requireNotNull(source.value), source.settings), FileNodeWithNestedFileNodes {

    override fun isAlwaysShowPlus() = true

    override fun expandOnDoubleClick() = false

    override fun getNestedFileNodes(): Collection<AbstractTreeNode<*>> = listOf(output)

    override fun getChildrenImpl(): Collection<AbstractTreeNode<*>> = nestedFileNodes + super.getChildrenImpl().orEmpty()

    override fun contains(file: VirtualFile) = super.contains(file) || output.contains(file)
}

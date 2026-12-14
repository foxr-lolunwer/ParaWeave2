package dev.foxr.paraweave.intellij.insight

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.ASTNode
import com.intellij.lang.cacheBuilder.WordOccurrence
import com.intellij.lang.cacheBuilder.WordsScanner
import com.intellij.lang.findUsages.FindUsagesProvider
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.util.IncorrectOperationException
import dev.foxr.paraweave.intellij.lang.EfdfFile
import dev.foxr.paraweave.intellij.preview.ReferenceSettings
import dev.foxr.paraweave.intellij.preview.projectRoot
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal fun symbols(file: PsiFile): MacroSymbols = CachedValuesManager.getCachedValue(file) {
    CachedValueProvider.Result.create(analyzeMacros(file.viewProvider.contents, ProgressManager::checkCanceled), file)
}

internal data class ResolvedMacro(val file: EfdfFile, val symbol: MacroSymbol) {
    fun declaration(): EfdfDeclaration? = declarationAt(file, symbol.offset)
    fun parameter(name: String): EfdfDeclaration? = symbol.parameters.firstOrNull { it.name == name }
        ?.let { declarationAt(file, it.offset) }
}

private fun declarationAt(file: PsiFile, offset: Int): EfdfDeclaration? = file.findElementAt(offset)?.parent as? EfdfDeclaration

@Service(Service.Level.PROJECT)
internal class EfdfMacroIndex(private val project: Project) {
    private val settings = project.service<ReferenceSettings>()
    private val exports = CachedValuesManager.getManager(project).createCachedValue {
        val files = settings.snapshot().filter { it.enabled }.mapNotNull { reference ->
            ProgressManager.checkCanceled()
            val path = try {
                val configured = Path.of(reference.path)
                if (configured.isAbsolute) configured.normalize() else projectRoot(project)?.resolve(configured)?.normalize()
            } catch (_: InvalidPathException) {
                null
            } ?: return@mapNotNull null
            val virtualFile = LocalFileSystem.getInstance().findFileByNioFile(path) ?: return@mapNotNull null
            PsiManager.getInstance(project).findFile(virtualFile) as? EfdfFile
        }.distinct()
        val index = files.mapNotNull { file -> symbols(file).export?.let { it to file } }.groupBy({ it.first }, { it.second })
        CachedValueProvider.Result.create(index, settings.modifications, VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS,
            *files.toTypedArray())
    }

    fun resolve(file: EfdfFile, call: MacroCall): ResolvedMacro? {
        val local = symbols(file)
        val namespace = call.namespace
        if (namespace == null) return local.local(call.name, call.token.start)?.let { ResolvedMacro(file, it) }
        if (namespace !in local.imports || local.export != null) return null
        val target = exports.value[namespace]?.singleOrNull() ?: return null
        val declarations = symbols(target)
        val definition = declarations.definitions.singleOrNull { it.name == call.name && it.scope == declarations.root } ?: return null
        return ResolvedMacro(target, definition)
    }
}

class EfdfDeclaration(node: ASTNode) : ASTWrapperPsiElement(node), PsiNameIdentifierOwner {
    override fun getName(): String = text
    override fun getNameIdentifier(): PsiElement? = firstChild
    override fun getTextOffset(): Int = textRange.startOffset
    override fun setName(name: String): PsiElement = throw IncorrectOperationException("EFDF rename is unavailable")
    override fun getUseScope(): GlobalSearchScope = GlobalSearchScope.projectScope(project)
        .uniteWith(GlobalSearchScope.fileScope(containingFile))
}

class EfdfMacroUsage(node: ASTNode) : ASTWrapperPsiElement(node) {
    override fun getReferences(): Array<PsiReference> {
        val file = containingFile as? EfdfFile ?: return PsiReference.EMPTY_ARRAY
        return symbols(file).usages[textRange.startOffset].orEmpty().map { usage ->
            val offset = textRange.startOffset
            object : PsiReferenceBase<EfdfMacroUsage>(this, TextRange(usage.range.first - offset, usage.range.last + 1 - offset)) {
                override fun resolve(): PsiElement? = when (usage) {
                    is MacroUsage.Call -> project.service<EfdfMacroIndex>().resolve(file, usage.call)?.declaration()
                    is MacroUsage.Argument -> project.service<EfdfMacroIndex>().resolve(file, usage.call)?.parameter(usage.name)
                    is MacroUsage.Parameter -> symbols(file).parameter(usage.name, usage.range.first)
                        ?.let { declarationAt(file, it.offset) }
                }
            }
        }.toTypedArray()
    }

    override fun getReference(): PsiReference? = references.singleOrNull()
}

class EfdfFindUsages : FindUsagesProvider {
    override fun getWordsScanner() = WordsScanner { text, processor ->
        val symbols = analyzeMacros(text, ProgressManager::checkCanceled)
        for (offset in symbols.declarations) {
            val end = (offset until text.length).firstOrNull { !text[it].isLetterOrDigit() && text[it] != '_' } ?: text.length
            if (!processor.process(WordOccurrence(text, offset, end, WordOccurrence.Kind.CODE))) return@WordsScanner
        }
        for (usage in symbols.usages.values.flatten()) {
            if (!processor.process(WordOccurrence(text, usage.range.first, usage.range.last + 1, WordOccurrence.Kind.CODE))) return@WordsScanner
        }
    }

    override fun canFindUsagesFor(element: PsiElement) = element is EfdfDeclaration
    override fun getHelpId(element: PsiElement): String? = null
    override fun getType(element: PsiElement) = "EFDF declaration"
    override fun getDescriptiveName(element: PsiElement) = (element as? EfdfDeclaration)?.name.orEmpty()
    override fun getNodeText(element: PsiElement, useFullName: Boolean) = getDescriptiveName(element)
}

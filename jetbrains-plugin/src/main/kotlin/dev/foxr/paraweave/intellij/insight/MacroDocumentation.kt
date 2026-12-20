package dev.foxr.paraweave.intellij.insight

import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.model.Pointer
import com.intellij.openapi.components.service
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import dev.foxr.paraweave.intellij.lang.EfdfFile

class EfdfMacroDocumentation : DocumentationTargetProvider {
    override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
        if (file !is EfdfFile) return emptyList()
        val calls = symbols(file).calls
        val call = calls.firstOrNull { offset in it.start..it.nameRange.last }
            ?: calls.firstOrNull { offset == it.nameRange.last + 1 } ?: return emptyList()
        val resolved = file.project.service<EfdfMacroIndex>().resolve(file, call) ?: return emptyList()
        val declaration = resolved.declaration() ?: return emptyList()
        return listOf(MacroDocumentationTarget(SmartPointerManager.createPointer(declaration)))
    }
}

private class MacroDocumentationTarget(private val pointer: SmartPsiElementPointer<EfdfDeclaration>) : DocumentationTarget {
    override fun createPointer(): Pointer<out DocumentationTarget> = Pointer {
        pointer.element?.let { MacroDocumentationTarget(pointer) }
    }

    override fun computePresentation(): TargetPresentation = TargetPresentation.builder(pointer.element?.name.orEmpty())
        .locationText(pointer.containingFile?.name.orEmpty()).presentation()

    override val navigatable get() = pointer.element

    override fun computeDocumentation(): DocumentationResult? = computeDocumentationHint()?.let(DocumentationResult::documentation)

    override fun computeDocumentationHint(): String? {
        val declaration = pointer.element ?: return null
        val file = declaration.containingFile
        val symbol = symbols(file).definitions.firstOrNull { it.offset == declaration.textOffset } ?: return null
        val content = file.viewProvider.contents
        val line = file.viewProvider.document?.getLineNumber(symbol.offset)?.plus(1) ?: 1
        val limit = minOf(symbol.body.last + 1, symbol.body.first + 1600)
        val lines = content.subSequence(symbol.body.first, limit).lineSequence().take(26).toList()
        val body = lines.take(25).joinToString("\n") + if (limit <= symbol.body.last || lines.size > 25) "\n…" else ""
        return DocumentationMarkup.DEFINITION_START + StringUtil.escapeXmlEntities(symbol.name + symbol.signatureParameters()) +
            DocumentationMarkup.DEFINITION_END + DocumentationMarkup.CONTENT_START +
            "<p>${StringUtil.escapeXmlEntities(file.name)}:$line</p><pre>${StringUtil.escapeXmlEntities(body)}</pre>" +
            DocumentationMarkup.CONTENT_END
    }
}

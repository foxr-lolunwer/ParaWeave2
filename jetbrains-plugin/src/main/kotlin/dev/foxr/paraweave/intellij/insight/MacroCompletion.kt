package dev.foxr.paraweave.intellij.insight

import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import dev.foxr.paraweave.intellij.lang.EfdfFile
import dev.foxr.paraweave.project.EditorLexer
import dev.foxr.paraweave.project.LexKind
import dev.foxr.paraweave2.ParaWeaveEngine

class EfdfMacroCompletion : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        val file = parameters.originalFile as? EfdfFile ?: return
        if (ParaWeaveEngine.isConfigurationFile(file.name)) return
        val text = parameters.editor.document.charsSequence
        val prefix = macroPrefix(text, parameters.offset) ?: return
        val matches = result.withPrefixMatcher(text.subSequence(prefix.nameStart, parameters.offset).toString())
        val index = file.project.service<EfdfMacroIndex>()
        if (prefix.namespace == null) {
            for (symbol in symbols(file).visibleDefinitions(prefix.marker)) matches.addElement(candidate(symbol))
            for (namespace in index.namespaces(file)) {
                matches.addElement(LookupElementBuilder.create("$namespace::", namespace).withTailText("::", false)
                    .withInsertHandler { context, _ ->
                        val tail = context.tailOffset
                        if (context.completionChar == ':') context.setAddCompletionChar(false)
                        if (!context.document.charsSequence.startsWith("::", tail)) context.document.insertString(tail, "::")
                        context.editor.caretModel.moveToOffset(tail + 2)
                        AutoPopupController.getInstance(context.project).scheduleAutoPopup(context.editor)
                    })
            }
        } else {
            for (definition in index.exportedDefinitions(file, prefix.namespace)) {
                matches.addElement(candidate(definition.symbol).withTypeText(definition.file.name))
            }
        }
    }

    private fun candidate(symbol: MacroSymbol): LookupElementBuilder {
        val item = LookupElementBuilder.create(symbol.name).withTailText(symbol.signatureParameters(), true)
        if (symbol.parameters.none { it.default == null }) return item
        return item.withInsertHandler { context, _ ->
            val tail = context.tailOffset
            val open = context.document.charsSequence.getOrNull(tail) == '('
            if (context.completionChar == '(') context.setAddCompletionChar(false)
            if (!open) context.document.insertString(tail, "()")
            context.editor.caretModel.moveToOffset(tail + 1)
        }
    }
}

class EfdfCompletionAutoPopup : TypedHandlerDelegate() {
    override fun charTyped(char: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if ((char == '@' || char == ':') && file is EfdfFile && !ParaWeaveEngine.isConfigurationFile(file.name)) {
            val text = editor.document.charsSequence
            val offset = editor.caretModel.offset
            if (macroPrefix(text, offset) != null || (char == ':' && isExistingMarkerPosition(text, offset))) {
                AutoPopupController.getInstance(project).scheduleAutoPopup(editor)
            }
        }
        return Result.CONTINUE
    }
}

internal fun MacroSymbol.signatureParameters() = parameters.joinToString(", ", "(", ")") {
    it.label.replace('\n', ' ').replace('\r', ' ')
}

internal fun identifierStart(text: CharSequence, offset: Int): Int {
    var start = offset
    while (start > 0 && (text[start - 1] in 'a'..'z' || text[start - 1] in 'A'..'Z' ||
            text[start - 1] in '0'..'9' || text[start - 1] == '_')) start--
    return start
}

private data class MacroPrefix(val marker: Int, val nameStart: Int, val namespace: String?)

private fun macroPrefix(text: CharSequence, offset: Int): MacroPrefix? {
    val nameStart = identifierStart(text, offset)
    val separator = nameStart - 2
    val qualified = separator >= 0 && text.startsWith("::", separator)
    val start = if (qualified) identifierStart(text, separator) else nameStart
    val marker = start - 1
    if (marker < 0 || text[marker] != '@' || (qualified && start == separator)) return null
    val at = EditorLexer.tokens(text, endOffset = offset, checkCanceled = ProgressManager::checkCanceled)
        .firstOrNull { it.end > marker }
    if (at?.kind != LexKind.MACRO || at.start != marker) return null
    val namespace = if (qualified) text.subSequence(start, separator).toString() else null
    return MacroPrefix(marker, nameStart, namespace)
}

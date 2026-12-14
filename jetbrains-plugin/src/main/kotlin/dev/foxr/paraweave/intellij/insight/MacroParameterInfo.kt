package dev.foxr.paraweave.intellij.insight

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.lang.parameterInfo.CreateParameterInfoContext
import com.intellij.lang.parameterInfo.ParameterInfoHandler
import com.intellij.lang.parameterInfo.ParameterInfoUIContext
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext
import com.intellij.openapi.components.service
import com.intellij.psi.PsiElement
import dev.foxr.paraweave.intellij.lang.EfdfFile

internal class EfdfMacroParameterInfo : ParameterInfoHandler<PsiElement, MacroSymbol> {
    override fun findElementForParameterInfo(context: CreateParameterInfoContext): PsiElement? {
        val file = context.file as? EfdfFile ?: return null
        val call = symbols(file).callAt(context.offset) ?: return null
        val definition = file.project.service<EfdfMacroIndex>().resolve(file, call) ?: return null
        context.itemsToShow = arrayOf(definition.symbol)
        return file.findElementAt(call.token.start)?.parent as? EfdfMacroUsage
    }

    override fun showParameterInfo(element: PsiElement, context: CreateParameterInfoContext) {
        val call = symbols(element.containingFile).callAt(context.offset) ?: return
        context.showHint(element, requireNotNull(call.open), this)
    }

    override fun findElementForUpdatingParameterInfo(context: UpdateParameterInfoContext): PsiElement? {
        val file = context.file as? EfdfFile ?: return null
        val call = symbols(file).calls.firstOrNull { it.open == context.parameterListStart && context.offset > it.open && context.offset <= it.end }
            ?: return null
        return file.findElementAt(call.token.start)?.parent as? EfdfMacroUsage
    }

    override fun updateParameterInfo(element: PsiElement, context: UpdateParameterInfoContext) {
        if (element != context.parameterOwner) {
            context.removeHint()
            return
        }
        val file = context.file as? EfdfFile ?: return
        val call = symbols(file).calls.firstOrNull { it.open == context.parameterListStart } ?: return
        val signature = context.objectsToView.firstOrNull() as? MacroSymbol ?: return
        val current = call.argumentAt(context.offset)
        val used = call.arguments.filter { it != current }.mapNotNull { it.name }.toSet()
        context.setCurrentParameter(if (current?.name != null) signature.parameters.indexOfFirst { it.name == current.name }
            else signature.parameters.indexOfFirst { it.name !in used })
    }

    override fun updateUI(signature: MacroSymbol, context: ParameterInfoUIContext) {
        val labels = signature.parameters.map { it.label.replace('\n', ' ').replace('\r', ' ') }
        val current = context.currentParameterIndex
        val start = if (current in labels.indices) signature.name.length + 1 + labels.take(current).sumOf { it.length + 2 } else 0
        val end = if (current in labels.indices) start + labels[current].length else 0
        context.setupUIComponentPresentation(labels.joinToString(", ", "${signature.name}(", ")"), start, end,
            !context.isUIComponentEnabled, false, false, context.defaultParameterColor)
    }
}

class EfdfArgumentCompletion : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        val file = parameters.originalFile as? EfdfFile ?: return
        val offset = parameters.offset
        val call = symbols(file).callAt(offset) ?: return
        val argument = call.argumentAt(offset) ?: return
        val document = parameters.editor.document.charsSequence
        val prefix = document.subSequence(argument.span.first, offset).toString().trimStart()
        if (!prefix.all { it.isLetterOrDigit() || it == '_' }) return
        val definition = file.project.service<EfdfMacroIndex>().resolve(file, call) ?: return
        val used = call.arguments.filter { it != argument }.mapNotNull { it.name }.toSet()
        val matches = result.withPrefixMatcher(prefix)
        for (parameter in definition.symbol.parameters) {
            if (parameter.name in used) continue
            matches.addElement(LookupElementBuilder.create(parameter.name)
                .withTailText(parameter.default?.let { " = $it" } ?: " (required)", true)
                .withInsertHandler { context, _ ->
                    val tail = context.tailOffset
                    val next = context.document.charsSequence.drop(tail).firstOrNull { !it.isWhitespace() }
                    if (next != '=') {
                        context.document.insertString(tail, " = ")
                        context.editor.caretModel.moveToOffset(tail + 3)
                    }
                })
        }
    }
}

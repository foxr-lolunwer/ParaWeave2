package dev.foxr.paraweave.intellij.insight

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.progress.ProgressManager
import dev.foxr.paraweave.intellij.EfdfBundle
import dev.foxr.paraweave.project.readEditorFileHeader
import dev.foxr.paraweave2.ParaWeaveEngine

class EfdfDirectiveFieldCompletion : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (ParaWeaveEngine.isConfigurationFile(parameters.originalFile.name)) return
        val document = parameters.editor.document.charsSequence
        val offset = parameters.offset
        val start = identifierStart(document, offset)
        if (start > 0 && document[start - 1] in "&@:$%") return
        val context = directiveFieldContext(document, start, offset, ProgressManager::checkCanceled) ?: return
        val matches = result.withPrefixMatcher(document.subSequence(start, offset).toString())
        for (field in fields.getValue(context.directive)) {
            if (field.name in context.existing) continue
            val description = if (field.name == "file" && readEditorFileHeader(document).hasModifier)
                "completion.get_object.default_file" else field.description
            matches.addElement(LookupElementBuilder.create(field.name)
                .withTypeText(EfdfBundle.message(description))
                .withInsertHandler { insertion, _ ->
                    val tail = insertion.tailOffset
                    val next = insertion.document.charsSequence.drop(tail).firstOrNull { !it.isWhitespace() }
                    if (insertion.completionChar == '=') insertion.setAddCompletionChar(false)
                    if (next != '=') {
                        insertion.document.insertString(tail, " = ${field.placeholder}")
                        val inside = if (field.placeholder.isEmpty()) 0 else 1
                        insertion.editor.caretModel.moveToOffset(tail + 3 + inside)
                    }
                })
        }
    }

    private data class Field(val name: String, val placeholder: String, val description: String)

    private companion object {
        val fields = mapOf(
            "&repeat" to listOf(
                Field("items", "[]", "completion.repeat.items"),
                Field("template", "{}", "completion.repeat.template"),
                Field("default", "{}", "completion.repeat.default"),
            ),
            "&get_object" to listOf(
                Field("file", "\"\"", "completion.get_object.file"),
                Field("path", "", "completion.get_object.path"),
                Field("rename", "", "completion.get_object.rename"),
                Field("with", "{}", "completion.get_object.with"),
            ),
            "&get_object_all" to listOf(
                Field("file", "\"\"", "completion.get_object.file"),
                Field("path", "", "completion.get_object_all.path"),
                Field("filter", "{}", "completion.get_object_all.filter"),
                Field("with", "{}", "completion.get_object.with"),
            ),
            "&get_object_all.filter" to listOf(
                Field("require", "[]", "completion.get_object_all.require"),
                Field("exclude", "[]", "completion.get_object_all.exclude"),
            ),
        )
    }
}

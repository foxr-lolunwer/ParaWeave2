package dev.foxr.paraweave.intellij.insight

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.ExternalAnnotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.components.service
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import dev.foxr.paraweave.intellij.Hoi4Objects
import dev.foxr.paraweave.intellij.editor.EfdfHighlighter
import dev.foxr.paraweave.intellij.lang.EfdfFile
import dev.foxr.paraweave.intellij.preview.CompilationFiles
import dev.foxr.paraweave.intellij.preview.ReferenceSetting
import dev.foxr.paraweave.intellij.preview.ReferenceSettings
import dev.foxr.paraweave.intellij.preview.localPath
import dev.foxr.paraweave.intellij.preview.projectRoot
import dev.foxr.paraweave.intellij.preview.unsavedCompilationFiles
import dev.foxr.paraweave.project.EditorLexer
import dev.foxr.paraweave.project.LexKind
import dev.foxr.paraweave.project.fileHeaderDirectives
import dev.foxr.paraweave.project.readEditorFileHeader
import dev.foxr.paraweave2.Diagnostic
import dev.foxr.paraweave2.DiagnosticSeverity
import dev.foxr.paraweave2.ParaWeaveEngine
import dev.foxr.paraweave2.SourceFile

internal class EfdfDiagnostics : ExternalAnnotator<EfdfDiagnostics.Input, List<Diagnostic>>() {
    data class Input(val source: SourceFile, val guard: GuardInputs? = null)
    data class GuardInputs(val files: CompilationFiles, val references: List<ReferenceSetting>, val pathTable: String)

    override fun collectInformation(file: PsiFile): Input? {
        if (file !is EfdfFile) return null
        val source = SourceFile(file.virtualFile?.path ?: file.name, file.text)
        if ("existing" !in source.text || !readEditorFileHeader(source.text).hasModifier || !hasExistingMarker(source.text)) {
            return Input(source)
        }
        val root = projectRoot(file.project) ?: file.virtualFile?.let(::localPath)?.parent ?: return Input(source)
        val settings = file.project.service<ReferenceSettings>()
        return Input(source, GuardInputs(CompilationFiles(root, unsavedCompilationFiles()), settings.snapshot(), settings.pathTable))
    }

    override fun doAnnotate(input: Input): List<Diagnostic> {
        val source = input.source
        if (ParaWeaveEngine.isReference(source)) return ParaWeaveEngine.validateReference(source)
        val syntax = ParaWeaveEngine.validateSyntax(source, Hoi4Objects.keys(source.name))
        val guard = input.guard ?: return syntax
        if (syntax.any { it.severity == DiagnosticSeverity.ERROR }) return syntax
        val path = guard.files.pathTable(guard.pathTable)
        if (path.issue != null) return syntax
        val references = guard.files.references(guard.references.filter { it.enabled }).mapNotNull { it.source }
        return syntax + ParaWeaveEngine.validateExistingTargets(source, references, path.options)
    }

    override fun apply(file: PsiFile, diagnostics: List<Diagnostic>, holder: AnnotationHolder) {
        if (file.textLength == 0) return
        for (diagnostic in diagnostics) {
            val start = diagnostic.offset.coerceIn(0, file.textLength - 1)
            val severity = when (diagnostic.severity) {
                DiagnosticSeverity.ERROR -> HighlightSeverity.ERROR
                DiagnosticSeverity.WARNING -> HighlightSeverity.WARNING
                DiagnosticSeverity.WEAK_WARNING -> HighlightSeverity.WEAK_WARNING
            }
            holder.newAnnotation(severity, diagnostic.message)
                .range(TextRange(start, start + 1)).create()
        }
    }
}

class EfdfHighlighting : Annotator {
    private val placeholder = Regex("(?<!\\$)(?:\\$\\$)*(\\$\\{[A-Za-z_][A-Za-z_0-9]*(?:[ \\t]*}|(?=[ \\t]*=)))")

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is EfdfFile) return
        val tokens = EditorLexer.tokens(element.viewProvider.contents, checkCanceled = ProgressManager::checkCanceled)
        val pending = mutableListOf<dev.foxr.paraweave.project.Lexeme>()
        fun markKey() {
            for (part in pending) {
                if (part.kind !in plainKeyKinds) continue
                holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                    .range(TextRange(part.start, part.end)).textAttributes(EfdfHighlighter.KEY).create()
            }
        }
        var afterColon = false
        for (token in tokens) {
            if (token.kind == LexKind.FORMAT) {
                for (match in placeholder.findAll(token.text)) {
                    val reference = requireNotNull(match.groups[1]).range
                    holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                        .range(TextRange(token.start + reference.first, token.start + reference.last + 1))
                        .textAttributes(EfdfHighlighter.PARAMETER).create()
                }
            }
            if (token.kind == LexKind.SPACE || token.kind == LexKind.COMMENT) continue
            if (afterColon && token.kind == LexKind.WORD && token.text == "existing") {
                markKey()
                pending.clear()
                holder.newSilentAnnotation(HighlightSeverity.INFORMATION).range(TextRange(token.start, token.end))
                    .textAttributes(EfdfHighlighter.keys.getValue(LexKind.DIRECTIVE)).create()
                afterColon = false
                continue
            }
            afterColon = token.kind == LexKind.OP && token.text == ":"
            if (afterColon) continue
            if (token.kind == LexKind.OP && token.text in setOf("=", "+=", ">", "<", ">=", "<=", "!=")) markKey()
            if (token.kind !in keyKinds || pending.lastOrNull()?.end != token.start) pending.clear()
            if (token.kind in keyKinds) pending += token
        }
    }

    private companion object {
        val plainKeyKinds = setOf(LexKind.WORD, LexKind.STRING, LexKind.NUMBER)
        val keyKinds = plainKeyKinds + setOf(LexKind.SUFFIX, LexKind.PARAMETER, LexKind.FORMAT)
    }
}

class EfdfCompletion : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (ParaWeaveEngine.isConfigurationFile(parameters.originalFile.name)) return
        val document = parameters.editor.document.charsSequence
        val offset = parameters.offset
        var start = offset
        while (start > 0 && (document[start - 1].isLetterOrDigit() || document[start - 1] == '_')) start--
        val prefix = document.subSequence(start, offset).toString()
        val matches = result.withPrefixMatcher(prefix)
        if (isExistingMarkerPosition(document, start)) {
            matches.addElement(existingLookup())
            return
        }
        if (start == 0 || document[start - 1] != '&') {
            if ("&position" in document.subSequence(0, start)) {
                val previous = EditorLexer.tokens(document, endOffset = start, checkCanceled = ProgressManager::checkCanceled)
                    .filter { it.kind != LexKind.SPACE && it.kind != LexKind.COMMENT }
                    .map { it.text }.windowed(2).lastOrNull()
                if (previous == listOf("&position", "=")) {
                    matches.addElement(LookupElementBuilder.create("first"))
                    matches.addElement(LookupElementBuilder.create("last"))
                }
            }
            return
        }
        val reference = parameters.originalFile.name.endsWith(".ref.efdf", true)
        val insideObject = objectDepth(document, start - 1) > 0
        val directives = if (reference) listOf("export", "define")
            else listOf("import", "define", "use", "repeat", "get_object", "get_object_all", "delete", "delete_all", "keep", "keep_all", "unique", "replace", "bare")
        for (directive in directives) matches.addElement(LookupElementBuilder.create(directive))
        if (insideObject) {
            if (reference) {
                for (directive in listOf("delete_all", "keep", "keep_all", "get_object", "get_object_all")) matches.addElement(LookupElementBuilder.create(directive))
            }
            matches.addElement(LookupElementBuilder.create("before"))
            matches.addElement(LookupElementBuilder.create("after"))
            matches.addElement(LookupElementBuilder.create("position"))
        } else if (!reference && readEditorFileHeader(document, start - 1).canAddMetadata) {
            for (directive in fileHeaderDirectives) {
                if (directive != "loc" || parameters.originalFile.name.endsWith(".yml.efdf", true)) {
                    matches.addElement(LookupElementBuilder.create(directive))
                }
            }
        }
    }

    private fun objectDepth(document: CharSequence, end: Int): Int {
        val tokens = EditorLexer.tokens(document, endOffset = end, checkCanceled = ProgressManager::checkCanceled)
            .filter { it.kind != LexKind.SPACE && it.kind != LexKind.COMMENT }.iterator()
        if (!tokens.hasNext()) return 0
        // An optional outer pair of braces wraps the file root rather than introducing a keyed object.
        var depth = 0
        tokens.next()
        for (token in tokens) {
            if (token.kind == LexKind.OPEN && token.text == "{") depth++
            if (token.kind == LexKind.CLOSE && token.text == "}") depth--
        }
        return depth
    }
}

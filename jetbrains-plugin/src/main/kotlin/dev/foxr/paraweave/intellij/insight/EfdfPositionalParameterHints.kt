package dev.foxr.paraweave.intellij.insight

import com.intellij.codeInsight.hints.declarative.HintColorKind
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.OwnBypassCollector
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiFile
import dev.foxr.paraweave.intellij.lang.EfdfFile

class EfdfPositionalParameterHints : InlayHintsProvider, OwnBypassCollector {
    override fun createCollector(file: PsiFile, editor: Editor): OwnBypassCollector = this

    override fun collectHintsForFile(file: PsiFile, sink: InlayTreeSink) {
        if (file !is EfdfFile) return
        val index = file.project.service<EfdfMacroIndex>()
        for (call in symbols(file).calls) {
            ProgressManager.checkCanceled()
            val first = call.arguments.firstOrNull() ?: continue
            if (first.name != null || first.token == null) continue
            val parameters = index.resolve(file, call)?.symbol?.parameters ?: continue
            for ((position, argument) in call.arguments.withIndex()) {
                if (argument.name != null) break
                val token = argument.token ?: break
                val formal = parameters.getOrNull(position) ?: break
                sink.addPresentation(
                    InlineInlayPosition(token.start, relatedToPrevious = false),
                    hintFormat = HintFormat.default.withColorKind(HintColorKind.Parameter),
                ) {
                    text("${formal.name}:")
                }
            }
        }
    }
}

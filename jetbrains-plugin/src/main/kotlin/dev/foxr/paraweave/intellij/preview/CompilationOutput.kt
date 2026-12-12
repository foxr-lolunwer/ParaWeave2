package dev.foxr.paraweave.intellij.preview

import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import dev.foxr.paraweave.intellij.EfdfBundle
import dev.foxr.paraweave2.Diagnostic
import dev.foxr.paraweave2.DiagnosticSeverity
import java.awt.BorderLayout
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

internal class CompilationOutput : JPanel(BorderLayout()) {
    private val diagnostics = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = EfdfBundle.message("preview.diagnostics")
    }
    private val diagnosticScroll = JBScrollPane(diagnostics).apply {
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }

    init {
        add(diagnosticScroll, BorderLayout.CENTER)
    }

    fun showResult(status: String, problems: List<String> = emptyList()) {
        diagnostics.text = (listOf(status).filter { it.isNotBlank() } + problems.distinct()).joinToString("\n\n")
        diagnostics.caretPosition = 0
    }
}

internal fun Diagnostic.previewMessage(): String {
    val label = when (severity) {
        DiagnosticSeverity.ERROR -> "preview.error"
        DiagnosticSeverity.WARNING, DiagnosticSeverity.WEAK_WARNING -> "preview.warning"
    }
    return "${EfdfBundle.message(label)} · $source:$line:$column\n$message"
}

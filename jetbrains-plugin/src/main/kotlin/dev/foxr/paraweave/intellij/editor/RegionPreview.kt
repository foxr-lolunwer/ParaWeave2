package dev.foxr.paraweave.intellij.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.*
import com.intellij.openapi.editor.event.*
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Key
import dev.foxr.paraweave.project.RegionMarkers

/** Presentation-only folds; moving any caret onto a marker line restores its source. */
class RegionPreview : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) {
        val editor = event.editor
        ApplicationManager.getApplication().invokeLater {
            if (!editor.isDisposed && FileDocumentManager.getInstance().getFile(editor.document)?.extension == "efdf") {
                val state = State(editor)
                editor.putUserData(STATE, state)
                editor.caretModel.addCaretListener(state)
                editor.document.addDocumentListener(state)
                state.rescan()
            }
        }
    }
    override fun editorReleased(event: EditorFactoryEvent) {
        event.editor.getUserData(STATE)?.let {
            event.editor.caretModel.removeCaretListener(it)
            event.editor.document.removeDocumentListener(it)
        }
    }
    private class State(val editor: Editor) : CaretListener, DocumentListener {
        var markers = emptyList<dev.foxr.paraweave.project.RegionMarker>()
        val folds = mutableListOf<FoldRegion>()
        var queued = false
        fun rescan() {
            markers = if (editor.document.textLength <= 2 * 1024 * 1024) RegionMarkers.collect(editor.document.text) else emptyList()
            render()
        }
        override fun documentChanged(event: DocumentEvent) {
            if (queued) return
            queued = true
            ApplicationManager.getApplication().invokeLater {
                queued = false
                if (!editor.isDisposed) rescan()
            }
        }
        override fun caretPositionChanged(event: CaretEvent) {
            if (!queued && event.oldPosition.line != event.newPosition.line) render()
        }
        override fun caretAdded(event: CaretEvent) { if (!queued) render() }
        override fun caretRemoved(event: CaretEvent) { if (!queued) render() }
        fun render() {
            if (editor.isDisposed) return
            val settings = FoldingSettings.get()
            val lines = editor.caretModel.allCarets.map { it.logicalPosition.line }.toSet()
            editor.foldingModel.runBatchFoldingOperation {
                folds.forEach { if (it.isValid) editor.foldingModel.removeFoldRegion(it) }
                folds.clear()
                markers.forEach { marker ->
                    if (marker.end > editor.document.textLength || editor.document.getLineNumber(marker.start) in lines) return@forEach
                    val label = marker.preview(settings.regionStart, settings.regionEnd).ifEmpty { " " }
                    editor.foldingModel.addFoldRegion(marker.start, marker.end, label)?.let {
                        it.isExpanded = false
                        folds += it
                    }
                }
            }
        }
    }
    companion object {
        private val STATE = Key.create<State>("efdf.regionPreview")
        fun refresh() {
            EditorFactory.getInstance().allEditors.forEach { it.getUserData(STATE)?.render() }
        }
    }
}

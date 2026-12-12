package dev.foxr.paraweave.intellij.editor

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.TextRange
import dev.foxr.paraweave.intellij.lang.EfdfFileType

class EfdfBackspaceHandler(original: EditorActionHandler) : EfdfLineBreakDeletion(original, backward = true)

class EfdfDeleteHandler(original: EditorActionHandler) : EfdfLineBreakDeletion(original, backward = false)

abstract class EfdfLineBreakDeletion(
    private val original: EditorActionHandler,
    private val backward: Boolean,
) : EditorActionHandler() {
    override fun isEnabled(editor: Editor, dataContext: DataContext): Boolean =
        original.isEnabled(editor, dataContext)

    override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext): Boolean =
        original.isEnabled(editor, caret, dataContext)

    override fun executeInCommand(editor: Editor, dataContext: DataContext): Boolean =
        original.executeInCommand(editor, dataContext)

    override fun getCommandGroupId(editor: Editor) = original.getCommandGroupId(editor)

    override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext) {
        val document = editor.document
        if (FileDocumentManager.getInstance().getFile(document)?.fileType != EfdfFileType) {
            original.execute(editor, caret, dataContext)
            return
        }

        val text = document.immutableCharSequence
        val joins = (caret?.let(::listOf) ?: editor.caretModel.allCarets).mapNotNull { target ->
            val deleted = lineBreakRange(target, text) ?: return@mapNotNull null
            val left = document.createRangeMarker(deleted.startOffset - 1, deleted.startOffset)
            val right = document.createRangeMarker(deleted.endOffset, deleted.endOffset + 1)
            LineJoin(target, left, right)
        }
        try {
            // Run the platform action once so it can handle all selections and column mode together.
            original.execute(editor, caret, dataContext)
            if (joins.isEmpty()) return
            runWriteAction {
                for (join in joins) {
                    if (!join.left.isValid || !join.right.isValid) continue
                    val offset = join.left.endOffset
                    if (offset != join.right.startOffset) continue
                    val moveCaret = join.caret.isValid && join.caret.offset == offset
                    document.insertString(offset, " ")
                    if (moveCaret) join.caret.moveToOffset(if (backward) offset + 1 else offset)
                }
            }
        } finally {
            joins.forEach { join ->
                join.left.dispose()
                join.right.dispose()
            }
        }
    }

    private fun lineBreakRange(caret: Caret, text: CharSequence): TextRange? {
        val range = when {
            caret.hasSelection() -> TextRange(caret.selectionStart, caret.selectionEnd)
            backward && caret.offset > 0 -> TextRange(caret.offset - 1, caret.offset)
            !backward -> TextRange(caret.offset, caret.offset + 1)
            else -> return null
        }
        if (range.endOffset > text.length) return null
        if ((range.startOffset until range.endOffset).any { !text[it].isWhitespace() }) return null

        // Smart Backspace can remove the whole gap between two lines when the caret is in the indentation.
        var start = range.startOffset
        while (start > 0 && text[start - 1].isWhitespace()) start--
        var end = range.endOffset
        while (end < text.length && text[end].isWhitespace()) end++

        if (start == 0 || end == text.length || '\n' !in text.subSequence(start, end)) return null
        return TextRange(start, end)
    }

    private data class LineJoin(val caret: Caret, val left: RangeMarker, val right: RangeMarker)
}

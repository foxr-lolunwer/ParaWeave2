package dev.foxr.paraweave.intellij.insight

import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.progress.ProgressManager
import dev.foxr.paraweave.intellij.EfdfBundle
import dev.foxr.paraweave.project.EditorLexer
import dev.foxr.paraweave.project.LexKind
import dev.foxr.paraweave.project.readEditorFileHeader

internal fun hasExistingMarker(text: CharSequence): Boolean = EditorLexer.tokens(text, checkCanceled = ProgressManager::checkCanceled)
    .filter { it.kind != LexKind.SPACE && it.kind != LexKind.COMMENT }.zipWithNext().any { (colon, marker) ->
        colon.kind == LexKind.OP && colon.text == ":" && marker.kind == LexKind.WORD && marker.text == "existing"
    }

internal fun isExistingMarkerPosition(text: CharSequence, prefixStart: Int): Boolean {
    var colon = prefixStart - 1
    while (colon >= 0 && text[colon] in " \t") colon--
    if (colon < 1 || text[colon] != ':' || text[colon - 1] == ':' || !readEditorFileHeader(text, colon).hasModifier) return false
    val tokens = EditorLexer.tokens(text, endOffset = prefixStart, checkCanceled = ProgressManager::checkCanceled)
        .filter { it.kind != LexKind.SPACE && it.kind != LexKind.COMMENT }.toList()
    if (tokens.lastOrNull()?.start != colon || tokens.last().kind != LexKind.OP) return false
    if (tokens.getOrNull(tokens.lastIndex - 1)?.kind !in keyEnds) return false
    val groups = ArrayDeque<Int>()
    for ((index, token) in tokens.withIndex()) {
        if (token.kind == LexKind.OPEN) groups.addLast(index)
        if (token.kind == LexKind.CLOSE) groups.removeLastOrNull()
    }
    val open = groups.lastOrNull() ?: return true
    if (tokens[open].text != "{") return false
    val parent = groups.elementAtOrNull(groups.size - 2)
    if (tokens.getOrNull(open - 2)?.text == "filter" && parent != null && tokens.getOrNull(parent - 2)?.text == "&get_object_all") return false
    return tokens.getOrNull(open - 1)?.text != "=" ||
        tokens.getOrNull(open - 2)?.text !in setOf("&repeat", "&get_object", "&get_object_all", "&define")
}

internal fun existingLookup(): LookupElementBuilder = LookupElementBuilder.create("existing")
    .withTypeText(EfdfBundle.message("completion.existing"))
    .withInsertHandler { insertion, _ ->
        val document = insertion.document
        var tail = insertion.tailOffset
        val before = document.charsSequence.getOrNull(insertion.startOffset - 1)
        if (before == ':') {
            document.insertString(insertion.startOffset, " ")
            tail++
        }
        val next = document.charsSequence.drop(tail).firstOrNull { !it.isWhitespace() }
        if (insertion.completionChar == '=') insertion.setAddCompletionChar(false)
        if (next !in operatorStarts) {
            document.insertString(tail, " = ")
            insertion.editor.caretModel.moveToOffset(tail + 3)
        }
    }

private val keyEnds = setOf(LexKind.WORD, LexKind.NUMBER, LexKind.STRING, LexKind.FORMAT, LexKind.SUFFIX, LexKind.PARAMETER)
private val operatorStarts = setOf('=', '+', '<', '>', '!')

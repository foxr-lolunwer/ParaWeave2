package dev.foxr.paraweave.intellij.editor

import com.intellij.lang.*
import com.intellij.psi.*
import com.intellij.psi.tree.IElementType
import com.intellij.codeInsight.editorActions.QuoteHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import dev.foxr.paraweave.intellij.lang.Types
import dev.foxr.paraweave.project.LexKind

class EfdfBraceMatcher : PairedBraceMatcher {
    override fun getPairs() = arrayOf(
        BracePair(Types.delimiters.getValue("{"), Types.delimiters.getValue("}"), true),
        BracePair(Types.delimiters.getValue("["), Types.delimiters.getValue("]"), false),
        BracePair(Types.delimiters.getValue("("), Types.delimiters.getValue(")"), false))
    override fun isPairedBracesAllowedBeforeType(lbraceType: IElementType, contextType: IElementType?) = true
    override fun getCodeConstructStart(file: PsiFile, openingBraceOffset: Int) = openingBraceOffset
}
class EfdfQuoteHandler : QuoteHandler {
    private val literals = setOf(Types[LexKind.STRING], Types[LexKind.FORMAT])
    private fun quoteStart(iterator: HighlighterIterator): Int {
        val chars = iterator.document?.charsSequence ?: return iterator.start
        val start = iterator.start
        return if (start < chars.length && chars[start] == 'f') start + 1 else start
    }
    override fun isOpeningQuote(iterator: HighlighterIterator, offset: Int): Boolean = !iterator.atEnd() &&
        iterator.tokenType == TokenType.BAD_CHARACTER && offset == quoteStart(iterator)
    override fun isClosingQuote(iterator: HighlighterIterator, offset: Int): Boolean = !iterator.atEnd() &&
        iterator.tokenType in literals && offset == iterator.end - 1 && offset > quoteStart(iterator)
    override fun hasNonClosedLiteral(editor: Editor, iterator: HighlighterIterator, offset: Int): Boolean =
        !iterator.atEnd() && iterator.tokenType == TokenType.BAD_CHARACTER
    override fun isInsideLiteral(iterator: HighlighterIterator): Boolean = !iterator.atEnd() && (iterator.tokenType in literals || iterator.tokenType == TokenType.BAD_CHARACTER)
}

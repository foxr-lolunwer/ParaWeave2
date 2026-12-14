package dev.foxr.paraweave.intellij.lang

import dev.foxr.paraweave.intellij.EfdfBundle
import com.intellij.lang.*
import com.intellij.lexer.Lexer
import com.intellij.lexer.LexerBase
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.psi.*
import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.psi.tree.*
import dev.foxr.paraweave.intellij.insight.EfdfDeclaration
import dev.foxr.paraweave.intellij.insight.EfdfMacroUsage
import dev.foxr.paraweave.intellij.insight.analyzeMacros
import dev.foxr.paraweave.project.*
import javax.swing.Icon

object EfdfLanguage : Language("EFDF")
object EfdfFileType : LanguageFileType(EfdfLanguage) {
    override fun getName() = "ParaWeave EFDF"
    override fun getDescription() = EfdfBundle.message("file.description")
    override fun getDefaultExtension() = "efdf"
    private val fileIcon: Icon by lazy { com.intellij.openapi.util.IconLoader.getIcon("/icons/efdf.svg", EfdfFileType::class.java) }
    override fun getIcon(): Icon = fileIcon
}
object Types {
    val FILE = IFileElementType(EfdfLanguage)
    val delimiters = "{}[]()".associate { it.toString() to IElementType(it.toString(), EfdfLanguage) }
    val CONTAINER = IElementType("CONTAINER", EfdfLanguage)
    val DECLARATION = IElementType("DECLARATION", EfdfLanguage)
    val MACRO_USAGE = IElementType("MACRO_USAGE", EfdfLanguage)
    val tokens = LexKind.entries.associateWith { IElementType(it.name, EfdfLanguage) }
    operator fun get(kind: LexKind) = tokens.getValue(kind)
}
class EfdfLexer : LexerBase() {
    private var buffer: CharSequence = ""
    private var end = 0
    private var tokens: Iterator<Lexeme> = emptyList<Lexeme>().iterator()
    private var current: Lexeme? = null
    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        this.buffer = buffer; end = endOffset
        tokens = EditorLexer.tokens(buffer, startOffset, endOffset) { com.intellij.openapi.progress.ProgressManager.checkCanceled() }.iterator()
        advance()
    }
    override fun getState() = 0
    override fun getTokenType() = current?.let { if (it.kind == LexKind.SPACE) TokenType.WHITE_SPACE else if (it.kind == LexKind.BAD) TokenType.BAD_CHARACTER else Types.delimiters[it.text] ?: Types[it.kind] }
    override fun getTokenStart() = current?.start ?: end
    override fun getTokenEnd() = current?.end ?: end
    override fun advance() { current = if (tokens.hasNext()) tokens.next() else null }
    override fun getBufferSequence() = buffer
    override fun getBufferEnd() = end
}
class EfdfParserDefinition : ParserDefinition {
    override fun createLexer(project: com.intellij.openapi.project.Project?): Lexer = EfdfLexer()
    override fun createParser(project: com.intellij.openapi.project.Project?) = PsiParser { root, builder ->
        val file = builder.mark()
        val symbols = analyzeMacros(builder.originalText, com.intellij.openapi.progress.ProgressManager::checkCanceled)
        fun leaf() {
            val type = when (builder.currentOffset) {
                in symbols.declarations -> Types.DECLARATION
                in symbols.usages -> Types.MACRO_USAGE
                else -> null
            }
            val marker = type?.let { builder.mark() }
            builder.advanceLexer()
            if (type != null) marker?.done(type)
        }
        fun container(depth: Int) {
            val marker = builder.mark(); val open = builder.tokenText
            val close = when (open) { "{" -> "}"; "[" -> "]"; else -> ")" }
            builder.advanceLexer()
            while (!builder.eof() && builder.tokenText != close) {
                if (builder.tokenText in setOf("}", "]", ")")) break
                if (builder.tokenText in setOf("{", "[", "(") && depth < 80) container(depth + 1) else leaf()
            }
            if (builder.tokenText == close) builder.advanceLexer() else builder.error(EfdfBundle.message("parser.unclosed", open ?: "", close))
            marker.done(Types.CONTAINER)
        }
        while (!builder.eof()) {
            if (builder.tokenText in setOf("{", "[", "(")) container(0)
            else { if (builder.tokenText in setOf("}", "]", ")")) builder.error(EfdfBundle.message("parser.closing")); leaf() }
        }
        file.done(root); builder.treeBuilt
    }
    override fun getFileNodeType() = Types.FILE
    override fun getWhitespaceTokens() = TokenSet.create(TokenType.WHITE_SPACE)
    override fun getCommentTokens() = TokenSet.create(Types[LexKind.COMMENT])
    override fun getStringLiteralElements() = TokenSet.create(Types[LexKind.STRING], Types[LexKind.FORMAT])
    override fun createElement(node: ASTNode): PsiElement = when (node.elementType) {
        Types.DECLARATION -> EfdfDeclaration(node)
        Types.MACRO_USAGE -> EfdfMacroUsage(node)
        else -> ASTWrapperPsiElement(node)
    }
    override fun createFile(viewProvider: FileViewProvider) = EfdfFile(viewProvider)
    override fun spaceExistenceTypeBetweenTokens(left: ASTNode, right: ASTNode) = ParserDefinition.SpaceRequirements.MAY
}
class EfdfFile(provider: FileViewProvider) : PsiFileBase(provider, EfdfLanguage) {
    override fun getFileType() = EfdfFileType
}

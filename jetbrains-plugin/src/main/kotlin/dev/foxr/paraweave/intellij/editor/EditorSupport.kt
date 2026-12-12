package dev.foxr.paraweave.intellij.editor

import dev.foxr.paraweave.intellij.EfdfBundle
import com.intellij.lang.*
import com.intellij.lang.folding.*
import com.intellij.openapi.editor.*
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.*
import com.intellij.openapi.options.colors.*
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.*
import com.intellij.psi.codeStyle.*
import com.intellij.formatting.*
import com.intellij.formatting.Indent
import com.intellij.psi.formatter.common.AbstractBlock
import com.intellij.psi.tree.IElementType
import dev.foxr.paraweave.intellij.lang.*
import dev.foxr.paraweave.project.*
import javax.swing.Icon

class EfdfHighlighter : SyntaxHighlighterBase() {
    override fun getHighlightingLexer() = EfdfLexer()
    override fun getTokenHighlights(type: IElementType?): Array<TextAttributesKey> {
        val kind = Types.tokens.entries.find { it.value == type }?.key
        val key = when (type) {
            TokenType.BAD_CHARACTER -> BAD
            else -> keys[kind]
        }
        return if (key == null) emptyArray() else arrayOf(key)
    }
    companion object {
        val REGION = TextAttributesKey.createTextAttributesKey("EFDF.REGION", DefaultLanguageHighlighterColors.METADATA)
        val KEY = TextAttributesKey.createTextAttributesKey("EFDF.KEY", DefaultLanguageHighlighterColors.INSTANCE_FIELD)
        val PARAMETER = TextAttributesKey.createTextAttributesKey("EFDF.PARAMETER", DefaultLanguageHighlighterColors.VALID_STRING_ESCAPE)
        val BAD = TextAttributesKey.createTextAttributesKey("EFDF.BAD", DefaultLanguageHighlighterColors.INVALID_STRING_ESCAPE)
        val keys = mapOf(
            LexKind.WORD to TextAttributesKey.createTextAttributesKey("EFDF.IDENTIFIER", DefaultLanguageHighlighterColors.IDENTIFIER),
            LexKind.DIRECTIVE to TextAttributesKey.createTextAttributesKey("EFDF.DIRECTIVE", DefaultLanguageHighlighterColors.KEYWORD),
            LexKind.MACRO to TextAttributesKey.createTextAttributesKey("EFDF.MACRO", DefaultLanguageHighlighterColors.FUNCTION_CALL),
            LexKind.SUFFIX to TextAttributesKey.createTextAttributesKey("EFDF.VIRTUAL_SUFFIX", DefaultLanguageHighlighterColors.METADATA),
            LexKind.STRING to TextAttributesKey.createTextAttributesKey("EFDF.STRING", DefaultLanguageHighlighterColors.STRING),
            LexKind.PARAMETER to PARAMETER,
            LexKind.FORMAT to TextAttributesKey.createTextAttributesKey("EFDF.FORMAT", DefaultLanguageHighlighterColors.STRING),
            LexKind.NUMBER to TextAttributesKey.createTextAttributesKey("EFDF.NUMBER", DefaultLanguageHighlighterColors.NUMBER),
            LexKind.OP to TextAttributesKey.createTextAttributesKey("EFDF.OPERATOR", DefaultLanguageHighlighterColors.OPERATION_SIGN),
            LexKind.OPEN to TextAttributesKey.createTextAttributesKey("EFDF.BRACES", DefaultLanguageHighlighterColors.BRACES),
            LexKind.CLOSE to TextAttributesKey.createTextAttributesKey("EFDF.BRACES", DefaultLanguageHighlighterColors.BRACES),
            LexKind.COMMENT to TextAttributesKey.createTextAttributesKey("EFDF.COMMENT", DefaultLanguageHighlighterColors.LINE_COMMENT))
    }
}
class EfdfHighlighterFactory : SyntaxHighlighterFactory() {
    override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?) = EfdfHighlighter()
}
class EfdfColorSettings : ColorSettingsPage {
    override fun getDisplayName() = "ParaWeave EFDF"
    override fun getIcon(): Icon = EfdfFileType.icon
    override fun getHighlighter() = EfdfHighlighter()
    override fun getDemoText() = "#region Ship\n&import = [\"fleet\"]\n<key>ship</key>%atlantic = { names = [\"Example\" \"Sample\"] x = <parameter>\${pos}</parameter> }\n#endregion"
    override fun getAdditionalHighlightingTagToDescriptorMap() = mapOf("key" to EfdfHighlighter.KEY, "parameter" to EfdfHighlighter.PARAMETER)
    override fun getAttributeDescriptors() = EfdfHighlighter.keys.map { AttributesDescriptor(EfdfBundle.message("color." + it.key.name), it.value) }.plus(listOf(
        AttributesDescriptor(EfdfBundle.message("color.REGION"), EfdfHighlighter.REGION),
        AttributesDescriptor(EfdfBundle.message("color.KEY"), EfdfHighlighter.KEY))).toTypedArray()
    override fun getColorDescriptors() = ColorDescriptor.EMPTY_ARRAY
}
class EfdfCommenter : Commenter {
    override fun getLineCommentPrefix() = "#"
    override fun getBlockCommentPrefix(): String? = null
    override fun getBlockCommentSuffix(): String? = null
    override fun getCommentedBlockCommentPrefix(): String? = null
    override fun getCommentedBlockCommentSuffix(): String? = null
}
// Distinct token types are required for reliable matching: see the token-aware matcher below.
class EfdfFolding : FoldingBuilderEx() {
    override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> =
        EditorFolding.regions(document.text, com.intellij.application.options.CodeStyle.getIndentOptions(root.containingFile).TAB_SIZE,
            FoldingSettings.get().comments, FoldingSettings.get().sections, com.intellij.openapi.progress.ProgressManager::checkCanceled).map { FoldingDescriptor(root.node, TextRange(it.start, it.end), null, it.placeholder) }.toTypedArray()
    override fun getPlaceholderText(node: ASTNode) = "..."
    override fun isCollapsedByDefault(node: ASTNode) = false
    override fun isCollapsedByDefault(descriptor: FoldingDescriptor): Boolean = FoldingSettings.get().collapseComments &&
        descriptor.placeholderText?.let { it.startsWith("#") } == true
}
class EfdfCodeStyle : LanguageCodeStyleSettingsProvider() {
    override fun getLanguage() = EfdfLanguage
    override fun getCodeSample(settingsType: SettingsType) = "ship = {\n    guns = (1 2)\n    names = [\"Example\" \"Sample\"]\n}\n"
    override fun customizeDefaults(commonSettings: CommonCodeStyleSettings, indentOptions: CommonCodeStyleSettings.IndentOptions) {
        indentOptions.INDENT_SIZE = 4; indentOptions.CONTINUATION_INDENT_SIZE = 4; indentOptions.TAB_SIZE = 4
    }
}
class EfdfFormatting : FormattingModelBuilder {
    override fun createModel(context: FormattingContext): FormattingModel = FormattingModelProvider.createFormattingModelForPsiFile(
        context.containingFile, Block(context.node, null, context.containingFile.viewProvider.document?.immutableCharSequence ?: context.containingFile.text), context.codeStyleSettings)
    private class Block(node: ASTNode, private val indent: Indent?, private val source: CharSequence) : AbstractBlock(node, Wrap.createWrap(WrapType.NONE, false), null) {
        override fun buildChildren(): List<com.intellij.formatting.Block> = generateSequence(myNode.firstChildNode) { it.treeNext }
            .filter { it.elementType != TokenType.WHITE_SPACE && it.textLength > 0 }
            .map { child -> Block(child, if (myNode.elementType == Types.CONTAINER && child.elementType !in Types.delimiters.values) Indent.getNormalIndent() else Indent.getNoneIndent(), source) }.toList()
        override fun getIndent() = indent
        override fun getChildAttributes(newChildIndex: Int) = ChildAttributes(if (myNode.elementType == Types.CONTAINER) Indent.getNormalIndent() else Indent.getNoneIndent(), null)
        override fun getSpacing(child1: com.intellij.formatting.Block?, child2: com.intellij.formatting.Block): Spacing? {
            // Preserve line breaks and comment indentation: only normalize safe intra-line token gaps.
            val a = child1 as? Block ?: return null; val b = child2 as Block
            val at = if (a.node.textLength <= 2) a.node.text else ""
            val bt = if (b.node.textLength <= 2) b.node.text else ""
            if (a.node.elementType == Types[LexKind.COMMENT] || b.node.elementType == Types[LexKind.COMMENT]) return null
            val gap = source.subSequence(a.textRange.endOffset, b.textRange.startOffset)
            if ('\n' in gap || '\r' in gap) return null
            if (gap.isEmpty()) return null // Adjacent dynamic-key fragments must remain adjacent.
            val tight = at in setOf("::") || bt in setOf("::", ",")
            return Spacing.createSpacing(if (tight) 0 else 1, if (tight) 0 else 1, 0, true, 2)
        }
        override fun isLeaf() = myNode.firstChildNode == null
    }
}

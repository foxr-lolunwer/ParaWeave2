package dev.foxr.paraweave.intellij.preview

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.util.IncorrectOperationException
import com.intellij.util.ui.FormBuilder
import dev.foxr.paraweave.intellij.lang.EfdfFileType
import dev.foxr.paraweave2.ParaWeaveEngine
import dev.foxr.paraweave2.SourceFile
import javax.swing.JComponent
import javax.swing.event.DocumentEvent

class NewEfdfFileAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = event.project != null && targetDirectory(event) != null
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val directory = targetDirectory(event) ?: return
        val dialog = NewEfdfFileDialog(project)
        if (!dialog.showAndGet()) return
        val name = dialog.fileName() ?: return
        val template = dialog.referenceTemplate(name)

        try {
            val file = createEfdfFile(project, directory, name, template).virtualFile
            val editors = FileEditorManager.getInstance(project)
            if (template == null) {
                editors.openFile(file, true)
            } else {
                editors.openTextEditor(OpenFileDescriptor(project, file, template.caretOffset), true)
            }
        } catch (error: IncorrectOperationException) {
            Messages.showErrorDialog(project, error.message ?: "Unable to create " + name, "Could Not Create EFDF File")
        }
    }

    private fun targetDirectory(event: AnActionEvent): VirtualFile? {
        val file = selectedFiles(event).singleOrNull() ?: return null
        return (if (file.isDirectory) file else file.parent)
            ?.takeIf { it.isValid && it.isInLocalFileSystem && it.isDirectory }
    }
}

internal fun createEfdfFile(
    project: Project,
    directory: VirtualFile,
    name: String,
    template: NewReferenceTemplate? = null,
): PsiFile {
    val target = PsiManager.getInstance(project).findDirectory(directory)
        ?: throw IncorrectOperationException("The target directory is no longer available")
    val created = WriteCommandAction.writeCommandAction(project).withName("Create EFDF File")
        .compute<PsiFile, IncorrectOperationException> {
            if (template == null) {
                target.createFile(name)
            } else {
                target.checkCreateFile(name)
                val file = PsiFileFactory.getInstance(project).createFileFromText(name, EfdfFileType, template.text)
                target.add(file) as PsiFile
            }
        }
    if (template?.addToReferences == true) {
        localPath(created.virtualFile)?.let { project.service<ReferenceSettings>().addReferences(listOf(it)) }
    }
    return created
}

private const val EFDF_SUFFIX = ".efdf"

private val suffixPresets = listOf(EFDF_SUFFIX) +
    (liftableExtensions + listOf("yml", "ref", "paths", "mod")).map { "." + it + EFDF_SUFFIX }

internal fun efdfFileName(input: String, suffix: String = EFDF_SUFFIX): String? {
    val base = input.trim()
    if (base.isEmpty() || base.endsWith('.') || base.any { it.isISOControl() || it in "/\\:*?\"<>|" }) return null
    if (base.endsWith(suffix, ignoreCase = true)) return base
    val stem = if (base.endsWith(EFDF_SUFFIX, ignoreCase = true)) base.dropLast(EFDF_SUFFIX.length) else base
    val presetExtension = suffix.removeSuffix(EFDF_SUFFIX)
    return stem + if (stem.endsWith(presetExtension, ignoreCase = true)) EFDF_SUFFIX else suffix
}

internal data class NewReferenceTemplate(val text: String, val caretOffset: Int, val addToReferences: Boolean)

internal fun newReferenceTemplate(exportInput: String, addToList: Boolean): NewReferenceTemplate {
    val exportName = exportInput.trim().takeIf { addToList && it.isNotEmpty() }
    val exportStart = "&export: \""
    val defineStart = exportStart + exportName.orEmpty() + "\"\n\n&define = {\n    "
    val caretOffset = if (exportName == null) exportStart.length else defineStart.length
    return NewReferenceTemplate(defineStart + "\n}\n", caretOffset, exportName != null)
}

private class NewEfdfFileDialog(project: Project) : DialogWrapper(project) {
    private val nameField = JBTextField(30)
    private val suffixField = ComboBox(suffixPresets.toTypedArray())
    private val addReferenceBox = JBCheckBox("Add to References", true)
    private val exportField = JBTextField(30)
    private val referenceOptions = FormBuilder.createFormBuilder()
        .addComponentToRightColumn(addReferenceBox)
        .addLabeledComponent("Export name", exportField)
        .panel

    init {
        title = "New EFDF File"
        suffixField.addActionListener { updateReferenceOptions() }
        addReferenceBox.addActionListener { updateReferenceOptions() }
        nameField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(event: DocumentEvent) = updateReferenceOptions()
        })
        updateReferenceOptions()
        init()
    }

    override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
        .addLabeledComponent("File name", nameField)
        .addLabeledComponent("Suffix", suffixField)
        .addComponent(referenceOptions)
        .panel

    override fun getPreferredFocusedComponent(): JComponent = nameField

    override fun doValidate(): ValidationInfo? {
        val name = fileName() ?: return ValidationInfo("Enter a valid file name", nameField)
        val template = referenceTemplate(name) ?: return null
        if (!template.addToReferences) return null
        val reference = ParaWeaveEngine.readReference(SourceFile(name, template.text))
        if (reference.exportName != exportField.text.trim() || reference.diagnostics.isNotEmpty()) {
            return ValidationInfo("Use letters, digits, and underscores, starting with a letter or underscore", exportField)
        }
        return null
    }

    fun fileName(): String? = efdfFileName(nameField.text, selectedSuffix())

    fun referenceTemplate(name: String): NewReferenceTemplate? =
        if (isReferenceFileName(name)) newReferenceTemplate(exportField.text, addReferenceBox.isSelected) else null

    private fun selectedSuffix(): String = suffixField.selectedItem as? String ?: EFDF_SUFFIX

    private fun updateReferenceOptions() {
        val visible = isReferenceFileName(selectedSuffix()) || fileName()?.let(::isReferenceFileName) == true
        val changed = referenceOptions.isVisible != visible
        referenceOptions.isVisible = visible
        exportField.isEnabled = addReferenceBox.isSelected
        if (changed && nameField.isShowing) pack()
    }
}

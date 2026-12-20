package dev.foxr.paraweave.intellij.projectview

import com.intellij.ide.FileIconProvider
import com.intellij.ide.IconProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import dev.foxr.paraweave.intellij.lang.EfdfFile
import dev.foxr.paraweave.intellij.lang.EfdfFileType
import java.util.Locale
import javax.swing.Icon

class EfdfFileIconProvider : FileIconProvider, DumbAware {
    override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? =
        if (file.isDirectory || file.fileType != EfdfFileType) null else efdfIcon(file)
}

class EfdfPsiFileIconProvider : IconProvider(), DumbAware {
    override fun getIcon(element: PsiElement, flags: Int): Icon? = (element as? EfdfFile)?.virtualFile?.let(::efdfIcon)
}

internal enum class EfdfIconKind(val resource: String) {
    GUI("gui"), GFX("gfx"), TXT("txt"), YML("yml"), REF("ref"), MOD("mod"), PATHS("paths"), GENERIC("efdf");

    val icon: Icon by lazy {
        val path = if (this == GENERIC) "/icons/efdf.svg" else "/icons/efdf-$resource.svg"
        IconLoader.getIcon(path, EfdfFileIconProvider::class.java)
    }
}

internal fun efdfIconKind(file: VirtualFile): EfdfIconKind {
    val name = file.name.lowercase(Locale.ROOT)
    return when {
        name.endsWith(".ref.efdf") -> EfdfIconKind.REF
        name.endsWith(".mod.efdf") -> EfdfIconKind.MOD
        name.endsWith(".paths.efdf") -> EfdfIconKind.PATHS
        else -> {
            val output = expectedOutputName(file) ?: name.removeSuffix(".efdf")
            when (output.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                "gui" -> EfdfIconKind.GUI
                "gfx" -> EfdfIconKind.GFX
                "txt" -> EfdfIconKind.TXT
                "yml" -> EfdfIconKind.YML
                else -> EfdfIconKind.GENERIC
            }
        }
    }
}

private fun efdfIcon(file: VirtualFile): Icon = efdfIconKind(file).icon

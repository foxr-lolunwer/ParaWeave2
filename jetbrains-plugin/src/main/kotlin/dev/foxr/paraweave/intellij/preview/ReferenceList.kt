package dev.foxr.paraweave.intellij.preview

import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.CheckBoxList
import java.awt.event.MouseEvent

internal class ReferenceList : CheckBoxList<ReferenceRow>() {
    init {
        toolTipText = ""
    }

    fun selectedPaths(): Set<String> = selectedIndices.asSequence().mapNotNull { getItemAt(it)?.setting?.path }.toSet()

    fun showRows(rows: List<ReferenceRow>) {
        val selected = selectedPaths()
        clear()
        for (row in rows) {
            addItem(row, row.exportName ?: "—", row.active)
        }
        selectedIndices = rows.indices.filter { rows[it].setting.path in selected }.toIntArray()
    }

    override fun isEnabled(index: Int): Boolean =
        index in 0 until model.size && getItemAt(index)?.source != null

    override fun getToolTipText(event: MouseEvent): String? {
        val index = locationToIndex(event.point)
        if (index < 0 || getCellBounds(index, index)?.contains(event.point) != true) return null
        val row = getItemAt(index) ?: return null
        val issue = row.issue ?: return row.resolvedPath
        return "<html>" + StringUtil.escapeXmlEntities(row.resolvedPath) + "<br>" +
            StringUtil.escapeXmlEntities(issue) + "</html>"
    }
}

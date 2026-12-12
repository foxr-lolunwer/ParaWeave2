package dev.foxr.paraweave.intellij.editor

import dev.foxr.paraweave.intellij.EfdfBundle
import com.intellij.openapi.components.*
import com.intellij.openapi.options.Configurable
import javax.swing.*
import java.awt.GridLayout

@Service(Service.Level.APP)
@State(name = "ParaWeaveFolding", storages = [Storage("paraweave.xml")])
class FoldingSettings : PersistentStateComponent<FoldingSettings.Data> {
    class Data { var regionStart = "{text}-->"; var regionEnd = "<--{text}"; var comments = true; var sections = true; var collapseComments = false }
    private var data = Data()
    override fun getState() = data
    override fun loadState(state: Data) { data = state }
    companion object { fun get() = service<FoldingSettings>().state }
}
class FoldingConfigurable : Configurable {
    private val start = JTextField()
    private val end = JTextField()
    private val comments = JCheckBox(EfdfBundle.message("fold.comments"))
    private val sections = JCheckBox(EfdfBundle.message("fold.sections"))
    private val collapse = JCheckBox(EfdfBundle.message("fold.collapse"))
    override fun getDisplayName() = EfdfBundle.message("fold.title")
    override fun createComponent(): JComponent = JPanel(GridLayout(0, 1)).apply { add(comments); add(sections); add(collapse); add(JLabel(EfdfBundle.message("fold.regionStart"))); add(start); add(JLabel(EfdfBundle.message("fold.regionEnd"))); add(end); reset() }
    override fun isModified() = FoldingSettings.get().let { it.regionStart != start.text || it.regionEnd != end.text || it.comments != comments.isSelected || it.sections != sections.isSelected || it.collapseComments != collapse.isSelected }
    override fun reset() { FoldingSettings.get().let { start.text = it.regionStart; end.text = it.regionEnd; comments.isSelected = it.comments; sections.isSelected = it.sections; collapse.isSelected = it.collapseComments } }
    override fun apply() { FoldingSettings.get().let { it.regionStart = start.text; it.regionEnd = end.text; it.comments = comments.isSelected; it.sections = sections.isSelected; it.collapseComments = collapse.isSelected }; RegionPreview.refresh() }
}

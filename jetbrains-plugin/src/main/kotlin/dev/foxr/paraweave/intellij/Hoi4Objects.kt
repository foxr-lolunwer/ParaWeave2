package dev.foxr.paraweave.intellij

/** Repeatable declarations in HOI4's interface, sprite, font and graphical object files. */
internal object Hoi4Objects {
    private val gui = setOf(
        "containerWindowType", "windowType", "eu3dialogtype", "iconType", "buttonType", "guiButtonType",
        "instantTextBoxType", "textBoxType", "editBoxType", "checkboxType", "gridBoxType", "smoothListboxType",
        "listboxType", "overlappingElementsBoxType", "dropdownBoxType", "scrollbarType", "shieldType", "positionType",
    )
    private val gfx = setOf(
        "spriteType", "textSpriteType", "frameAnimatedSpriteType", "progressbarType", "circularProgressbarType",
        "corneredTileSpriteType", "maskedShieldType", "pieChartType", "lineChartType", "pdxmesh", "pdxparticle",
        "arrowType", "animatedmaptext", "bitmapfont", "bitmapfont_override",
    )

    fun keys(fileName: String): Set<String> = when (fileName.lowercase().removeSuffix(".efdf").substringAfterLast('.')) {
        "gui" -> gui
        "gfx" -> gfx
        else -> emptySet()
    }
}

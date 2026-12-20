package dev.foxr.paraweave2

import java.nio.file.Files
import java.nio.file.Path

/** A snapshot of one source file. The name is used in diagnostics. */
data class SourceFile(val name: String, val text: String)

enum class DiagnosticSeverity { ERROR, WARNING, WEAK_WARNING }

data class Diagnostic @JvmOverloads constructor(
    val source: String,
    val offset: Int,
    val line: Int,
    val column: Int,
    val message: String,
    val severity: DiagnosticSeverity = DiagnosticSeverity.ERROR,
)

data class EngineResult @JvmOverloads constructor(
    val text: String?,
    val diagnostics: List<Diagnostic> = emptyList(),
    val modifierInputs: Set<Path> = emptySet(),
    val outputName: String? = null,
) {
    val successful: Boolean get() = text != null
}

data class CompileOptions(
    val forceVirtualKeys: Set<String> = emptySet(),
    val pathAliases: Map<String, Path> = emptyMap(),
    val virtualObjectKeys: (Path) -> Set<String> = { emptySet() },
    val readFile: (Path) -> String = { Files.readString(it, Charsets.UTF_8) },
) {
    constructor(forceVirtualKeys: Set<String>, pathAliases: Map<String, Path>, readFile: (Path) -> String) :
        this(forceVirtualKeys, pathAliases, { emptySet() }, readFile)
}

data class ModifierInputResult(val path: Path?, val diagnostics: List<Diagnostic> = emptyList())
data class OutputFileResult(val name: String?, val diagnostics: List<Diagnostic> = emptyList())

data class PathTableResult(val aliases: Map<String, Path>, val diagnostics: List<Diagnostic> = emptyList())

data class ReferenceResult(val exportName: String?, val diagnostics: List<Diagnostic> = emptyList())

data class BatchResult(
    val files: List<EngineResult>,
    val referenceDiagnostics: List<Diagnostic>,
)

internal data class Location(val source: SourceFile, val offset: Int) {
    fun diagnostic(message: String, severity: DiagnosticSeverity = DiagnosticSeverity.ERROR): Diagnostic {
        var line = 1
        var lineStart = 0
        for (index in 0 until offset) {
            if (source.text[index] == '\n') {
                line++
                lineStart = index + 1
            }
        }
        return Diagnostic(source.name, offset, line, offset - lineStart + 1, message, severity)
    }

    fun fail(message: String): Nothing = throw EngineFailure(diagnostic(message))
}

internal class EngineFailure(val diagnostic: Diagnostic, val existingTarget: Boolean = false) : RuntimeException(diagnostic.message)

internal val identifier = Regex("[A-Za-z_][A-Za-z_0-9]*")
internal val bareSuffix = Regex("(?:[A-Za-z_][A-Za-z_0-9]*|[0-9]+)")

internal sealed interface Name {
    val at: Location

    data class Literal(val text: String, val quoted: Boolean, override val at: Location) : Name
    data class Formatted(val parts: List<FormatPart>, val quoted: Boolean, override val at: Location) : Name
}

internal sealed interface FormatPart {
    data class Text(val text: String) : FormatPart
    data class Parameter(val name: String, val defaultValue: Expr?, val at: Location) : FormatPart
}

internal data class Key(val name: Name, val suffix: Name? = null)
internal data class KeyId(val name: String, val suffix: String? = null) {
    override fun toString(): String = if (suffix == null) name else "$name%$suffix"
}

internal enum class ArrayKind { BRACES, BRACKETS }

internal enum class PlacementKind(val directive: String) {
    BEFORE("&before"), AFTER("&after"), FIRST("&position"), LAST("&position"),
}

internal const val singlePlacement = "A keyed object can have only one placement directive"

internal data class FormalParameter(val defaultValue: Expr?)
internal data class Definition(val parameters: Map<String, FormalParameter>, val body: Expr, val at: Location)
internal data class MacroArgument(val name: String?, val value: Expr, val at: Location)

internal sealed interface Expr {
    val at: Location

    data class Atom(val name: Name) : Expr {
        override val at: Location get() = name.at
    }

    data class Block(val entries: List<Entry>, override val at: Location) : Expr
    data class Array(val kind: ArrayKind, val items: List<Expr>, override val at: Location) : Expr
    data class Parameter(val reference: FormatPart.Parameter) : Expr {
        override val at: Location get() = reference.at
    }
    data class Macro(
        val reference: String?,
        val name: String,
        val arguments: List<MacroArgument>,
        override val at: Location,
    ) : Expr

    data class Delete(override val at: Location) : Expr
    data class Bare(override val at: Location) : Expr
}

internal sealed interface Entry {
    val at: Location

    data class Field(val key: Key, val operator: String, val value: Expr, val existing: Boolean = false) : Entry {
        override val at: Location get() = key.name.at
    }

    data class Item(val value: Expr) : Entry {
        override val at: Location get() = value.at
    }

    data class Define(val definitions: Map<String, Definition>, override val at: Location) : Entry
    data class Use(val value: Expr, override val at: Location) : Entry
    data class Bare(val value: Expr, override val at: Location) : Entry
    data class Repeat(
        val items: Expr,
        val defaults: Expr?,
        val template: Expr,
        override val at: Location,
    ) : Entry

    data class Replace(override val at: Location) : Entry
    data class Delete(val keys: List<Key>, override val at: Location) : Entry
    data class DeleteAll(val names: List<Name>, override val at: Location) : Entry
    data class Keep(val keys: List<Key>, override val at: Location) : Entry
    data class KeepAll(val names: List<Name>, override val at: Location) : Entry
    data class Unique(val keys: List<Key>, override val at: Location) : Entry
    data class Place(val kind: PlacementKind, val anchor: Key?, override val at: Location) : Entry
    data class Import(val ids: List<ImportId>, override val at: Location) : Entry
    data class Export(val id: String, override val at: Location) : Entry
    data class ModifierFile(val path: String, override val at: Location) : Entry
    data class Localization(val code: String, override val at: Location) : Entry
    data class OutputName(val stem: String, override val at: Location) : Entry
    data class GetObject(
        val file: Expr?,
        val path: List<Key>,
        val rename: Key?,
        val overlay: Expr.Block?,
        val all: Boolean,
        val filter: ObjectFilter?,
        override val at: Location,
    ) : Entry {
        val directive get() = if (all) "&get_object_all" else "&get_object"
    }
}

internal data class ObjectFilter(val require: List<Key>, val exclude: List<Key>)

internal data class ImportId(val id: String, val at: Location)


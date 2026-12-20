package dev.foxr.paraweave2

import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EngineTest {
    private fun source(text: String, name: String = "fixture.efdf") = SourceFile(name, text.trimIndent())

    private fun text(result: EngineResult): String {
        assertTrue(result.successful, result.diagnostics.toString())
        return result.text!!
    }

    @Test
    fun repeatTemplateWarningChecksParameterReferencesInCompleteTopLevelKeys() {
        val input = source("""
            normal = { nested = {} }
            &repeat = {
                items = [{ id = a field = naval } { id = b field = air }]
                template = [
                    { folder_tabs = { button%${'$'}{id} = { position = {} } } }
                    { panel%${'$'}{index} = { position = {} &repeat = { items = [] template = { nested_repeat = {} } } } }
                    { &use = { expanded = {} } scalar = yes values += [1] fixed%name = {} }
                    { effect_flte_award_${'$'}{field}_tech_points = {} }
                    { f"formatted_${'$'}{id}" = {} dynamic%f'${'$'}{id}' = {} }
                    { "literal_${'$'}{id}" = {} f"escaped_${'$'}${'$'}{id}" = {} static_suffix%"${'$'}{id}" = {} }
                ]
            }
        """)
        val issues = ParaWeaveEngine.validateSyntax(input)
        assertEquals(
            listOf(
                "folder_tabs", "nested_repeat", "expanded", "fixed%name",
                "\"literal_${'$'}{id}\"", "f\"escaped_${'$'}${'$'}{id}\"", "static_suffix%\"${'$'}{id}\"",
            ),
            issues.map { input.text.substring(it.offset).substringBefore(' ') },
        )
        assertTrue(issues.all { it.severity == DiagnosticSeverity.WEAK_WARNING && "完整键应引用变量" in it.message })
        val output = text(ParaWeaveEngine.compile(input))
        assertTrue("effect_flte_award_naval_tech_points =" in output && "effect_flte_award_air_tech_points =" in output)

        val same = source("""
            &repeat = { items = [] template = { containerWindowType = {} } }
        """)
        assertEquals(1, ParaWeaveEngine.validateSyntax(same, setOf("containerWindowType")).size)
    }

    @Test
    fun repeatTemplateWarningsDoNotInvalidateReferenceFiles() {
        val reference = source("""
            &export = "layouts"
            &define = { build = { &repeat = { items = [{ id = a }] template = { layout = {} } } } }
        """, "layouts.ref.efdf")
        val issue = ParaWeaveEngine.validateReference(reference).single()
        assertEquals(DiagnosticSeverity.WEAK_WARNING, issue.severity)
        assertTrue(reference.text.substring(issue.offset).startsWith("layout ="))
        assertTrue(ParaWeaveEngine.readReference(reference).diagnostics.isEmpty())
        val body = source("&import = [\"layouts\"] &use = @layouts::build")
        assertTrue(ParaWeaveEngine.compile(body, listOf(reference)).successful)
    }

    @Test
    fun modifierFileReusesOneNativeLiftAcrossAParallelBatch() {
        val root = Path.of("test-modifier").toAbsolutePath()
        val original = root.resolve("original.gui")
        val loads = AtomicInteger()
        val options = CompileOptions(setOf("buttonType")) { path ->
            assertEquals(original, path)
            loads.incrementAndGet()
            "gui = { buttonType = { name = close position = { x = 1 y = 20 } } }"
        }
        val overlays = listOf(10, 15).map { x ->
            SourceFile(root.resolve("local/$x.gui.efdf").toString(), """
                &modifier_file = "../original.gui"
                gui = { buttonType%close = { position = { x = $x } } }
            """.trimIndent())
        }
        val result = ParaWeaveEngine.compileAll(overlays, parallelism = 2, options = options)
        assertEquals(1, loads.get())
        assertTrue("x = 10" in text(result.files[0]))
        assertTrue("x = 15" in text(result.files[1]))
        assertTrue(result.files.all { "y = 20" in text(it) && it.modifierInputs == setOf(original) })
    }

    @Test
    fun existingObjectsUseCompleteKeysAndRetainNormalMergeBehavior() {
        val options = CompileOptions(virtualObjectKeys = { setOf("window", "button") }, readFile = {
            "gui = { window = { name = main button = { name = close position = { x = 1 y = 2 } } } }"
        })
        val overlay = source("""
            &modifier_file = "base.gui"
            &define = { patch(id) = { button%${'$'}{id}: existing = { position = { x = 9 } } } }
            gui = { window%main: existing = { &use = @patch(close) button%help = { name = help } } }
        """, "patch.gui.efdf")
        val output = text(ParaWeaveEngine.compile(overlay, options = options))
        assertTrue("x = 9" in output && "y = 2" in output && "name = help" in output)
        assertEquals(2, Regex("button =").findAll(output).count())
        assertFalse("existing" in output)

        val replacement = source("""
            &modifier_file = "base.gui"
            gui = { window%main: existing = { &replace = true name = main width = 40 } }
        """, "patch.gui.efdf")
        val replaced = text(ParaWeaveEngine.compile(replacement, options = options))
        assertTrue("width = 40" in replaced)
        assertFalse("button =" in replaced)
    }

    @Test
    fun existingTargetErrorsReportTheCompletePathAndUseTheOriginalBase() {
        val options = CompileOptions(virtualObjectKeys = { setOf("window", "button") }, readFile = {
            """gui = {
                window = { name = main button = { name = same } button = { name = same } scalar = yes list = [1] empty = {} }
                window = { name = other button = { name = close } }
            }"""
        })
        val samples = listOf(
            Triple("button%close: existing = {}", "button%close", "was not found"),
            Triple("button%same: existing = {}", "button%same", "is ambiguous"),
            Triple("scalar = { child: existing = yes }", "scalar::child", "is not an object"),
            Triple("list = { child: existing = yes }", "list::child", "is not an object"),
            Triple("new = {} new: existing = {}", "new", "was not found"),
            Triple("&replace = true empty: existing = {}", "empty", "after '&replace = true'"),
            Triple("empty = &delete empty: existing = {}", "empty", "after '= &delete'"),
            Triple("new_parent = { child: existing = &delete }", "new_parent::child", "was not found"),
            Triple("new_array: existing += [2]", "new_array", "was not found"),
        )
        for ((body, key, reason) in samples) {
            val overlay = source("""
                &modifier_file = "base.gui"
                gui = { window%main = { $body } }
            """, "patch.gui.efdf")
            val failure = ParaWeaveEngine.compile(overlay, options = options)
            assertFalse(failure.successful)
            val issue = failure.diagnostics.single()
            assertTrue("gui::window%main::$key" in issue.message && reason in issue.message, issue.message)
            assertEquals(listOf(issue), ParaWeaveEngine.validateExistingTargets(overlay, emptyList(), options))
        }
        val unqualified = source("&modifier_file = \"base.gui\" gui = { window%other = { button: existing = {} } }", "patch.gui.efdf")
        assertTrue("gui::window%other::button was not found" in ParaWeaveEngine.compile(unqualified, options = options)
            .diagnostics.single().message)
    }

    @Test
    fun existingErrorsIdentifyReplacementAndDeletionOfAncestorsAndTemplateMembers() {
        val base = "panel = { child = { width = 1 } }"
        val options = CompileOptions(readFile = { base })
        val cases = listOf(
            "panel = { &replace = true child = { width: existing = 2 } }" to "&replace = true",
            "panel = { &replace = true } panel = { child = { width: existing = 2 } }" to "&replace = true",
            "panel = &delete panel = { child = { width: existing = 2 } }" to "= &delete",
            "panel = &delete panel = {} panel = { child = { width: existing = 2 } }" to "= &delete",
            "panel = { &use = { child = &delete child = { width: existing = 2 } } }" to "= &delete",
            "panel = { &use = { child = &delete } child = { width: existing = 2 } }" to "= &delete",
            "panel = { &replace = true &use = { child = { width: existing = 2 } } }" to "&replace = true",
        )
        for ((patch, cause) in cases) {
            val overlay = source("&modifier_file = \"base.txt\" $patch")
            val issue = ParaWeaveEngine.compile(overlay, options = options).diagnostics.single()
            assertTrue("panel::child::width" in issue.message && "after '$cause'" in issue.message, issue.message)
            assertEquals(listOf(issue), ParaWeaveEngine.validateExistingTargets(overlay, emptyList(), options))
        }

        val fragment = source("&modifier_file = \"base.txt\" panel = { &use = { &replace = true child: existing = { width = 2 } } }")
        assertTrue("width = 2" in text(ParaWeaveEngine.compile(fragment, options = options)))

        val overlay = source("&modifier_file = \"base.txt.efdf\" panel = { child: existing = {} }")
        for (operation in listOf("&replace = true", "child = &delete")) {
            val layered = CompileOptions(readFile = { path ->
                if (path.fileName.toString() == "base.txt.efdf") {
                    "&modifier_file = \"original.txt\" panel = { $operation }"
                } else base
            })
            val issue = ParaWeaveEngine.compile(overlay, options = layered).diagnostics.single()
            assertTrue("panel::child was not found" in issue.message, issue.message)
        }
    }

    @Test
    fun existingMarkerSupportsEfdfBasesAndRequiresAModifier() {
        val overlay = source("""&modifier_file = "base.txt.efdf" "outer::name" = { "inner%name": existing = { x = 2 } }""")
        val options = CompileOptions(readFile = { """"outer::name" = { "inner%name" = { y = 1 } }""" })
        assertTrue("y = 1" in text(ParaWeaveEngine.compile(overlay, options = options)))
        val missing = ParaWeaveEngine.compile(overlay, options = options.copy(readFile = { """"outer::name" = {}""" }))
        assertTrue("\"outer::name\"::\"inner%name\" was not found" in missing.diagnostics.single().message)

        assertTrue("requires an '&modifier_file'" in ParaWeaveEngine.validateSyntax(source("item: existing = {}")).single().message)
        val header = "&modifier_file = \"base.txt\" "
        for (entry in listOf("item: existing = []", "item: existing = &delete", "item: existing += [2]", "item: existing > 4")) {
            assertTrue(ParaWeaveEngine.validateSyntax(source(header + entry)).isEmpty(), entry)
        }
        assertTrue(ParaWeaveEngine.validateSyntax(source("item:existing = yes")).isEmpty())
    }

    @Test
    fun existingMembersMayBeDeletedRetypedAndAppendedUnderAnUnmarkedParent() {
        val options = CompileOptions(virtualObjectKeys = { setOf("iconType") }, readFile = {
            """guiTypes = { panel = {
                iconType = { name = experience_bg }
                remove = yes width = 10 to_object = no to_scalar = { inner = 1 }
                tags = [a] level > 3 limit = {}
            } }"""
        })
        val overlay = source("""
            &modifier_file = "base.gui"
            guiTypes = { panel = {
                iconType%experience_bg: existing = &delete
                remove: existing = &delete
                width: existing = 20
                to_object: existing = { x = 1 }
                to_scalar: existing = no
                to_scalar: existing = [first]
                to_scalar: existing += [second]
                tags: existing += [b]
                &repeat = { items = [{ value = c } { value = d }] template = { tags: existing += [${'$'}{value}] } }
                level: existing >= 4
                limit: existing = (1 2)
            } }
        """, "patch.gui.efdf")
        val result = text(ParaWeaveEngine.compile(overlay, options = options))
        assertFalse("experience_bg" in result || "remove =" in result)
        assertTrue("width = 20" in result && "to_object = {" in result && "x = 1" in result)
        assertTrue("to_scalar = [first second]" in result && "tags = [a b c d]" in result)
        assertTrue("level >= 4" in result && "limit = { 1 2 }" in result)

        for ((entry, message) in listOf(
            "width: existing += [1]" to "requires an array on the left",
            "tags: existing += (1)" to "requires the same array type",
            "tags: existing += 1" to "requires an array on the right",
        )) {
            val failure = ParaWeaveEngine.compile(source("&modifier_file = \"base.gui\" guiTypes = { panel = { $entry } }"), options = options)
            assertTrue(message in failure.diagnostics.single().message)
        }
    }

    @Test
    fun checksImportsBeforeLoadingModifierAndSharesNativeLiftAcrossBothConsumers() {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val lifts = java.util.concurrent.atomic.AtomicInteger()
        val options = CompileOptions(
            readFile = {
                reads.incrementAndGet()
                "item = { name = sample tags = [a] }"
            },
            virtualObjectKeys = {
                lifts.incrementAndGet()
                setOf("item")
            },
        )
        val invalid = ParaWeaveEngine.compile(
            source("""&modifier_file = "base.txt" &import = ["missing"]"""),
            options = options,
        )
        assertEquals("Reference 'missing' was not provided", invalid.diagnostics.single().message)
        assertEquals(0, reads.get())

        val batch = ParaWeaveEngine.compileAll(listOf(
            source("""&modifier_file = "base.txt" item%sample = { tags += [b] }""", "overlay.txt.efdf"),
            source("""&get_object = { file = "base.txt" path = item%sample }""", "extracted.txt.efdf"),
        ), parallelism = 2, options = options)
        assertTrue("tags = [a b]" in text(batch.files[0]))
        assertTrue("tags = [a]" in text(batch.files[1]))
        assertEquals(1, reads.get())
        assertEquals(1, lifts.get())
    }

    @Test
    fun modifierFileCompilesEfdfDirectlyAndAcceptsAnInMemoryBaseInTheBatch() {
        val root = Path.of("test-modifier").toAbsolutePath()
        val base = SourceFile(root.resolve("base.txt.efdf").toString(), """
            &define = { width() = 21 }
            mount = [1 2]
            gui = { width = @width height = 9 }
        """.trimIndent())
        val overlay = SourceFile(root.resolve("overlay.txt.efdf").toString(), """
            &modifier_file = "base.txt.efdf"
            mount += [3]
            gui = { height = 10 }
        """.trimIndent())
        val options = CompileOptions(readFile = { throw AssertionError("The base is supplied as a snapshot") })
        val result = ParaWeaveEngine.compileAll(listOf(overlay, base), options = options)
        assertTrue("mount = [1 2 3]" in text(result.files[0]))
        assertTrue("width = 21" in text(result.files[0]))
        assertTrue("height = 10" in text(result.files[0]))
        assertTrue("mount = [1 2]" in text(result.files[1]))
    }

    @Test
    fun modifierFileRejectsMissingCyclesAndLateDeclarations() {
        val root = Path.of("test-modifier").toAbsolutePath()
        val file = root.resolve("overlay.txt.efdf").toString()
        val missing = ParaWeaveEngine.compile(
            SourceFile(file, "&modifier_file = \"missing.gui\""),
            options = CompileOptions(readFile = { throw IOException("not found") }),
        )
        assertTrue("Cannot read modifier file" in missing.diagnostics.single().message)
        val cycle = ParaWeaveEngine.compile(SourceFile(file, "&modifier_file = \"overlay.txt.efdf\""))
        assertTrue("Cyclic" in cycle.diagnostics.single().message)
        val late = ParaWeaveEngine.validateSyntax(SourceFile(file, "a = 1 &modifier_file = \"original.gui\""))
        assertTrue("data file header" in late.single().message)
    }

    @Test
    fun separatePathTableResolvesAnAliasOnlyInModifierFile() {
        val root = Path.of("test-path-table").toAbsolutePath()
        val base = root.resolve("installation")
        val path = base.resolve("interface/ship list.gui")
        val table = ParaWeaveEngine.readPathTable(source(
            "原版 = \"" + base.toString().replace('\\', '/') + "/\"",
            "local.paths.efdf",
        ))
        assertTrue(table.diagnostics.isEmpty())
        assertEquals(mapOf("原版" to base), table.aliases)
        val overlay = SourceFile(root.resolve("overlay.gui.efdf").toString(), """
            &modifier_file = "!{原版}/interface/ship list.gui"
            ship = { x = 45 }
            description = "!{原版}/literal"
        """.trimIndent())
        val output = text(ParaWeaveEngine.compile(overlay, options = CompileOptions(pathAliases = table.aliases) {
            assertEquals(path, it)
            "ship = { x = 1 y = 20 }"
        }))
        assertTrue("x = 45" in output && "y = 20" in output)
        assertTrue("description = \"!{原版}/literal\"" in output)
        val unknown = ParaWeaveEngine.compile(overlay)
        assertEquals(1, unknown.diagnostics.single().line)
        assertTrue("Unknown path alias '原版'" in unknown.diagnostics.single().message)
    }

    @Test
    fun pathAliasesExpandEveryOccurrenceWithoutReexpandingInsertedText() {
        val root = Path.of("test-path-table").toAbsolutePath()
        val literal = root.resolve("!{second}")
        val other = root.resolve("base")
        val first = literal.toString().replace('\\', '/')
        val second = other.toString().replace('\\', '/')
        assertEquals(
            "prefix$first/$second/end",
            expandInputPath("prefix!{first}/!{second}/end", Location(source(""), 0), "&get_object", mapOf("first" to literal, "second" to other)),
        )
    }

    @Test
    fun configurationFilesHaveNoPdxOutputAndPathTablesRequireAbsoluteDirectories() {
        val relative = ParaWeaveEngine.readPathTable(source("base = \"../local\"", "example.paths.efdf"))
        assertTrue("requires an absolute directory" in relative.diagnostics.single().message)
        val path = Path.of("test-path-table").toAbsolutePath().toString().replace('\\', '/')
        val duplicate = ParaWeaveEngine.readPathTable(source("base = \"$path\" base = \"$path\"", "local.paths.efdf"))
        assertTrue("Duplicate path alias" in duplicate.diagnostics.single().message)
        for (name in listOf("example.mod.efdf", "local.paths.efdf")) {
            val configuration = source("id = \"example\"", name)
            val compiled = ParaWeaveEngine.compile(configuration)
            assertFalse(compiled.successful)
            assertTrue("no PDX output" in compiled.diagnostics.single().message)
        }
    }

    @Test
    fun nativeLiftRoundTripsRepeatedKeysAndMixedBlocks() {
        val original = source("""
            @width = 30
            window = {
                buttonType = { name = "first button" width = @width }
                buttonType = { name = second width = 40 }
                modifier = { count = 1 }
                modifier = { count = 2 }
                list = { alpha beta alpha }
                mixed = { unit { inner = yes } amount = 2 unit }
                date > 1940.1.1
                constant = constant:ship.speed
            }
        """, "original.gui")

        val lifted = text(ParaWeaveEngine.lift(original))
        assertTrue("buttonType%\"first button\"" in lifted)
        assertTrue("buttonType%second" in lifted)
        assertTrue("modifier%2" in lifted)
        assertTrue("list = (" in lifted)
        assertTrue("unit%1 = &bare" in lifted)
        assertTrue("&bare = {" in lifted)
        val compiled = text(ParaWeaveEngine.compile(source(lifted)))
        assertTrue("@width = 30" in compiled)
        assertTrue("width = @width" in compiled)
        assertTrue("date > 1940.1.1" in compiled)
        assertTrue("constant = constant:ship.speed" in compiled)
        assertEquals(lifted, text(ParaWeaveEngine.lift(source(compiled))))
    }

    @Test
    fun liftingPreservesNativeBracketArraysAndTheirElementKinds() {
        val original = source("""
            names = ["HMS One" "HMS Two"]
            brackets = [1 [2 3] { 4 5 }]
            empty = []
        """, "names.txt")
        val lifted = text(ParaWeaveEngine.lift(original))
        assertTrue("names = [" in lifted)
        assertTrue("empty = []" in lifted)
        val compiled = text(ParaWeaveEngine.compile(source(lifted)))
        assertEquals(original.text.trim() + "\n", compiled)
    }

    @Test
    fun modifierMatchesNamedControlsAndPreservesOtherProperties() {
        val original = source("""
            guiTypes = {
                buttonType = {
                    name = "close"
                    position = { x = 20 y = 30 }
                    list = { old }
                    style = { obsolete = yes preserve = no }
                    tooltip = "Old tooltip"
                }
            }
        """, "original.gui")
        val overlay = source("""
            &modifier_file = "original.gui"
            guiTypes = {
                buttonType%close = {
                    position = { x = 240 }
                    list += (fresh new)
                    style = { &replace = true clean = yes }
                    tooltip = &delete
                }
            }
        """)

        val forced = setOf("buttonType")
        assertTrue("buttonType%close" in text(ParaWeaveEngine.lift(original, forced)))
        fun compileWithBase(base: SourceFile): String = text(ParaWeaveEngine.compile(
            overlay,
            options = CompileOptions(forceVirtualKeys = forced, readFile = { base.text }),
        ))
        val patched = compileWithBase(original)
        assertTrue("x = 240" in patched)
        assertTrue("y = 30" in patched)
        assertTrue("name = \"close\"" in patched)
        assertTrue("clean = yes" in patched)
        assertTrue("list = { old fresh new }" in patched)
        assertFalse("obsolete" in patched)
        assertFalse("preserve" in patched)
        assertFalse("tooltip" in patched)

        val reordered = source(original.text.replace("guiTypes = {", "guiTypes = { buttonType = { name = open }"))
        val reorderedPatch = compileWithBase(reordered)
        assertTrue("name = open" in reorderedPatch)
        assertEquals(1, "x = 240".toRegex().findAll(reorderedPatch).count())
    }

    @Test
    fun deletionMarkersCanBeReplacedAndFinalDeletionUsesExactIdentity() {
        val result = ParaWeaveEngine.compile(source("""
            config = { old = 1 }
            config = &delete
            config = { fresh = 2 }
            "&delete" = literal
            "button%old" = literal
            &use = { button%old = generated button%new = kept }
            &delete = [button%old]
        """))
        val output = text(result)
        assertFalse("old = 1" in output)
        assertTrue("fresh = 2" in output)
        assertTrue("\"&delete\" = literal" in output)
        assertTrue("\"button%old\" = literal" in output)
        assertFalse("= generated" in output)
        assertTrue("button = kept" in output)
    }

    @Test
    fun referencesAreExplicitAndLocalDefinitionsStayLexical() {
        val reference = source("""
            &export = "ship_templates"
            &define = {
                local() = 4
                entry(id) = { modifier%${'$'}{id} = { factor = @local tag = f"${'$'}{id}" } }
            }
        """, "ship_templates.ref.efdf")

        val efdf = source("""
            &import = ["ship_templates"]
            group = {
                &define = { local() = yes }
                inner = { enabled = @local }
                &repeat = {
                    items = ({ id = small } { id = large })
                    template = @ship_templates::entry(id = ${'$'}{id})
                }
            }
        """)
        val output = text(ParaWeaveEngine.compile(efdf, listOf(reference)))
        assertTrue("enabled = yes" in output)
        assertEquals(2, "factor = 4".toRegex().findAll(output).count())
        assertTrue("tag = \"large\"" in output)
        assertFalse(ParaWeaveEngine.compile(efdf).successful)
        assertFalse(ParaWeaveEngine.compile(source("other = @local"), listOf(reference)).successful)
        assertFalse(ParaWeaveEngine.compile(source("other = @ship_templates::local"), listOf(reference)).successful)
        assertFalse(ParaWeaveEngine.compile(source("box = { &define = { hidden() = 1 } } other = @hidden")).successful)
    }

    @Test
    fun batchProcessingIsIndependentAndPreservesInputOrder() {
        val files = listOf(
            source("x = 1", "first.efdf"),
            source("x = {", "broken.efdf"),
            source("x = 3", "third.efdf"),
        )
        val sequential = ParaWeaveEngine.compileAll(files, parallelism = 1)
        val concurrent = ParaWeaveEngine.compileAll(files, parallelism = 3)
        assertEquals(sequential, concurrent)
        assertEquals("x = 1\n", concurrent.files[0].text)
        assertNull(concurrent.files[1].text)
        assertEquals("broken.efdf", concurrent.files[1].diagnostics.single().source)
        assertEquals("x = 3\n", concurrent.files[2].text)
    }

    @Test
    fun duplicateOriginalLabelsNeverSilentlyPatchTheFirstMember() {
        val original = source("""
            a = { name = o x = 1 }
            a = { name = o x = 2 }
        """)
        val lifted = text(ParaWeaveEngine.lift(original))
        assertTrue("a%o_1 =" in lifted)
        assertTrue("a%o_2 =" in lifted)
        val header = "&modifier_file = \"original.gui\"\n"
        val options = CompileOptions(readFile = { original.text })
        val ambiguous = ParaWeaveEngine.compile(source(header + "a%o = { x = 500 }"), options = options)
        assertFalse(ambiguous.successful)
        assertTrue("Ambiguous original member" in ambiguous.diagnostics.single().message)
        val explicit = text(ParaWeaveEngine.compile(
            source(header + "a%o_1 = { x = 100 } a%o_2 = { x = 200 }"),
            options = options,
        ))
        assertEquals("a = {\n    name = o\n    x = 100\n}\na = {\n    name = o\n    x = 200\n}\n", explicit)
    }

    @Test
    fun replaceClearsInheritedAmbiguityAndPlacementRecognizesAutomaticAliases() {
        val options = CompileOptions(
            readFile = { """item = { name = repeated } item = { name = repeated } anchor = { name = base }""" },
            virtualObjectKeys = { setOf("anchor") },
        )
        val replacement = text(ParaWeaveEngine.compile(
            source("""&modifier_file = "base.txt" &replace = true item%repeated = { name = new }"""),
            options = options,
        ))
        assertEquals("item = {\n    name = new\n}\n", replacement)

        val inserted = text(ParaWeaveEngine.compile(
            source("""&modifier_file = "base.txt" inserted = { &before = anchor name = new }"""),
            options = options,
        ))
        assertTrue(inserted.indexOf("inserted =") in 0 until inserted.indexOf("anchor ="))
    }

    @Test
    fun virtualSuffixesSkipExistingNamesAndStayStableAfterRecompilation() {
        val original = source("""
            a = { name = o x = 1 }
            a = { name = o x = 2 }
            a = { name = o_1 x = 3 }
            a = { name = "1" x = 4 }
            a = { x = 5 }
        """)
        val lifted = text(ParaWeaveEngine.lift(original))
        val keys = lifted.lineSequence().filter { it.startsWith("a%") }.map { it.substringBefore(' ') }.toList()
        assertEquals(listOf("a%o_2", "a%o_3", "a%o_1", "a%1", "a%2"), keys)
        val recompiled = text(ParaWeaveEngine.compile(source(lifted)))
        assertEquals(lifted, text(ParaWeaveEngine.lift(source(recompiled))))
    }

    @Test
    fun removedFallbackSyntaxFailsWithoutRejectingLiteralPipes() {
        assertFalse(ParaWeaveEngine.compile(source("value = 1 | 2")).successful)
        assertFalse(ParaWeaveEngine.compile(source("value = f'${'$'}{missing | 2}'")).successful)
        assertEquals("value = tech_effect|foo\n", text(ParaWeaveEngine.compile(source("value = tech_effect|foo"))))
    }

    @Test
    fun templateReplaceIsLocalAndRepeatArraysRetainTemplateOrder() {
        val result = text(ParaWeaveEngine.compile(source("""
            untouched = yes
            &use = { before = no &replace = true after = yes }
            &repeat = {
                items = ({ id = A } { id = B })
                template = ({ ${'$'}{id}_first = yes } { ${'$'}{id}_second = yes })
            }
        """)))
        assertEquals(
            listOf("untouched", "after", "A_first", "B_first", "A_second", "B_second"),
            result.lineSequence().filter(String::isNotBlank).map { it.substringBefore(" =") }.toList(),
        )
    }

    @Test
    fun objectsRequireKeyValueMembersAndUseWhitespaceSeparators() {
        val inline = text(ParaWeaveEngine.compile(source("position={x=20 y=30}")))
        val multiline = text(ParaWeaveEngine.compile(source("position = {\n x =\n 20\n y = 30\n}")))
        assertEquals(inline, multiline)
        for (invalid in listOf(
            "position = { x = 20 y }",
            "position = { x = 20, y = 30 }",
            "position = { x = 20y=30 }",
            "position = { x = \"20\"y=30 }",
            "mount = { 1 2 }",
            "mount = (1, 2)",
            "mount = (x = 2)",
        )) {
            assertFalse(ParaWeaveEngine.compile(source(invalid)).successful, invalid)
        }
    }

    @Test
    fun rejectsColonAssignmentsInEfdfFilesAndHeaders() {
        val expected = "Use '=' for EFDF assignment"
        for (input in listOf(
            "&define: { value() = 1 }",
            "box = { &bare: { x = 1 } }",
            "&get_object = { file: \"base.txt\" path = box }",
            "field : 1",
        )) {
            val result = ParaWeaveEngine.compile(source(input))
            assertEquals(expected, result.diagnostics.single().message, input)
        }
        assertEquals(expected, ParaWeaveEngine.readReference(source("""&export: "module" """, "module.ref.efdf"))
            .diagnostics.single().message)
        assertEquals(expected, ParaWeaveEngine.resolveModifierInput(source("""&modifier_file: "base.txt" """))
            .diagnostics.single().message)
    }

    @Test
    fun arraysAreTypedAndCanExtendAnEmptyNativeBlock() {
        val compiled = text(ParaWeaveEngine.compile(source("mount = () mount += (1 2) mount += ()")))
        assertEquals("mount = { 1 2 }\n", compiled)
        assertFalse(ParaWeaveEngine.compile(source("mount = {} mount += (3)")).successful)
        assertFalse(ParaWeaveEngine.compile(source("mount = () mount += {}")).successful)
        assertEquals(
            "mount = { 3 }\n",
            text(ParaWeaveEngine.compile(
                source("""&modifier_file = "base.txt" mount += (3)"""),
                options = CompileOptions(readFile = { "mount = {}" }),
            )),
        )
    }

    @Test
    fun bracketArraysCanDriveGenerationAlongsidePdxArrays() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            &define = { rows() = [{ id = first } { id = second }] }
            &use = [{ ready = yes } { active = yes }]
            &repeat = {
                items = @rows
                template = [{ ${'$'}{id} = (1 2) }]
            }
            scratch = [old]
            scratch += [new]
            scratch = &delete
        """)))
        assertTrue("first = { 1 2 }" in compiled)
        assertTrue("second = {" in compiled)
        assertTrue("ready = yes" in compiled)
        assertTrue("active = yes" in compiled)
        assertFalse("scratch" in compiled)
    }

    @Test
    fun bracketArraysStayDistinctDuringAppendAndPdxEmission() {
        val mixed = ParaWeaveEngine.compile(source("items = [1] items += (2)"))
        assertEquals("'+=' requires the same array type on both sides", mixed.diagnostics.single().message)
        val output = text(ParaWeaveEngine.compile(source("""
            names = ["HMS Example" "HMS Test"]
            names += ["HMS Sample"]
            mounts = (1 2)
            empty_square = []
            empty_brace = ()
            nested = [(3 4) [5 6]]
        """)))
        assertEquals(
            "names = [\"HMS Example\" \"HMS Test\" \"HMS Sample\"]\n" +
                "mounts = { 1 2 }\nempty_square = []\nempty_brace = {}\n" +
                "nested = [{ 3 4 } [5 6]]\n",
            output,
        )
    }

    @Test
    fun parameterReferencesKeepTypesAndPercentOnlySplitsKeys() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            &define = {
                make(id, entries, label) = {
                    ${'$'}{id}_entry = ${'$'}{entries}
                    animation%${'$'}{id} = f"start_${'$'}{id}"
                    quoted = ${'$'}{label}
                    raw = 100%
                    "literal%name" = yes
                }
            }
            &use = @make(id = idle, entries = (1 2), label = "two words")
        """)))
        assertTrue("idle_entry = { 1 2 }" in compiled)
        assertTrue("animation = \"start_idle\"" in compiled)
        assertTrue("quoted = \"two words\"" in compiled)
        assertTrue("raw = 100%" in compiled)
        assertTrue("\"literal%name\" = yes" in compiled)
        val missing = ParaWeaveEngine.compile(source("value = ${'$'}{missing}"))
        assertEquals("Unknown parameter 'missing'", missing.diagnostics.single().message)
    }

    @Test
    fun parameterDefaultsApplyOnlyToMissingArguments() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            &define = {
                entry(amount = 'low', tier = 1, label = "Low } tier", data = 0) = {
                    effect_${'$'}{amount} = yes
                    block%${'$'}{amount} = {
                        amount = ${'$'}{amount}
                        tier = ${'$'}{tier}
                        label = ${'$'}{label}
                        description = f"Tier: ${'$'}{amount}"
                        bracket = f"Code: ${'$'}{label}"
                        data = ${'$'}{data}
                    }
                }
            }
            &use = @entry
            &use = @entry(amount = high, tier = 3, label = "", data = [2 3])
        """)))
        assertTrue("effect_low = yes" in compiled)
        assertTrue("effect_high = yes" in compiled)
        assertTrue("amount = low" in compiled)
        assertTrue("amount = high" in compiled)
        assertTrue("tier = 1" in compiled)
        assertTrue("tier = 3" in compiled)
        assertTrue("label = \"Low } tier\"" in compiled)
        assertTrue("label = \"\"" in compiled)
        assertTrue("description = \"Tier: low\"" in compiled)
        assertTrue("description = \"Tier: high\"" in compiled)
        assertTrue("bracket = \"Code: Low } tier\"" in compiled)
        assertTrue("data = [2 3]" in compiled)
    }

    @Test
    fun parameterDefaultsRejectAmbiguousTextAndExpressions() {
        val diagnostic = ParaWeaveEngine.compile(source("value = ${'$'}{amount = low}")).diagnostics.single()
        assertEquals("A parameter default requires a number, quoted text, or a literal array in '[]'", diagnostic.message)
        for (invalid in listOf("${'$'}{x|low}", "${'$'}{x = ()}", "${'$'}{x = {}}", "${'$'}{x = [@other]}", "a${'$'}{x = []}")) {
            assertFalse(ParaWeaveEngine.compile(source("value = $invalid")).successful)
        }
    }

    @Test
    fun signaturesValidateCallsAndKeepNestedArgumentsExplicit() {
        val diagnostics = mapOf(
            "&define = { entry(x, x) = 1 }" to "Duplicate parameter",
            "&define = { entry(x = @other) = 1 }" to "literal",
            "&define = { entry(x) = ${'$'}{x = 1} }" to "signature",
            "&define = { entry(x) = f\"a${'$'}{x = 1}\" }" to "signature",
            "&define = { entry(x) = 1 } out = @entry" to "Missing required argument 'x'",
            "&define = { entry(x) = 1 } out = @entry(x = 1, y = 2)" to "Unknown argument 'y'",
            "&define = { entry(x) = 1 } out = @entry(x = 1, x = 2)" to "Duplicate",
            "&define = { outer(x) = @inner inner(x) = ${'$'}{x} } out = @outer(x = 2)" to "Missing required argument 'x'",
        )
        diagnostics.forEach { (input, expected) ->
            val actual = ParaWeaveEngine.compile(source(input)).diagnostics.single().message
            assertTrue(actual.contains(expected, ignoreCase = true), "Expected '$expected' for '$input', got '$actual'")
        }

        val compiled = text(ParaWeaveEngine.compile(source("""
            &define = {
                outer(data = { enabled = yes values = (1 2) }) = @inner(data = ${'$'}{data})
                inner(data) = ${'$'}{data}
            }
            defaulted = @outer()
            explicit_empty = @outer(data = {})
        """)))
        assertTrue("enabled = yes" in compiled)
        assertTrue("values = { 1 2 }" in compiled)
        assertTrue("explicit_empty = {}" in compiled)
    }

    @Test
    fun positionalAndNamedArgumentsUseTheSameSignature() {
        val reference = source("""
            &export = "ships"
            &define = {
                default_speed = 15
                build(id, cost = 8, roles = (escort)) = {
                    name = ${'$'}{id}
                    cost = ${'$'}{cost}
                    roles = ${'$'}{roles}
                }
            }
        """, "ship.ref.efdf")
        val compiled = text(ParaWeaveEngine.compile(source("""
            &import = ["ships"]
            &define = { cost() = 12 values = [patrol scout] }
            default_speed = @ships::default_speed()
            local_values = @values
            positional = @ships::build(scout, @cost, (patrol))
            mixed = @ships::build(escort, roles = @values,)
        """), listOf(reference)))
        assertEquals("""
            default_speed = 15
            local_values = [patrol scout]
            positional = {
                name = scout
                cost = 12
                roles = { patrol }
            }
            mixed = {
                name = escort
                cost = 8
                roles = [patrol scout]
            }
        """.trimIndent() + "\n", compiled)
    }

    @Test
    fun mixedArgumentsAndDuplicateDefinitionsReportTheirErrors() {
        val diagnostics = mapOf(
            "&define = { f(id, cost) = 1 } out = @f(id = scout, 2)" to "Positional arguments must precede named arguments",
            "&define = { f(id) = 1 } out = @f(scout, id = escort)" to "Duplicate argument 'id'",
            "&define = { f = 1 } out = @f(scout)" to "Too many positional arguments",
            "&define = { f = 1 f() = 2 }" to "Duplicate definition 'f'",
            "&define = { f = 1 } &define = { f(id) = 2 }" to "Duplicate definition 'f'",
            "&define = { f(id) = 1 } inner = { &define = { f = 2 } out = @f(id = scout) }" to "Unknown argument 'id'",
        )
        for ((input, expected) in diagnostics) {
            val diagnostic = ParaWeaveEngine.compile(source(input)).diagnostics.single()
            assertTrue(expected in diagnostic.message, diagnostic.toString())
        }
        val shadowed = text(ParaWeaveEngine.compile(source(
            "&define = { f(id) = ${'$'}{id} } inner = { &define = { f = 2 } out = @f } out = @f(scout)",
        )))
        assertEquals("inner = {\n    out = 2\n}\nout = scout\n", shadowed)
        assertTrue(ParaWeaveEngine.validateSyntax(source("&define = { f = 1 } &define = { f(id) = 2 }"))
            .single().message.contains("Duplicate definition"))
    }

    @Test
    fun repeatUsesArrayDefaultsAndProvidesLocalZeroBasedIndices() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            &define = {
                make(categories = []) = {
                    base = 1
                    &repeat = {
                        items = ${'$'}{categories}
                        template = {
                            categories%${'$'}{index} = (${'$'}{category})
                            slot_${'$'}{index} = yes
                            &repeat = {
                                items = [{ value = yes }]
                                template = { inner_${'$'}{index} = ${'$'}{value} }
                            }
                            after_${'$'}{index} = yes
                        }
                    }
                }
                populated_default(rows = [{ slot = default_row }]) = {
                    &repeat = {
                        items = ${'$'}{rows}
                        template = { ${'$'}{slot} = ${'$'}{index} }
                    }
                }
            }
            empty = @make
            filled = @make(categories = [{ category = naval index = 99 } { category = air }])
            defaulted = @populated_default
            explicit_empty = @populated_default(rows = [])
        """)))
        assertTrue("empty = {\n    base = 1\n}" in compiled)
        assertTrue("categories = { naval }" in compiled && "categories = { air }" in compiled)
        assertTrue("slot_0 = yes" in compiled && "slot_1 = yes" in compiled)
        assertTrue("after_0 = yes" in compiled && "after_1 = yes" in compiled)
        assertTrue("inner_0 = yes" in compiled)
        assertFalse("inner_1" in compiled || "slot_99" in compiled)
        assertTrue("defaulted = {\n    default_row = 0\n}" in compiled)
        assertTrue("explicit_empty = {}" in compiled)
        val wrongType = ParaWeaveEngine.compile(source("&repeat = { items = {} template = {} }"))
        assertEquals("Repeat items must be an array of objects", wrongType.diagnostics.single().message)
        val binding = ParaWeaveEngine.compile(source("&repeat = { items = [] bind = {} template = {} }"))
        assertEquals("Unknown repeat field 'bind'", binding.diagnostics.single().message)
    }

    @Test
    fun repeatAppendsEveryRowAndVirtualKeysKeepSeparateMembers() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            categories = (TC_BASE)
            &repeat = {
                items = [{ category = TC_FIRST } { category = TC_SECOND }]
                template = { categories += (${'$'}{category}) }
            }
            &repeat = {
                items = [{ category = NAVAL } { category = AIR }]
                template = { categories%${'$'}{index} = (${'$'}{category}) }
            }
        """)))
        assertEquals("categories = { TC_BASE TC_FIRST TC_SECOND }\ncategories = { NAVAL }\ncategories = { AIR }\n", compiled)
    }

    @Test
    fun directAndExpandedAppendsApplyInOrderWithoutDeduplicating() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            &define = {
                append_entries() = {
                    categories += (naval)
                    nested = { names += [naval] }
                }
            }
            categories = (base)
            nested = { names = [base] }
            categories += (direct)
            &use = @append_entries
            &use = { &use = @append_entries }
            &use = {
                categories += (discard)
                &replace = true
                categories += (last)
                nested = { names += [last] }
            }
            categories += (tail)
        """)))
        assertEquals(
            """
            categories = { base direct naval naval last tail }
            nested = {
                names = [base naval naval last]
            }
            """.trimIndent() + "\n",
            compiled,
        )
        val wrongKind = ParaWeaveEngine.compile(source("categories = [] &use = { categories += (naval) }"))
        assertEquals("'+=' requires the same array type on both sides", wrongKind.diagnostics.single().message)
    }

    @Test
    fun liftingAndCompilationMatchCompleteKeysAcrossOperators() {
        val input = "year > 1936\nyear < 1940\nyear > 1937\n"
        val lifted = text(ParaWeaveEngine.lift(source(input)))
        assertEquals("year%1 > 1936\nyear%2 < 1940\nyear%3 > 1937\n", lifted)
        assertEquals(input, text(ParaWeaveEngine.compile(source(lifted))))
        assertEquals(
            "year > 1937\na = [b c]\n",
            text(ParaWeaveEngine.compile(source(input + "a != 0\na = []\na += [b]\na += [c]\n"))),
        )
    }

    @Test
    fun appendToFirstVirtualCategoryPreservesTheOtherRows() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            &define = {
                make(categories = [], tier, field) = {
                    &repeat = {
                        items = ${'$'}{categories}
                        template = { categories%${'$'}{index} = (${'$'}{category}) }
                    }
                    categories%0 += (TC_FLTE_tier_${'$'}{tier} TC_FLTE_tier_${'$'}{field}_${'$'}{tier})
                }
            }
            filled = @make(categories = [{ category = naval } { category = air }], tier = 2, field = test)
            empty = @make(tier = 2, field = test)
        """)))
        assertEquals(
            """
            filled = {
                categories = { naval TC_FLTE_tier_2 TC_FLTE_tier_test_2 }
                categories = { air }
            }
            empty = {
                categories = { TC_FLTE_tier_2 TC_FLTE_tier_test_2 }
            }
            """.trimIndent() + "\n",
            compiled,
        )
    }

    @Test
    fun uniqueKeepsFirstScalarOccurrencesAfterAllAppendsAndMatchesFullKeys() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            &define = {
                mark() = { &unique = [categories%0, missing, deleted,] }
                append() = { categories%0 += (NAVAL AIR) }
            }
            &use = @mark
            categories%0 = (BASE NAVAL)
            categories%1 = (NAVAL NAVAL)
            &repeat = {
                items = [{ category = NAVAL } { category = AIR }]
                template = { categories%0 += (${'$'}{category}) }
            }
            &use = @append
            tags = [naval "naval" 'naval' "naval" air]
            empty = ()
            &unique = [tags empty]
            deleted = 1
            &delete = [deleted]
        """)))
        assertEquals(
            "categories = { BASE NAVAL AIR }\ncategories = { NAVAL NAVAL }\ntags = [naval \"naval\" air]\nempty = {}\n",
            compiled,
        )
    }

    @Test
    fun uniqueReportsInvalidTargetsAndCanBeClearedByReplace() {
        val invalidTarget = ParaWeaveEngine.compile(source("tags = {} &unique = [tags]"))
        assertEquals("The '&unique' target 'tags' must be an array", invalidTarget.diagnostics.single().message)
        for (value in listOf("[{ id = 1 }]", "[[1 2]]")) {
            val invalidElement = ParaWeaveEngine.compile(source("tags = $value &unique = [tags]"))
            assertEquals(
                "The '&unique' target 'tags' must contain only scalar elements",
                invalidElement.diagnostics.single().message,
            )
        }
        val cleared = ParaWeaveEngine.compile(source("&unique = [tags] &replace = true tags = [x x]"))
        assertEquals("tags = [x x]\n", text(cleared))
    }

    @Test
    fun uniqueInAnEfdfBaseAppliesToTheFinalOverlayValue() {
        val root = Path.of("test-unique-overlay").toAbsolutePath()
        val options = CompileOptions(readFile = { path ->
            assertEquals(root.resolve("base.txt.efdf"), path)
            "nested = { tags = [x x] &unique = [tags] }"
        })
        val compiled = ParaWeaveEngine.compile(
            source("&modifier_file = \"base.txt.efdf\" nested = { tags += [x y y] }", root.resolve("overlay.txt.efdf").toString()),
            options = options,
        )
        assertEquals("nested = {\n    tags = [x y]\n}\n", text(compiled))
    }

    @Test
    fun insertsOnlyNewObjectsInStableOrderAroundCompleteSiblingKeys() {
        val reference = source("""
            &export = "ui"
            &define = { counter(anchor, id) = { &after = iconType%${'$'}{anchor} name = ${'$'}{id} } }
        """, "ui.ref.efdf")
        val options = CompileOptions(readFile = {
            "gui = { iconType = { name = background } iconType = { name = divider } buttonType = { name = close } }"
        })
        val compiled = ParaWeaveEngine.compile(source("""
            &modifier_file = "original.gui"
            &import = ["ui"]
            gui = {
                buttonType = { enabled = yes }
                iconType%detail = { &after = iconType%badge name = detail }
                iconType%badge = { &after = iconType%background name = badge }
                &repeat = {
                    items = [{ id = first } { id = second }]
                    template = { iconType%${'$'}{id} = @ui::counter(anchor = background, id = ${'$'}{id}) }
                }
                iconType%hint = { &before = buttonType name = hint }
            }
        """), listOf(reference), options)
        val output = text(compiled)
        assertEquals(
            listOf("background", "badge", "detail", "first", "second", "divider", "hint", "close"),
            Regex("name = (\\w+)").findAll(output).map { it.groupValues[1] }.toList(),
        )
        assertTrue("enabled = yes" in output)
        assertFalse("&before" in output || "&after" in output)
    }

    @Test
    fun ordinaryCompilationOrdersFirstAndLastGroupsAroundVisibleFields() {
        val input = source("""
            layout = {
                title = "Fleet"
                footer = { &position = last }
                panel = { &after = title }
                header = { &position = first }
                after_header = { &after = header }
                before_footer = { &before = footer }
                &repeat = {
                    items = [{ id = second } { id = third }]
                    template = { section%${'$'}{id} = { &position = last name = ${'$'}{id} } }
                }
                hints = [one]
                alerts = { &before = hints }
                leading = { &position = first }
                tail = { &after = section%third }
            }
        """)
        val result = ParaWeaveEngine.compile(input)
        val output = text(result)
        assertEquals(
            listOf("header", "after_header", "leading", "title", "panel", "alerts", "hints",
                "before_footer", "footer", "section", "section", "tail"),
            Regex("^    (\\w+) = ", RegexOption.MULTILINE).findAll(output).map { it.groupValues[1] }.toList(),
        )
        assertTrue(output.indexOf("name = second") in 0 until output.indexOf("name = third"))
        assertTrue(result.diagnostics.isEmpty())
        assertEquals(result, ParaWeaveEngine.compileAll(listOf(input)).files.single())
    }

    @Test
    fun placementAroundScalarAndArrayFieldsInModifierUsesTheirCompleteKey() {
        val options = CompileOptions(readFile = { "scalar = 1 names = [first] names = [second]" })
        val result = ParaWeaveEngine.compile(source("""
            &modifier_file = "original.gui"
            ending = { &position = last }
            after_second = { &after = names%2 }
            before_scalar = { &before = scalar }
            leading = { &position = first }
        """), options = options)
        assertEquals(
            "leading = {}\nbefore_scalar = {}\nscalar = 1\nnames = [first]\nnames = [second]\nafter_second = {}\nending = {}\n",
            text(result),
        )
    }

    @Test
    fun objectInsertionRejectsInvalidPlacementsAtTheirDirective() {
        val options = CompileOptions(readFile = { "item = { name = repeated } item = { name = repeated } anchor = {} scalar = 1" })
        val cases = listOf(
            "new = { &before = missing }" to "missing or deleted",
            "new = { &after = anchor } &delete = [anchor]" to "missing or deleted",
            "new = { &before = item%repeated }" to "Ambiguous insertion anchor",
            "new = { &before = other } other = { &after = new }" to "Cyclic object insertion",
            "new = { &before = anchor &position = first }" to "only one",
            "new = { &position = middle }" to "requires 'first' or 'last'",
            "list = [{ &before = anchor }]" to "belongs inside a keyed object",
            "list = [{ &position = last }]" to "belongs inside a keyed object",
            "&position = first" to "belongs inside a keyed object",
        )
        for ((body, reason) in cases) {
            val input = source("&modifier_file = \"original.gui\"\n$body")
            val compiled = ParaWeaveEngine.compile(input, options = options)
            assertFalse(compiled.successful, body)
            val issue = compiled.diagnostics.single()
            assertEquals(DiagnosticSeverity.ERROR, issue.severity)
            assertEquals(2, issue.line)
            assertTrue(reason in issue.message, "$body: ${issue.message}")
        }
    }

    @Test
    fun inheritedObjectsCanBeReorderedAfterBulkModificationAndFinalMemberSelection() {
        val options = CompileOptions(readFile = { "org_a = { icon = a visible = { old = yes } tail = {} } org_b = { icon = b }" })
        val result = ParaWeaveEngine.compile(source("""
            &modifier_file = "original.txt"
            &get_object_all = { with = { visible = { &position = first &replace = true always = no } } }
            org_a = { tail = { &before = icon } }
            org_b = { &position = first }
        """), options = options)
        assertEquals(
            "org_b = {\n    visible = {\n        always = no\n    }\n    icon = b\n}\n" +
                "org_a = {\n    visible = {\n        always = no\n    }\n    tail = {}\n    icon = a\n}\n",
            text(result),
        )

        val filtered = ParaWeaveEngine.compile(source("""
            &modifier_file = "original.txt"
            org_a = { visible = { &after = tail } &keep = [visible icon] }
        """), options = options)
        assertTrue("missing or deleted" in filtered.diagnostics.single().message)
    }

    @Test
    fun standalonePlacementReportsMissingAndFilteredAnchors() {
        for (body in listOf(
            "entry = { &before = missing }",
            "title = yes entry = { &after = title } &delete = [title]",
            """title = "Title" entry = { &after = title } &keep = [entry]""",
        )) {
            val result = ParaWeaveEngine.compile(source(body))
            assertFalse(result.successful)
            assertTrue("missing or deleted" in result.diagnostics.single().message)
        }
    }

    @Test
    fun laterModifierUsesTheInsertedOrderEvenIfItDeletesTheOriginalAnchor() {
        val files = mapOf(
            "original.gui" to "early = {} anchor = {} late = {}",
            "intermediate.gui.efdf" to "&modifier_file = \"original.gui\" first = { &after = anchor }",
        )
        val result = ParaWeaveEngine.compile(
            source("&modifier_file = \"intermediate.gui.efdf\" &delete = [anchor] second = { &after = first }"),
            options = CompileOptions(readFile = { files.getValue(it.fileName.toString()) }),
        )
        assertEquals("early = {}\nfirst = {}\nsecond = {}\nlate = {}\n", text(result))
    }

    @Test
    fun automaticVirtualObjectKeysKeepAnExistingUnsuffixedOverlayCompatible() {
        val original = "guiTypes = { ContainerWindowType = { name = view spriteType = GFX_label } }"
        val keys = setOf("containerWindowType", "spriteType")
        val lifted = text(ParaWeaveEngine.lift(source(original), virtualObjectKeys = keys))
        assertTrue("ContainerWindowType%view" in lifted)
        assertTrue("spriteType = GFX_label" in lifted)

        val options = CompileOptions(virtualObjectKeys = { keys }, readFile = { original })
        val overlay = source("""
            &modifier_file = "original.gui"
            &define = { legacy() = { ContainerWindowType = { x = 3 } } }
            guiTypes = {
                &use = @legacy
                ContainerWindowType%view = { y = 4 }
                ContainerWindowType%new = { &after = ContainerWindowType%view name = new }
            }
        """)
        val output = text(ParaWeaveEngine.compile(overlay, options = options))
        assertEquals(listOf("view", "new"), Regex("name = (\\w+)").findAll(output).map { it.groupValues[1] }.toList())
        assertTrue("x = 3" in output && "y = 4" in output && "spriteType = GFX_label" in output)
    }

    @Test
    fun resolvesModifierHeaderWithoutValidatingOrReadingTheBodyOrBase() {
        val root = Path.of("test-header").toAbsolutePath()
        val overlay = source("""
            &modifier_file = "!{vanilla}/interface/original.gui"
            &import = ["unavailable"]
            incomplete = {
        """, root.resolve("overlay.gui.efdf").toString())
        val result = ParaWeaveEngine.resolveModifierInput(overlay, mapOf("vanilla" to root))
        assertEquals(root.resolve("interface/original.gui"), result.path)
        assertTrue(result.diagnostics.isEmpty())
        assertTrue("Unknown path alias" in ParaWeaveEngine.resolveModifierInput(overlay).diagnostics.single().message)
        assertNull(ParaWeaveEngine.resolveModifierInput(source("field = 1")).path)
    }

    @Test
    fun deleteAllMatchesTheResolvedKeyNameAfterMergingAndExpansion() {
        val input = source("""
            &define = { remove(field) = { &delete_all = [${'$'}{field} missing] } }
            tech = {
                &use = @remove(field = path)
                &delete = [other%1]
                path = { keep = no }
                path%named = { keep = no }
                &repeat = {
                    items = [{ id = first } { id = second }]
                    template = { path%${'$'}{id} = { keep = no } }
                }
                other%1 = no
                other%2 = yes
                path_cost = 12
                "path%real" = yes
                nested = { path = { keep = yes } }
            }
        """)
        assertEquals(
            "tech = {\n    other = yes\n    path_cost = 12\n    \"path%real\" = yes\n    nested = {\n        path = {\n            keep = yes\n        }\n    }\n}\n",
            text(ParaWeaveEngine.compile(input)),
        )
    }

    @Test
    fun deleteAllHandlesLiftedDuplicatesAndResetsWithReplace() {
        val base = "tech = { path = { name = shared } path = { name = shared } keep = 1 }"
        val overlay = source("&modifier_file = \"original.txt\" tech = { &delete_all = [path] }")
        val compiled = ParaWeaveEngine.compile(overlay, options = CompileOptions(readFile = { base }))
        assertEquals("tech = {\n    keep = 1\n}\n", text(compiled))

        val reset = source("tech = { &delete_all = [path] &replace = true path%new = yes }")
        assertEquals("tech = {\n    path = yes\n}\n", text(ParaWeaveEngine.compile(reset)))

        val placement = source("&modifier_file = \"original.txt\" tech = { badge = { &after = path%shared_1 } &delete_all = [path] }")
        val invalid = ParaWeaveEngine.compile(placement, options = CompileOptions(readFile = { base }))
        assertTrue("missing or deleted" in invalid.diagnostics.single().message)
    }

    @Test
    fun keepTakesTheUnionAfterExpansionAndBothDeleteDirectivesWin() {
        val input = source("""
            tech = {
                folder = { name = example unknown = 1 }
                path%early = first
                year = 1942
                status%keep = yes
                status%discard = no
                drop%1 = yes
                unrelated = no
                &define = { select() = { &keep_all = [path drop] &keep = [status%keep] } }
                &use = @select
                &keep = [year folder absent]
                &delete_all = [drop]
                &delete = [path%1]
                &repeat = {
                    items = [{ value = zero } { value = one } { value = two }]
                    template = { path%${'$'}{index} = ${'$'}{value} }
                }
            }
        """)
        assertEquals(
            "tech = {\n    folder = {\n        name = example\n        unknown = 1\n    }\n    path = first\n    year = 1942\n    status = yes\n    path = zero\n    path = two\n}\n",
            text(ParaWeaveEngine.compile(input)),
        )
    }

    @Test
    fun anEmptyKeepFiltersNamedFieldsAndReplaceClearsTheFilter() {
        for (directive in listOf("keep", "keep_all")) {
            val input = source("block = { excluded = yes &$directive = [] &bare = { id = retained } }")
            assertEquals("block = {\n    {\n        id = retained\n    }\n}\n", text(ParaWeaveEngine.compile(input)))
            val reset = source("block = { &$directive = [] &replace = true retained = yes }")
            assertEquals("block = {\n    retained = yes\n}\n", text(ParaWeaveEngine.compile(reset)))
        }
    }

    @Test
    fun keepRulesApplyToTheFinalOverlayAndItsInsertionAnchors() {
        val options = CompileOptions(readFile = { "block = { &keep = [anchor] anchor = {} drop = {} }" })
        val input = source("""
            &modifier_file = "base.gui.efdf"
            block = { &keep_all = [added] added%name = { &after = anchor id = yes } unlisted = {} }
        """)
        assertEquals("block = {\n    anchor = {}\n    added = {\n        id = yes\n    }\n}\n", text(ParaWeaveEngine.compile(input, options = options)))

        val filtered = source("&modifier_file = \"base.gui.efdf\" block = { &keep = [added] added = { &after = drop } }")
        val invalid = ParaWeaveEngine.compile(filtered, options = options)
        assertTrue("excluded by a keep directive" in invalid.diagnostics.single().message)
    }

    @Test
    fun localizationUsesTheFinalFlatFieldsAndLanguageInTheOutputName() {
        val input = source("""
            &loc = "simp_chinese"
            &output_name = "frontier"
            HEADING = "前沿科技"
            excluded = { not = text }
            &delete = [excluded]
            &repeat = {
                items = [{ id = naval label = "海军" }]
                template = { TITLE_${'$'}{id} = f"${'$'}{label}\n第二行" }
            }
        """, "localisation/sources.yml.efdf")
        val compiled = ParaWeaveEngine.compile(input)
        assertEquals("frontier_l_simp_chinese.yml", compiled.outputName)
        assertEquals(compiled.outputName, ParaWeaveEngine.readOutputFile(input).name)
        assertEquals("\uFEFFl_simp_chinese:\n HEADING: \"前沿科技\"\n TITLE_naval: \"海军\\n第二行\"\n", text(compiled))

        val headerOnly = source("&output_name = \"replacement\"\nunfinished = {", "input.gui.efdf")
        assertEquals("replacement.gui", ParaWeaveEngine.readOutputFile(headerOnly).name)
        assertFalse(ParaWeaveEngine.compile(headerOnly).successful)
    }

    @Test
    fun outputNamePreservesSpacesInsideQuotedStem() {
        val pdx = source("&output_name = \"RAJ_GOE_organization \"\nentry = yes", "original.txt.efdf")
        assertEquals("RAJ_GOE_organization .txt", ParaWeaveEngine.readOutputFile(pdx).name)
        assertEquals("RAJ_GOE_organization .txt", ParaWeaveEngine.compile(pdx).outputName)

        val loc = source("&loc = \"english\" &output_name = \"frontier \" ENTRY = \"text\"", "original.yml.efdf")
        assertEquals("frontier _l_english.yml", ParaWeaveEngine.readOutputFile(loc).name)
        assertEquals("frontier _l_english.yml", ParaWeaveEngine.compile(loc).outputName)
        val leading = source("&output_name = \" leading\"", "original.txt.efdf")
        assertTrue("must not start with whitespace" in ParaWeaveEngine.compile(leading).diagnostics.single().message)
        val extensionless = source("&output_name = \"trailing \"", "original.efdf")
        assertTrue("output has no extension" in ParaWeaveEngine.readOutputFile(extensionless).diagnostics.single().message)
        assertFalse(ParaWeaveEngine.compile(source("&output_name = \"   \"", "original.txt.efdf")).successful)
    }

    @Test
    fun localizationRejectsInvalidHeadersNonTextAndDuplicateOutputKeys() {
        val cases = listOf(
            "entry = \"x\"" to "requires '&loc'",
            "&loc = \"l_english\"" to "without 'l_'",
            "&loc = \"english\" entry = {}" to "double-quoted string",
            "&loc = \"english\" entry%one = \"one\" entry%two = \"two\"" to "Duplicate HOI4 localization key",
            "&loc = \"english\" &output_name = \"../escape\"" to "without a directory or extension",
        )
        for ((body, message) in cases) {
            val compiled = ParaWeaveEngine.compile(source(body, "demo.yml.efdf"))
            assertTrue(message in compiled.diagnostics.single().message, compiled.diagnostics.toString())
        }
        assertFalse(ParaWeaveEngine.compile(source("&loc = \"english\"", "demo.txt.efdf")).successful)
    }

    @Test
    fun liftsHoi4LocalizationBackToItsOriginalOutputName() {
        val original = source("\uFEFF" + """
            # Fleet help
            l_simp_chinese:
             FLEET.title:17 "舰队 §H${'$'}FLEET${'$'}§! # [GetName]" # title
             FLEET-desc: "Line 1\n\"Line 2\" C:\\Fleet"
             FLEET_QUOTE: "The "Main Fleet" is ready"
             FLEET_EMPTY:0 ""
        """.trimIndent().replace("\n", "\r\n"), "localisation/fleet_l_simp_chinese.yml")
        val lifted = ParaWeaveEngine.lift(original)
        val efdf = text(lifted)
        assertEquals("fleet.yml.efdf", lifted.outputName)
        assertTrue("&loc = \"simp_chinese\"" in efdf)
        assertTrue("# Fleet help" in efdf && "# title" in efdf)
        val compiled = ParaWeaveEngine.compile(source(efdf, requireNotNull(lifted.outputName)))
        assertEquals("fleet_l_simp_chinese.yml", compiled.outputName)
        assertEquals("\uFEFF" + """
            l_simp_chinese:
             FLEET.title: "舰队 §H${'$'}FLEET${'$'}§! # [GetName]"
             FLEET-desc: "Line 1\n\"Line 2\" C:\\Fleet"
             FLEET_QUOTE: "The \"Main Fleet\" is ready"
             FLEET_EMPTY: ""
        """.trimIndent() + "\n", text(compiled))
    }

    @Test
    fun rejectsLocalizationThatCannotBeRepresentedInOneEfdfFile() {
        val cases = listOf(
            "KEY: \"text\"" to "language header",
            "l_english:\n KEY: plain YAML" to "localization entry",
            "l_english:\n KEY: \"one\"\n KEY: \"two\"" to "Duplicate HOI4 localization key",
            "l_english:\n KEY: \"one\"\nl_french:\n KEY: \"deux\"" to "one HOI4 localization language",
        )
        for ((contents, message) in cases) {
            val result = ParaWeaveEngine.lift(source(contents, "invalid.yml"))
            assertFalse(result.successful)
            assertTrue(message in result.diagnostics.single().message)
        }
    }

    @Test
    fun outputMetadataIsReadWithoutTokenizingAnIncompleteBody() {
        val header = """&loc = "simp_chinese" &output_name = "frontier" """
        for (body in listOf("&", "&define = {\n&", "&define = {}\n&\n# comment", "\"unfinished")) {
            val source = source("\uFEFF# metadata\n{\n$header\n$body", "localisation/sources.yml.efdf")
            val output = ParaWeaveEngine.readOutputFile(source)
            assertEquals("frontier_l_simp_chinese.yml", output.name, body)
            assertTrue(output.diagnostics.isEmpty(), body)
            assertFalse(ParaWeaveEngine.compile(source).successful, body)
        }
        val base = ParaWeaveEngine.resolveModifierInput(source("&modifier_file = \"base.gui\"\n&"))
        assertEquals("base.gui", base.path?.fileName?.toString())
        assertTrue(base.diagnostics.isEmpty())

        val invalid = ParaWeaveEngine.readOutputFile(source("&loc = \"english\" &output_name = \"", "sources.yml.efdf"))
        assertNull(invalid.name)
        assertEquals("Unclosed string", invalid.diagnostics.single().message)
    }

    @Test
    fun metadataMustPrecedeDefinitionsImportsAndFields() {
        for (body in listOf("&define = {}", "&import = []", "name = \"main\"")) {
            for (directive in listOf("&loc", "&output_name", "&modifier_file")) {
                val input = source("$body $directive = \"english\"", "sources.yml.efdf")
                assertTrue("data file header" in ParaWeaveEngine.validateSyntax(input).single().message)
            }
        }
    }

    @Test
    fun localizationValidatesFinalUniqueTargetsAfterFiltering() {
        val body = """&loc = "english" title = "Sample" &unique = [title]"""
        val invalid = ParaWeaveEngine.compile(source(body, "sample.yml.efdf"))
        assertEquals("The '&unique' target 'title' must be an array", invalid.diagnostics.single().message)
        val removed = ParaWeaveEngine.compile(source("$body &delete = [title]", "sample.yml.efdf"))
        assertEquals("\uFEFFl_english:\n", text(removed))
    }

    @Test
    fun importsFullMembersFromMultipleFilesUsingTheSharedPathAliases() {
        val root = Path.of("test-get-object").toAbsolutePath()
        val files = mapOf(
            "shell.txt" to "technologies = { untouched = yes }",
            "artillery.txt" to "technologies = { @local = 1 antiair6 = { pos = @local keep = yes } another = {} }",
            "radar.txt" to "technologies = { \"radar::slot\" = { range = 10 } }",
        )
        val options = CompileOptions(pathAliases = mapOf("upstream" to root), readFile = { files.getValue(it.fileName.toString()) })
        val caller = source("""
            &modifier_file = "!{upstream}/shell.txt"
            technologies = {
                &get_object = {
                    file = "!{upstream}/artillery.txt"
                    path = technologies::antiair6
                    with = { cost = 2 }
                }
                &get_object = { file = "!{upstream}/radar.txt" path = technologies::"radar::slot" rename = local_radar }
            }
        """)
        val compiled = ParaWeaveEngine.compile(caller, options = options)
        assertEquals(
            "technologies = {\n    untouched = yes\n    antiair6 = {\n        pos = @local\n        keep = yes\n        cost = 2\n    }\n    local_radar = {\n        range = 10\n    }\n}\n",
            text(compiled),
        )
        assertEquals(files.keys.map { root.resolve(it) }.toSet(), compiled.modifierInputs)
    }

    @Test
    fun importsEfdfSyntaxWithoutExpandingSourceReferencesOrFollowingGeneratedPaths() {
        val original = """
            &import = ["source_only"]
            set = { named%first = { rank = @shared::level } }
        """.trimIndent()
        val options = CompileOptions(readFile = { original })
        val refs = listOf(source("&export = \"shared\" &define = { level() = 3 }", "shared.ref.efdf"))
        val input = source("""
            &import = ["shared"]
            &repeat = {
                items = [{ suffix = first }]
                template = {
                    &get_object = { file = "original.efdf" path = set::named%${'$'}{suffix} with = { added = yes } }
                }
            }
        """)
        assertEquals("named = {\n    rank = 3\n    added = yes\n}\n", text(ParaWeaveEngine.compile(input, refs, options)))
        val invalid = source("&get_object = { file = \"original.efdf\" path = set::missing }")
        assertTrue("not found" in ParaWeaveEngine.compile(invalid, options = options).diagnostics.single().message)
        val loop = source("root = { &get_object = { file = \"fixture.efdf\" path = root } }")
        assertTrue("Cyclic '&get_object'" in ParaWeaveEngine.compile(loop).diagnostics.single().message)
    }

    @Test
    fun getObjectAllSelectsDirectObjectMembersByAnyMemberType() {
        val original = """
            title = test values = [x] other = { x }
            a = { allowed = {} icon = a tags = [x] marker }
            b = { allowed = yes icon = b tags = (x) marker }
            c = { allowed = {} icon = c tags = [x] marker blocked = no }
            d = { nested = { allowed = {} icon = d tags = [x] marker } }
        """.trimIndent()
        val options = CompileOptions(readFile = { original })
        val input = source("""
            &get_object_all = {
                file = "base.txt"
                filter = { require = [allowed icon tags marker] exclude = [blocked] }
                with = { cost = 2 }
            }
        """)
        val output = text(ParaWeaveEngine.compile(input, options = options))
        assertTrue(output.startsWith("a = {") && "\nb = {" in output)
        assertEquals(2, Regex("cost = 2").findAll(output).count())
        assertEquals(listOf("a = {", "b = {"), output.lineSequence().filter { it.isNotEmpty() && it.first() != ' ' && it != "}" }.toList())

        val nestedOptions = CompileOptions(readFile = { "pack = { $original }" })
        val nested = source("""&get_object_all = { file = "base.txt" path = pack filter = { require = [allowed] } }""")
        assertTrue("c = {" in text(ParaWeaveEngine.compile(nested, options = nestedOptions)))
        val empty = source("""&get_object_all = { file = "base.txt" filter = { require = [missing] } }""")
        assertEquals("", text(ParaWeaveEngine.compile(empty, options = options)))
    }

    @Test
    fun getObjectAllReadsExplicitEfdfObjectsAndEvaluatesTheirBodiesInTheCaller() {
        val options = CompileOptions(readFile = { """
            scalar = yes array = []
            item_${'$'}{id} = { allowed = {} rank = @rank }
            skip = { blocked = true }
            &repeat = { items = [] template = { generated = {} } }
        """.trimIndent() })
        val caller = source("""
            &define = { rank = 3 }
            &repeat = { items = [{ id = a } { id = b }] template = {
                &get_object_all = { file = "source.efdf" filter = { require = [allowed] } with = { added = yes } }
            } }
        """)
        val output = text(ParaWeaveEngine.compile(caller, options = options))
        assertTrue("item_a = {" in output && "item_b = {" in output)
        assertEquals(2, Regex("rank = 3").findAll(output).count())
        assertFalse("generated =" in output || "skip =" in output || "scalar =" in output)
    }

    @Test
    fun modifierObjectQueriesUseTheLoadedBaseAndUpdateSameLevelObjectsInPlace() {
        val options = CompileOptions(readFile = { """
            pack = { a = { allowed = {} width = 1 tags = [old] } b = { allowed = {} width = 2 } c = { allowed = {} } d = { allowed = {} } }
        """.trimIndent() })
        val overlay = source("""
            &modifier_file = "base.txt"
            pack = {
                a = { width = 9 tags += [first] }
                b = &delete
                c = no
                added = { allowed = {} }
                &get_object_all = { path = pack filter = { require = [allowed] } with = { enabled = yes } }
                &get_object = { path = pack::a with = { tags += [second] } }
                &get_object_all = { file = "base.txt" path = pack with = { marker = yes } }
            }
            copies = { &get_object_all = { path = pack with = { copied = yes } } }
            &get_object = { path = pack::a rename = copy_a }
        """)
        val output = text(ParaWeaveEngine.compile(overlay, options = options))
        val pack = output.substringBefore("\ncopies =")
        assertTrue("width = 9" in pack && "tags = [old first second]" in pack)
        assertTrue("\n    b = {" in pack && "\n    c = {" in pack)
        assertEquals(4, Regex("enabled = yes").findAll(pack).count())
        assertEquals(4, Regex("marker = yes").findAll(pack).count())
        assertEquals(4, Regex("copied = yes").findAll(output).count())
        assertTrue("copy_a = {" in output && "width = 1" in output)

        val efdfBase = CompileOptions(readFile = { "&repeat = { items = [{ id = a } { id = b }] template = { item_${'$'}{id} = { rank = 1 } } }" })
        val root = source("""&modifier_file = "base.efdf" item_a = { rank = 9 } &get_object_all = { with = { added = yes } }""")
        val rootOutput = text(ParaWeaveEngine.compile(root, options = efdfBase))
        assertTrue("item_a = {\n    rank = 9" in rootOutput)
        assertEquals(2, Regex("added = yes").findAll(rootOutput).count())
    }

    @Test
    fun modifierObjectQueriesFollowSequentialReplaceAndDeleteRules() {
        val options = CompileOptions(readFile = { "a = { width = 1 } b = { width = 2 }" })
        fun compile(body: String) = text(ParaWeaveEngine.compile(source("&modifier_file = \"base.txt\" $body"), options = options))

        val restored = compile("a = &delete b = no &get_object_all = {}")
        assertEquals("a = {\n    width = 1\n}\nb = {\n    width = 2\n}\n", restored)
        val single = compile("a = &delete &get_object = { path = a with = { width = 9 } } a: existing = { active = yes }")
        assertTrue("a = {\n    width = 9\n    active = yes" in single)
        assertFalse("a =" in compile("&get_object_all = {} a = &delete"))
        assertEquals(restored, compile("&replace = true &get_object_all = {}"))
        assertEquals("", compile("&get_object_all = {} &replace = true"))
        assertFalse("a =" in compile("&delete = [a] &get_object_all = {}"))
        assertFalse("b =" in compile("&keep = [a] &get_object_all = {}"))
        assertEquals(restored, compile("a = &delete &use = { &get_object = { path = a } }"))
        assertTrue("width = 7" in compile("a = { width = 7 } &get_object = { path = a }"))
    }

    @Test
    fun getObjectAllValidatesSourcePathAndItsOwnMembers() {
        for ((code, message) in listOf(
            "&get_object_all = {}" to "requires a 'file' member",
            "&get_object = { file = \"base.txt\" }" to "requires a 'path' member",
            "&get_object_all = { file = \"base.txt\" rename = x }" to "does not support 'rename'",
            "&get_object = { file = \"base.txt\" path = x filter = {} }" to "does not support 'filter'",
            "&get_object_all = { file = \"base.txt\" filter = { invalid = [] } }" to "Unknown 'filter' member",
            "&get_object_all = { file = \"base.txt\" filter = { require = [] require = [] } }" to "Duplicate 'filter' member",
        )) {
            assertTrue(message in ParaWeaveEngine.validateSyntax(source(code)).single().message, code)
        }
        val scalarPath = source("""&get_object_all = { file = "base.txt" path = scalar }""")
        assertTrue("is not an object" in ParaWeaveEngine.compile(scalarPath, options = CompileOptions(readFile = { "scalar = yes" })).diagnostics.single().message)
    }
}

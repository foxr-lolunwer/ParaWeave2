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
            &define: { width() = 21 }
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
        assertTrue("&bare: {" in lifted)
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
    fun patchMatchesNamedControlsAndPreservesOtherProperties() {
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
            guiTypes = {
                buttonType%close = {
                    position = { x = 240 }
                    list += (fresh new)
                    style = { &replace: true clean = yes }
                    tooltip = &delete
                }
            }
        """)

        val forced = setOf("buttonType")
        assertTrue("buttonType%close" in text(ParaWeaveEngine.lift(original, forced)))
        val patched = text(ParaWeaveEngine.patch(original, overlay, forceVirtualKeys = forced))
        assertTrue("x = 240" in patched)
        assertTrue("y = 30" in patched)
        assertTrue("name = \"close\"" in patched)
        assertTrue("clean = yes" in patched)
        assertTrue("list = { old fresh new }" in patched)
        assertFalse("obsolete" in patched)
        assertFalse("preserve" in patched)
        assertFalse("tooltip" in patched)

        val reordered = source(original.text.replace("guiTypes = {", "guiTypes = { buttonType = { name = open }"))
        val reorderedPatch = text(ParaWeaveEngine.patch(reordered, overlay, forceVirtualKeys = forced))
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
            &use: { button%old = generated button%new = kept }
            &delete: [button%old]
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
            &export: "ship_templates"
            &define: {
                local() = 4
                entry(id) = { modifier%${'$'}{id} = { factor = @local tag = f"${'$'}{id}" } }
            }
        """, "ship_templates.ref.efdf")

        val efdf = source("""
            &import: ["ship_templates"]
            group = {
                &define: { local() = yes }
                inner = { enabled = @local }
                &repeat: {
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
        assertFalse(ParaWeaveEngine.compile(source("box = { &define: { hidden() = 1 } } other = @hidden")).successful)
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
            &use: { before = no &replace: true after = yes }
            &repeat: {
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
    fun arraysAreTypedAndCanExtendAnEmptyNativeBlock() {
        val compiled = text(ParaWeaveEngine.compile(source("mount = () mount += (1 2) mount += ()")))
        assertEquals("mount = { 1 2 }\n", compiled)
        assertFalse(ParaWeaveEngine.compile(source("mount = {} mount += (3)")).successful)
        assertFalse(ParaWeaveEngine.compile(source("mount = () mount += {}")).successful)
        assertEquals(
            "mount = { 3 }\n",
            text(ParaWeaveEngine.patch(source("mount = {}"), source("mount += (3)"))),
        )
    }

    @Test
    fun bracketArraysCanDriveGenerationAlongsidePdxArrays() {
        val compiled = text(ParaWeaveEngine.compile(source("""
            &define: { rows() = [{ id = first } { id = second }] }
            &use: [{ ready = yes } { active = yes }]
            &repeat: {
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
            &define: {
                make(id, entries, label) = {
                    ${'$'}{id}_entry = ${'$'}{entries}
                    animation%${'$'}{id} = f"start_${'$'}{id}"
                    quoted = ${'$'}{label}
                    raw = 100%
                    "literal%name" = yes
                }
            }
            &use: @make(id = idle, entries = (1 2), label = "two words")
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
            "&define = { entry = 1 }" to "signature",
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
    fun objectInsertionWarningsDoNotPreventOrdinaryCompilation() {
        val input = source("""
            badge = { &after = ${'$'}{unbound} id = 1 }
            hint = { &before = missing id = 2 }
        """)
        val result = ParaWeaveEngine.compile(input)
        assertEquals("badge = {\n    id = 1\n}\nhint = {\n    id = 2\n}\n", text(result))
        assertEquals(2, result.diagnostics.size)
        assertEquals(result.diagnostics, ParaWeaveEngine.validateSyntax(input))
        assertTrue(result.diagnostics.all { it.severity == DiagnosticSeverity.WARNING && "&modifier_file" in it.message })
        val batch = ParaWeaveEngine.compileAll(listOf(input))
        assertEquals(result, batch.files.single())
    }

    @Test
    fun objectInsertionRejectsInvalidPlacementsAtTheirDirective() {
        val options = CompileOptions(readFile = { "item = { name = repeated } item = { name = repeated } anchor = {} scalar = 1" })
        val cases = listOf(
            "new = { &before = missing }" to "missing or deleted",
            "new = { &after = anchor } &delete = [anchor]" to "missing or deleted",
            "new = { &before = item%repeated }" to "Ambiguous insertion anchor",
            "new = { &before = scalar }" to "must be an object",
            "anchor = { &before = item%repeated_1 }" to "Only new objects",
            "new = { &before = other } other = { &after = new }" to "Cyclic object insertion",
            "new = { &before = anchor &after = anchor }" to "only one",
            "list = [{ &before = anchor }]" to "belongs inside a keyed object",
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
            &import = ["unavailable"]
            &modifier_file = "!{vanilla}/interface/original.gui"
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
            val input = source("block = { excluded = yes &$directive = [] &bare: { id = retained } }")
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
        assertFalse(ParaWeaveEngine.lift(source("l_english:\n k: \"x\"", "demo.yml")).successful)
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
}

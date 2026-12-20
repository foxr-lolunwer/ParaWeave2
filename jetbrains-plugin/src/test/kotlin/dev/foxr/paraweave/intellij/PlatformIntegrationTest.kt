package dev.foxr.paraweave.intellij

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.editorActions.SmartBackspaceMode
import com.intellij.codeInsight.hints.declarative.impl.inlayRenderer.DeclarativeInlayRenderer
import com.intellij.codeInsight.hints.declarative.impl.views.TextInlayPresentationEntry
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.components.service
import com.intellij.ide.FileIconProvider
import com.intellij.ide.IconProvider
import com.intellij.ide.projectView.ProjectViewSettings
import com.intellij.ide.projectView.TreeStructureProvider
import com.intellij.ide.projectView.impl.nodes.PsiDirectoryNode
import com.intellij.ide.projectView.impl.nodes.PsiFileNode
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.lang.parameterInfo.CreateParameterInfoContext
import com.intellij.lang.parameterInfo.LanguageParameterInfo
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import dev.foxr.paraweave.intellij.insight.EfdfDeclaration
import dev.foxr.paraweave.intellij.insight.EfdfMacroDocumentation
import dev.foxr.paraweave.intellij.insight.EfdfMacroParameterInfo
import dev.foxr.paraweave.intellij.insight.MacroSymbol
import java.lang.reflect.Proxy
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.WritingAccessProvider
import com.intellij.util.IncorrectOperationException
import dev.foxr.paraweave.intellij.editor.EfdfCommenter
import dev.foxr.paraweave.intellij.lang.EfdfFile
import dev.foxr.paraweave.intellij.lang.EfdfLanguage
import dev.foxr.paraweave.intellij.preview.CompilationFiles
import dev.foxr.paraweave.intellij.preview.CompilationOutput
import dev.foxr.paraweave.intellij.preview.EditorPreviews
import dev.foxr.paraweave.intellij.preview.PreviewKind
import dev.foxr.paraweave.intellij.preview.ReferenceList
import dev.foxr.paraweave.intellij.preview.ReferenceSetting
import dev.foxr.paraweave.intellij.preview.ReferenceSettings
import dev.foxr.paraweave.intellij.preview.canCompilePath
import dev.foxr.paraweave.intellij.preview.chooserStart
import dev.foxr.paraweave.intellij.preview.createEfdfFile
import dev.foxr.paraweave.intellij.preview.efdfFileName
import dev.foxr.paraweave.intellij.preview.isPreviewPath
import dev.foxr.paraweave.intellij.preview.liftFile
import dev.foxr.paraweave.intellij.preview.liftablePath
import dev.foxr.paraweave.intellij.preview.newReferenceTemplate
import dev.foxr.paraweave.intellij.preview.projectRoot
import dev.foxr.paraweave.intellij.preview.previewMessage
import dev.foxr.paraweave.intellij.projectview.EfdfNestingProvider
import dev.foxr.paraweave.intellij.projectview.EfdfFileIconProvider
import dev.foxr.paraweave.intellij.projectview.EfdfIconKind
import dev.foxr.paraweave.intellij.projectview.EfdfPsiFileIconProvider
import dev.foxr.paraweave.project.EditorFolding
import dev.foxr.paraweave2.ParaWeaveEngine
import dev.foxr.paraweave2.Diagnostic
import dev.foxr.paraweave2.SourceFile
import java.awt.event.MouseEvent
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.ScrollPaneConstants

class PlatformIntegrationTest : BasePlatformTestCase() {
    fun testCompilationCannotPublishOverSourceOrConfiguredInputs() {
        val root = Files.createTempDirectory("paraweave-protected-inputs-")
        try {
            val compiler = CompilationFiles(root, emptyMap())
            val data = root.resolve("source.txt.efdf")
            val otherSource = Files.writeString(root.resolve("other.efdf"), "source = yes")
            val table = Files.writeString(root.resolve("game.paths.efdf"), "")
            val generated = dev.foxr.paraweave2.EngineResult("output = yes", outputName = "other.efdf")
            assertThrows(IOException::class.java) { compiler.publish(data, generated, emptySet()) }
            assertThrows(IOException::class.java) {
                compiler.publish(data, generated.copy(outputName = table.fileName.toString()), setOf(table))
            }
            assertThrows(IOException::class.java) {
                compiler.publish(data, generated.copy(outputName = data.fileName.toString()), emptySet())
            }
            assertEquals("source = yes", Files.readString(otherSource))
            assertEquals("", Files.readString(table))
            val output = compiler.publish(data, generated.copy(outputName = "source.txt"), emptySet())
            assertEquals("output = yes", Files.readString(output))

            val source = SourceFile(data.toString(), "&output_name = \"RAJ_GOE_organization \"\noutput = yes")
            val result = ParaWeaveEngine.compile(source, options = compiler.options)
            assertTrue(result.successful)
            val spaced = compiler.publish(data, result, emptySet())
            assertEquals("RAJ_GOE_organization .txt", spaced.fileName.toString())
            assertEquals("output = yes\n", Files.readString(spaced))
        } finally {
            FileUtil.delete(root.toFile())
        }
    }

    fun testSignedMacrosResolveAndFindUsagesAcrossEnabledReferences() {
        val directory = Files.createTempDirectory("paraweave-signed-references-")
        val settings = project.service<ReferenceSettings>()
        val previous = settings.snapshot()
        val folder = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory))
        try {
            PsiTestUtil.addContentRoot(module, folder)
            fun file(name: String, contents: String): EfdfFile {
                val path = Files.writeString(directory.resolve(name), contents)
                val virtualFile = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
                return requireNotNull(PsiManager.getInstance(project).findFile(virtualFile) as? EfdfFile)
            }
            val reference = file("ship.ref.efdf", """
                &export = "ships"
                &define = {
                    build(id, cost = 7) = { name = f"Ship ${'$'}{id}" price = ${'$'}{cost} }
                }
            """.trimIndent())
            val source = file("main.txt.efdf", """
                &import = ["\u0073hips"]
                ship = @ships::build(id = scout)
                unrelated = { &define = { build = 3 } value = @build }
            """.trimIndent())
            settings.replace(listOf(ReferenceSetting(reference.virtualFile.path)))
            myFixture.configureFromExistingVirtualFile(source.virtualFile)

            val call = source.text.indexOf("::build") + 2
            val declaration = source.findReferenceAt(call)?.resolve() as? EfdfDeclaration
            assertNotNull("The configured reference must resolve back to its PSI declaration", declaration)
            assertEquals("build", declaration!!.name)
            assertEquals(reference, declaration.containingFile)

            val searchScope = GlobalSearchScope.projectScope(project)
            val macroUsages = ReferencesSearch.search(declaration, searchScope).findAll()
            assertEquals(listOf("build"), macroUsages.map { it.rangeInElement.substring(it.element.text) })

            val argument = source.findReferenceAt(source.text.indexOf("id = scout"))
            val parameter = argument?.resolve() as? EfdfDeclaration
            assertEquals("id", parameter?.name)
            assertEquals(reference, parameter?.containingFile)
            val parameterUsages = ReferencesSearch.search(requireNotNull(parameter), searchScope).findAll()
            assertEquals(setOf("Ship ${'$'}{id}", "id"), parameterUsages.map {
                if (it.element.text.startsWith("f\"")) it.element.text.drop(2).dropLast(1) else it.element.text
            }.toSet())

            val local = source.findReferenceAt(source.text.indexOf("@build") + 1)?.resolve()
            assertEquals(source, local?.containingFile)
            val docs = DocumentationTargetProvider.EP_NAME.findExtensionOrFail(EfdfMacroDocumentation::class.java)
            val target = docs.documentationTargets(source, source.text.indexOf("@ships") + 1).single()
            val html = requireNotNull(target.createPointer().dereference()?.computeDocumentationHint())
            assertTrue(html.contains("build(id, cost = 7)"))
            assertTrue(html.contains("ship.ref.efdf:3"))
            assertTrue(html.contains("price = ${'$'}{cost}"))
            settings.replace(listOf(ReferenceSetting(reference.virtualFile.path, false)))
            assertNull(source.findReferenceAt(call)?.resolve())
            assertEmpty(docs.documentationTargets(source, call))

            myFixture.configureByText("main.txt.efdf", "&import = [\"ships\"]\nship = @ships::bu<caret>")
            myFixture.completeBasic()
            myFixture.checkResult("&import = [\"ships\"]\nship = @ships::bu<caret>")
            settings.replace(listOf(ReferenceSetting(reference.virtualFile.path)))
            myFixture.completeBasic()
            myFixture.checkResult("&import = [\"ships\"]\nship = @ships::build(<caret>)")

            myFixture.configureByText("main.txt.efdf", "&import = [\"ships\"]\nship = @shi<caret>")
            myFixture.completeBasic()
            myFixture.checkResult("&import = [\"ships\"]\nship = @ships::<caret>")
        } finally {
            settings.replace(previous)
            FileUtil.delete(directory.toFile())
        }
    }

    fun testMacroCompletionUsesTheClosestDeclarationAndPreservesParentheses() {
        val setup = "&define = { build(outer) = yes hidden = no }\n"
        val nested = "group = { &define = { build(inner = 2) = 3 } value = @"
        myFixture.configureByText("ship.txt.efdf", "$setup${nested}bui<caret> }")
        myFixture.completeBasic()
        myFixture.checkResult("$setup${nested}build<caret> }")

        myFixture.configureByText("ship.txt.efdf", "${setup}value = @bui<caret>(scout)")
        myFixture.completeBasic()
        myFixture.checkResult("${setup}value = @build(<caret>scout)")

        myFixture.configureByText("ship.txt.efdf", "${setup}value = \"@bui<caret>\"")
        myFixture.completeBasic()
        myFixture.checkResult("${setup}value = \"@bui<caret>\"")
        assertFalse("build" in myFixture.lookupElementStrings.orEmpty())
    }

    fun testDirectiveFieldCompletionOffersOnlyDirectUnassignedFields() {
        myFixture.configureByText("ship.txt.efdf", "&repeat = { items = [] te<caret> }")
        myFixture.completeBasic()
        myFixture.checkResult("&repeat = { items = [] template = {<caret>} }")

        myFixture.configureByText("ship.txt.efdf", "&get_object = { file = \"!{vanilla}/a.txt\" path = root :: ship%a <caret> }")
        myFixture.completeBasic()
        val choices = myFixture.lookupElementStrings.orEmpty()
        assertContainsElements(choices, "rename", "with")
        assertFalse("file" in choices || "path" in choices)

        for (text in listOf("&repeat = { template = { it<caret> } }", "&repeat = { template = it<caret> }",
            "&repeat = { # it<caret>\n }", "&get_object = { path = root::wi<caret> }")) {
            myFixture.configureByText("ship.txt.efdf", text)
            myFixture.completeBasic()
            myFixture.checkResult(text)
            assertFalse(myFixture.lookupElementStrings.orEmpty().any { it in listOf("items", "with") })
        }

        myFixture.configureByText("ship.txt.efdf", "&get_object = { fi<caret> = \"a.txt\" }")
        myFixture.completeBasic()
        myFixture.checkResult("&get_object = { file<caret> = \"a.txt\" }")

        myFixture.configureByText("ship.txt.efdf", "&get_object_all = { path = root::ship <caret> }")
        myFixture.completeBasic()
        assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "file", "filter", "with")
        assertFalse(myFixture.lookupElementStrings.orEmpty().any { it == "rename" || it == "path" })

        myFixture.configureByText("ship.txt.efdf", "&get_object_all = { filter = { require = [allowed] ex<caret> } }")
        myFixture.completeBasic()
        myFixture.checkResult("&get_object_all = { filter = { require = [allowed] exclude = [<caret>] } }")

        myFixture.configureByText("ship.txt.efdf", "&get_object_all = { with = { req<caret> } }")
        myFixture.completeBasic()
        assertFalse("require" in myFixture.lookupElementStrings.orEmpty())
    }

    fun testEfdfFileIconsAreAvailableToVirtualFilesAndPsi() {
        val files = mapOf(
            "fleet.gui.efdf" to EfdfIconKind.GUI, "fleet.gfx.efdf" to EfdfIconKind.GFX,
            "fleet.txt.efdf" to EfdfIconKind.TXT, "locale.yml.efdf" to EfdfIconKind.YML,
            "fleet.ref.efdf" to EfdfIconKind.REF, "fleet.mod.efdf" to EfdfIconKind.MOD,
            "fleet.paths.efdf" to EfdfIconKind.PATHS, "fleet.efdf" to EfdfIconKind.GENERIC,
        )
        val vfs = FileIconProvider.EP_NAME.findExtensionOrFail(EfdfFileIconProvider::class.java)
        val psi = IconProvider.EXTENSION_POINT_NAME.findExtensionOrFail(EfdfPsiFileIconProvider::class.java)
        for ((name, kind) in files) {
            val file = myFixture.addFileToProject(name, "&")
            val icon = requireNotNull(vfs.getIcon(file.virtualFile, 0, project))
            assertSame(name, kind.icon, icon)
            assertSame(name, icon, psi.getIcon(file, 0))
            assertEquals(16, icon.iconWidth)
            assertEquals(16, icon.iconHeight)
        }
        val plain = myFixture.addFileToProject("fleet.txt", "")
        assertNull(vfs.getIcon(plain.virtualFile, 0, project))
        assertNull(psi.getIcon(plain, 0))
    }

    fun testSignedMacroParameterInfoAndNameCompletion() {
        val file = myFixture.configureByText("ship.txt.efdf", """
            &define = { build(id, cost = 7) = { name = ${'$'}{id} price = ${'$'}{cost} } }
            ship = @build(scout, co<caret>)
        """.trimIndent())
        var shown: MacroSymbol? = null
        val handler = LanguageParameterInfo.INSTANCE.allForLanguage(EfdfLanguage).filterIsInstance<EfdfMacroParameterInfo>().single()
        val context = Proxy.newProxyInstance(
            CreateParameterInfoContext::class.java.classLoader,
            arrayOf(CreateParameterInfoContext::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getFile" -> file
                "getOffset" -> myFixture.caretOffset
                "setItemsToShow" -> { shown = (args[0] as Array<*>).single() as MacroSymbol; null }
                else -> error("Unexpected parameter info operation: ${method.name}")
            }
        } as CreateParameterInfoContext
        assertNotNull(handler.findElementForParameterInfo(context))
        assertEquals(listOf("id", "cost = 7"), shown?.parameters?.map { it.label })

        myFixture.completeBasic()
        assertEquals("ship = @build(scout, cost = )", myFixture.editor.document.text.substringAfterLast('\n'))

        myFixture.configureByText("ship.txt.efdf", """
            &define = { build(id, cost = 7, role = escort) = { name = ${'$'}{id} price = ${'$'}{cost} role = ${'$'}{role} } }
            ship = @build(scout, <caret>)
        """.trimIndent())
        myFixture.completeBasic()
        val suggestions = myFixture.lookupElementStrings.orEmpty()
        assertContainsElements(suggestions, "cost", "role")
        assertFalse("id" in suggestions)
    }

    fun testRepeatIndexShadowsTheSameNamedFormalOnlyInItsTemplate() {
        val file = myFixture.configureByText("items.txt.efdf", """
            &define = {
                build(index) = {
                    value = ${'$'}{index}
                    &repeat = { items = [{ id = a }] template = { item = ${'$'}{index} } }
                }
            }
        """.trimIndent())
        val outside = file.text.indexOf("index", file.text.indexOf("value ="))
        val inside = file.text.indexOf("index", file.text.indexOf("item ="))
        assertEquals("index", (file.findReferenceAt(outside)?.resolve() as? EfdfDeclaration)?.name)
        assertNull(file.findReferenceAt(inside)?.resolve())
    }

    fun testInlineParameterHintsOnlyLabelPositionalArguments() {
        val file = myFixture.configureByText("ship.txt.efdf", """
            &define = { build(id, cost = 7, role = escort) = {} value = 12 }
            ship = @build(scout, @value, role = patrol)
            named = @build(id = carrier, cost = 5)
            nested = { &define = { build(alias) = {} } ship = @build(needle) }
            unknown = @missing(sample)
        """.trimIndent())
        myFixture.doHighlighting()
        val actual = myFixture.editor.inlayModel
            .getInlineElementsInRange(0, file.textLength, DeclarativeInlayRenderer::class.java)
            .map { inlay ->
                val entries = inlay.renderer.presentationList.getEntries()
                inlay.offset to (entries.single() as TextInlayPresentationEntry).text
            }
        assertEquals(listOf(
            file.text.indexOf("scout") to "id:",
            file.text.indexOf("@value") to "cost:",
            file.text.indexOf("needle") to "alias:",
        ), actual)
    }

    fun testSmartBackspaceSeparatesIndentedEfdfEntries() {
        val settings = CodeInsightSettings.getInstance()
        val previousMode = settings.backspaceMode
        try {
            settings.backspaceMode = SmartBackspaceMode.AUTOINDENT
            myFixture.configureByText("example.efdf", """
                early_transport_plane = {
                        &replace = true
                        &use = @common_data::ban_tech
                    }
            """.trimIndent())
            val editor = myFixture.editor
            val document = editor.document
            for (entry in listOf("&replace", "&use", "}")) {
                editor.caretModel.moveToOffset(document.text.indexOf(entry))
                val linesBefore = document.lineCount
                // Extra indentation can take one Backspace before the platform joins the lines.
                repeat(2) {
                    if (document.lineCount == linesBefore) {
                        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
                    }
                }
                assertEquals("Backspace should join the line at " + entry, linesBefore - 1, document.lineCount)
            }
            assertEquals(
                "early_transport_plane = { &replace = true &use = @common_data::ban_tech }",
                document.text,
            )
        } finally {
            settings.backspaceMode = previousMode
        }
    }

    fun testDeletingEfdfLineBreakKeepsAdjacentEntriesSeparated() {
        myFixture.configureByText("example.efdf", "a = one\n<caret>b = two")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
        assertEquals("a = one b = two", myFixture.editor.document.text)
        myFixture.checkResult("a = one <caret>b = two")
        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertEquals("a = one\nb = two", myFixture.editor.document.text)

        myFixture.configureByText("example.efdf", "a = one<caret>\nb = two")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
        myFixture.checkResult("a = one<caret> b = two")

        myFixture.configureByText("example.efdf", "a = one<selection>\n    </selection>b = two")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
        myFixture.checkResult("a = one b = two")

        myFixture.configureByText("example.efdf", "a = one <caret>\nb = two")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
        myFixture.checkResult("a = one <caret>b = two")

        myFixture.configureByText("example.efdf", "a = one<caret>\nb = two\nc = three<caret>\nd = four")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
        myFixture.checkResult("a = one<caret> b = two\nc = three<caret> d = four")
    }

    fun testJoinLinesKeepsEfdfEntriesSeparatedAndPlainTextDeleteIsUnaffected() {
        myFixture.configureByText("example.efdf", "a = one<caret>\nb = two")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_JOIN_LINES)
        myFixture.checkResult("a = one b = two")

        myFixture.configureByText("example.txt", "one<caret>\ntwo")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
        myFixture.checkResult("one<caret>two")
    }

    fun testUpdatedLanguageAndRegions() {
        val source = """
            #region Fleet
            &modifier_file = "original.txt"
            fleet%main = {
            models = (1 2)
            names = ["One" "Two"]
            }
            #endregion
        """.trimIndent()
        val file = myFixture.configureByText("fleet.txt.efdf", source)
        assertInstanceOf(file, EfdfFile::class.java)
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
        assertTrue(EditorFolding.regions(source).any { it.placeholder == "Fleet" })
        assertEquals("#", EfdfCommenter().getLineCommentPrefix())
        assertNull(EfdfCommenter().getBlockCommentPrefix())
        WriteCommandAction.runWriteCommandAction(project) {
            CodeStyleManager.getInstance(project).reformat(file)
        }
        assertTrue(file.text.lines().any { it.startsWith("    models") })
    }

    fun testReportsColonAssignmentsAndDoesNotIndexTheirDefinitions() {
        val file = myFixture.configureByText("fleet.txt.efdf", "&define: { speed() = 7 } value = @speed")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any { it.description == "Use '=' for EFDF assignment" })
        val call = file.text.lastIndexOf("speed")
        assertNull(file.findReferenceAt(call)?.resolve())
    }

    fun testExistingMarkerCompletionInsertsAnAssignmentAndPreservesOperators() {
        val header = "&modifier_file = \"base.gui\"\n"
        myFixture.configureByText("patch.gui.efdf", "${header}guiTypes = { containerWindowType%main: ex<caret> }")
        myFixture.completeBasic()
        myFixture.checkResult("${header}guiTypes = { containerWindowType%main: existing = <caret> }")
        myFixture.configureByText("patch.gui.efdf", "${header}guiTypes = { containerWindowType%main: ex<caret> = {} }")
        myFixture.completeBasic()
        myFixture.checkResult("${header}guiTypes = { containerWindowType%main: existing<caret> = {} }")
        myFixture.configureByText("patch.gui.efdf", "${header}guiTypes = { categories: ex<caret> += [new] }")
        myFixture.completeBasic()
        myFixture.checkResult("${header}guiTypes = { categories: existing<caret> += [new] }")
        myFixture.configureByText("patch.gui.efdf", "guiTypes = { containerWindowType%main: ex<caret> }")
        myFixture.completeBasic()
        assertFalse("existing" in myFixture.lookupElementStrings.orEmpty())
    }

    fun testExistingTargetDiagnosticsUseTheUnsavedModifierBase() {
        val directory = Files.createTempDirectory("paraweave-existing-target-")
        val fs = LocalFileSystem.getInstance()
        try {
            val basePath = Files.writeString(directory.resolve("base.gui"), "guiTypes = { containerWindowType = { name = other width = 5 style = { color = red } } }")
            val overlayPath = Files.writeString(directory.resolve("patch.gui.efdf"), """
                &modifier_file = "base.gui"
                guiTypes = { containerWindowType%main = { width: existing = &delete } }
            """.trimIndent())
            val base = requireNotNull(fs.refreshAndFindFileByNioFile(basePath))
            val overlay = requireNotNull(fs.refreshAndFindFileByNioFile(overlayPath))
            myFixture.configureFromExistingVirtualFile(overlay)
            assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any {
                it.description?.contains("guiTypes::containerWindowType%main::width was not found") == true
            })
            val document = requireNotNull(FileDocumentManager.getInstance().getDocument(base))
            WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace("other", "main")) }
            com.intellij.codeInsight.daemon.DaemonCodeAnalyzer.getInstance(project).restart()
            assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))

            for ((operation, cause) in listOf("&replace = true" to "&replace = true", "width = &delete" to "= &delete")) {
                WriteCommandAction.runWriteCommandAction(project) {
                    myFixture.editor.document.setText("""
                        &modifier_file = "base.gui"
                        guiTypes = { containerWindowType%main = { $operation width: existing = 10 } }
                    """.trimIndent())
                }
                assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any {
                    val message = it.description.orEmpty()
                    "guiTypes::containerWindowType%main::width" in message && "after '$cause'" in message
                })
            }

            WriteCommandAction.runWriteCommandAction(project) {
                myFixture.editor.document.setText("""
                    &modifier_file = "base.gui"
                    guiTypes = { containerWindowType%main = {
                        style = &delete
                        &get_object = { path = guiTypes::containerWindowType%main::style }
                        style: existing = { color = blue }
                    } }
                """.trimIndent())
            }
            assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
        } finally {
            FileUtil.delete(directory.toFile())
        }
    }

    fun testDiscardedSyntaxAndReferenceDiagnostics() {
        myFixture.configureByText("fleet.txt.efdf", "&flag = { enabled = yes }")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any { it.description?.contains("Unknown directive") == true })
        myFixture.configureByText("fleet.ref.efdf", "&export = \"fleet\" &define = { names() = [\"One\"] }")
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
    }

    fun testParameterDefaultsHighlightAsEfdfWithoutExtraBraces() {
        myFixture.configureByText("fleet.txt.efdf", """
            amount_${'$'}{amount = 'low'} = {
                label = ${'$'}{label = "Low } tier"}
                description = f"Tier ${'$'}{tier = 1}"
            }
        """.trimIndent())
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))

        myFixture.configureByText("fleet.txt.efdf", "amount = ${'$'}{amount = low}")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any {
            it.description == "A parameter default requires a number, quoted text, or a literal array in '[]'"
        })
    }

    fun testArrayDefaultsAndRepeatIndexHighlightWithoutExtraBraces() {
        myFixture.configureByText("example.txt.efdf", """
            ai_will_do = {
                &repeat = {
                    items = ${'$'}{modifiers = [
                        { block = { label = "}" names = [naval (air)] } }
                        # a comment with an unmatched }
                    ]}
                    template = { modifier%${'$'}{index} = ${'$'}{block} }
                }
                categories = (naval naval)
                &unique = [categories]
            }
        """.trimIndent())
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
    }

    fun testReferenceStatusAndPreviewSnapshot() {
        val root = Path.of("test-plugin-files").toAbsolutePath()
        val base = root.resolve("base.txt")
        val reference = root.resolve("fleet.ref.efdf")
        val current = root.resolve("overlay.txt.efdf")
        val files = CompilationFiles(root, mapOf(
            base to "fleet = { x = 1 y = 20 }",
            reference to "&export = \"fleet\" &define = { width() = 40 }",
            current to """
                &modifier_file = "base.txt"
                &import = ["fleet"]
                fleet = { x = @fleet::width }
            """.trimIndent(),
        ))
        val rows = files.references(listOf(ReferenceSetting("fleet.ref.efdf"), ReferenceSetting("missing.ref.efdf")))
        assertTrue(rows.first().active)
        assertFalse(rows.last().active)
        assertNotNull(rows.last().issue)
        val preview = ParaWeaveEngine.compile(files.source(current), rows.filter { it.active }.mapNotNull { it.source }, files.options)
        assertTrue(preview.successful)
        assertTrue(preview.text.orEmpty().contains("x = 40"))
        assertTrue(preview.text.orEmpty().contains("y = 20"))
    }

    fun testPlacementCompletionAndStandaloneDiagnostics() {
        myFixture.configureByText("standalone.gui.efdf", "ui = { iconType%badge = { &bef<caret> } }")
        myFixture.completeBasic()
        assertTrue("&before" in myFixture.editor.document.text)

        myFixture.configureByText("standalone.gui.efdf", "ui = { iconType%badge = { &pos<caret> } }")
        myFixture.completeBasic()
        assertTrue("&position" in myFixture.editor.document.text)

        myFixture.configureByText("standalone.gui.efdf", "ui = { iconType%badge = { &position = fi<caret> } }")
        myFixture.completeBasic()
        assertTrue("&position = first" in myFixture.editor.document.text)

        val body = "ui = { name = main iconType%badge = { &after = name } iconType%hint = { &position = last } }"
        myFixture.configureByText("standalone.gui.efdf", body)
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.WARNING))
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))

        myFixture.configureByText("standalone.gui.efdf", "ui = { iconType%badge = { &position = middle } }")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any {
            it.description == "'&position' requires 'first' or 'last'"
        })
        myFixture.configureByText("standalone.gui.efdf", "ui = { iconType%badge = { &before = name &position = first } }")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any {
            it.description == "A keyed object can have only one placement directive"
        })

        val root = Path.of("test-placement-preview").toAbsolutePath()
        val current = root.resolve("overlay.txt.efdf")
        val files = CompilationFiles(root, mapOf(
            root.resolve("base.txt") to "org = { icon = old visible = { old = yes } }",
            current to """&modifier_file = "base.txt" &get_object_all = { with = { visible = { &position = first &replace = true always = no } } }""",
        ))
        val preview = ParaWeaveEngine.compile(files.source(current), options = files.options)
        assertTrue(preview.diagnostics.toString(), preview.successful)
        assertEquals("org = {\n    visible = {\n        always = no\n    }\n    icon = old\n}\n", preview.text)
    }

    fun testDeleteAllCompletesAndRejectsAVirtualSuffix() {
        myFixture.configureByText("tech.txt.efdf", "tech = { &delete_a<caret> }")
        myFixture.completeBasic()
        assertTrue("&delete_all" in myFixture.editor.document.text)

        myFixture.configureByText("tech.txt.efdf", "tech = { &delete_all = [path] }")
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
        myFixture.configureByText("tech.txt.efdf", "tech = { &delete_all = [path%3] }")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any {
            it.description == "'&delete_all' expects a key name without a virtual suffix"
        })
    }

    fun testKeepDirectivesCompleteAndKeepAllRejectsAVirtualSuffix() {
        myFixture.configureByText("tech.txt.efdf", "tech = { &kee<caret> }")
        myFixture.completeBasic()
        assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "keep", "keep_all")

        myFixture.configureByText("tech.txt.efdf", "tech = { &keep = [path%3] &keep_all = [folder] }")
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
        myFixture.configureByText("tech.txt.efdf", "tech = { &keep_all = [path%3] }")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any {
            it.description == "'&keep_all' expects a key name without a virtual suffix"
        })
    }

    fun testLocalizationMetadataAndGetObjectCompleteInTheirContexts() {
        myFixture.configureByText("brief.yml.efdf", "&lo<caret>")
        myFixture.completeBasic()
        assertTrue("&loc" in myFixture.editor.document.text)
        myFixture.configureByText("brief.yml.efdf", "&loc = \"english\"\n&define = {}\n&out<caret>")
        myFixture.completeBasic()
        assertFalse("&output_name" in myFixture.editor.document.text)
        assertFalse("output_name" in myFixture.lookupElementStrings.orEmpty())
        myFixture.configureByText("tech.txt.efdf", "tech = { &get_o<caret> }")
        myFixture.completeBasic()
        assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "get_object", "get_object_all")
        myFixture.configureByText("tech.txt.efdf", "&get_object_all = { <caret> }")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any { it.description?.contains("requires a 'file' member") == true })
        myFixture.configureByText("tech.txt.efdf", "&modifier_file = \"base.txt\" &get_object_all = { filter = { require = [allowed] } with = {} }")
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
        myFixture.configureByText("brief.yml.efdf", "&loc = \"english\" &output_name = \"renamed\" TEXT = \"sample\"")
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
        myFixture.configureByText("invalid.yml.efdf", "TEXT = \"sample\"")
        assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any { it.description?.contains("requires '&loc'") == true })
    }

    fun testRepeatableObjectWeakWarningsOnlyMarkDeclarations() {
        myFixture.configureByText("screen.gui.efdf", """
            guiTypes = {
                ContainerWindowType = {
                    name = singleton
                    position = { x = 1 y = 2 }
                    iconType%view = { spriteType = GFX_icon }
                }
            }
        """.trimIndent())
        val gui = myFixture.doHighlighting(HighlightSeverity.WEAK_WARNING).filter { it.severity == HighlightSeverity.WEAK_WARNING }
        assertEquals(listOf("Add a virtual key to the repeatable object 'ContainerWindowType'"), gui.map { it.description })

        myFixture.configureByText("icons.gfx.efdf", """
            spriteTypes = { spriteType = { name = GFX_icon textureFile = image } }
            objectTypes = { pdxmesh%ship = { name = ship } }
        """.trimIndent())
        val gfx = myFixture.doHighlighting(HighlightSeverity.WEAK_WARNING).filter { it.severity == HighlightSeverity.WEAK_WARNING }
        assertEquals(listOf("Add a virtual key to the repeatable object 'spriteType'"), gfx.map { it.description })
    }

    fun testRepeatTemplateWeakWarningsAreVisibleWithoutGuiSpecificRules() {
        val text = """
            &repeat = {
                items = [{ id = a field = naval } { id = b field = air }]
                template = {
                    folder_tabs = { button%${'$'}{id} = { position = {} } }
                    effect_flte_award_${'$'}{field}_tech_points = {}
                    fixed%name = {}
                }
            }
            other_panel = {
                &repeat = { items = [] template = { button%${'$'}{index} = {} } }
            }
        """.trimIndent()
        myFixture.configureByText("layout.txt.efdf", text)
        val warnings = myFixture.doHighlighting(HighlightSeverity.WEAK_WARNING)
            .filter { it.severity == HighlightSeverity.WEAK_WARNING }
        assertEquals(setOf(text.indexOf("folder_tabs"), text.indexOf("fixed%name")), warnings.map { it.startOffset }.toSet())
        assertTrue(warnings.all { it.description.orEmpty().contains("完整键应引用变量") })
        assertTrue(warnings.all { it.description.orEmpty().contains("避免子对象合并到同一个顶层对象下") })
        assertTrue(warnings.all { it.description.orEmpty().contains("推荐将 &repeat 作为顶层对象成员") })
    }

    fun testModifierPreviewLiftsUnsavedNativeInputAndDisplaysEfdfAsIs() {
        val root = Path.of("test-modifier-preview").toAbsolutePath()
        val overlay = root.resolve("overlay.gfx.efdf")
        val native = root.resolve("game/objects.GFX")
        val efdf = root.resolve("base.gui.efdf")
        val efdfText = "guiTypes = { containerWindowType%one = { name = one } }\n"
        val files = CompilationFiles(root, mapOf(
            overlay to "&modifier_file = \"!{game}/objects.GFX\"\nunfinished = {",
            native to "objectTypes = { pdxmesh = { name = mesh } }",
            efdf to efdfText,
        ))
        val base = ParaWeaveEngine.resolveModifierInput(files.source(overlay), mapOf("game" to native.parent))
        assertEquals(native, base.path)
        assertTrue(files.previewModifier(requireNotNull(base.path)).text.orEmpty().contains("pdxmesh%mesh"))
        assertEquals(efdfText, files.previewModifier(efdf).text)
    }

    fun testCompilationDiagnosticsCanWrapLongLocationsAndMessages() {
        val view = CompilationOutput()
        val issue = Diagnostic("/root/" + "long-directory/".repeat(28) + "overlay.gui.efdf", 0, 12, 9, "A long compile issue")
        view.showResult("", listOf(issue.previewMessage()))
        val scroll = view.components.single() as JScrollPane
        val text = scroll.viewport.view as JTextArea
        assertTrue(text.lineWrap)
        assertEquals(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER, scroll.horizontalScrollBarPolicy)
        assertTrue(text.text.endsWith("overlay.gui.efdf:12:9\nA long compile issue"))
        view.showResult("Read-only preview opened", listOf(issue.previewMessage()))
        assertTrue(text.text.startsWith("Read-only preview opened\n\n"))
        assertTrue(text.text.endsWith("A long compile issue"))
    }

    fun testPreviewFilesOpenReadOnlyAndReuseEachPreviewKind() {
        val source = myFixture.addFileToProject("source.gui.efdf", "screen = {}\n").virtualFile
        val previews = project.service<EditorPreviews>()
        val editors = FileEditorManager.getInstance(project)
        val documents = FileDocumentManager.getInstance()
        val staged = mutableListOf<VirtualFile>()
        fun open(kind: PreviewKind, name: String, text: String): VirtualFile {
            val preview = previews.write(kind, name, text)
            staged += preview.file
            previews.open(preview, source)
            return preview.file
        }

        try {
            val compiled = open(PreviewKind.COMPILED, "source.GUI", "screen = { x = 1 }\n")
            val disk = Path.of(compiled.path)
            assertEquals("compiled-preview.gui", compiled.name)
            assertTrue(isPreviewPath(disk))
            assertNull(liftablePath(compiled))
            assertEquals(source, previews.sourceFor(compiled))
            assertTrue(editors.isFileOpen(compiled))
            assertFalse(WritingAccessProvider.isPotentiallyWritable(compiled, project))
            val document = requireNotNull(documents.getDocument(compiled))
            assertFalse(document.isWritable)

            val sameFile = open(PreviewKind.COMPILED, "other.gui", "screen = { x = 2 }\n")
            assertEquals(compiled, sameFile)
            assertEquals("screen = { x = 2 }\n", document.text)
            assertEquals(document.text, Files.readString(disk))
            assertFalse(document.isWritable)

            val lifted = open(PreviewKind.LIFTED, "original.gui.efdf", "screen%base = {}\n")
            assertEquals("lifted-preview.gui.efdf", lifted.name)
            assertEquals(EfdfFile::class.java, PsiManager.getInstance(project).findFile(lifted)?.javaClass)
            assertTrue(editors.isFileOpen(compiled))
            assertTrue(editors.isFileOpen(lifted))

            val changedSuffix = open(PreviewKind.COMPILED, "icons.gfx", "spriteTypes = {}\n")
            assertEquals("compiled-preview.gfx", changedSuffix.name)
            assertFalse(Files.exists(disk))
            assertFalse(editors.isFileOpen(compiled))
            assertTrue(editors.isFileOpen(changedSuffix))
            assertTrue(editors.isFileOpen(lifted))
            assertEquals(source, previews.sourceFor(lifted))
            assertEquals(source, previews.sourceFor(changedSuffix))
        } finally {
            for (file in staged.distinct()) {
                if (file.isValid) editors.closeFile(file)
                Files.deleteIfExists(Path.of(file.path))
            }
        }
    }

    fun testReferenceListDisplaysExportAndKeepsSameNamesIndependent() {
        val root = Path.of("test-plugin-files").toAbsolutePath()
        val first = "a/first.ref.efdf"
        val second = "b/second.ref.efdf"
        val missing = "missing.ref.efdf"
        val files = CompilationFiles(root, mapOf(
            root.resolve(first) to "# &export = \"ignored\"\n&export = \"shared\"",
            root.resolve(second) to "&export = \"shared\"",
        ))
        val settings = project.service<ReferenceSettings>()
        val previous = settings.snapshot()
        try {
            settings.replace(listOf(first, second, missing).map { ReferenceSetting(it) })
            settings.setReferenceEnabled(second, false)
            val list = ReferenceList()
            list.showRows(files.references(settings.snapshot()))
            list.setSize(250, 150)

            assertEquals("shared", list.model.getElementAt(0).text)
            assertEquals("shared", list.model.getElementAt(1).text)
            assertTrue(list.isItemSelected(0))
            assertFalse(list.isItemSelected(1))
            val missingCheckBox = list.model.getElementAt(2)
            list.cellRenderer.getListCellRendererComponent(list, missingCheckBox, 2, false, false)
            assertFalse(missingCheckBox.isEnabled)
            fun tooltip(index: Int): String? {
                val row = requireNotNull(list.getCellBounds(index, index))
                return list.getToolTipText(MouseEvent(list, MouseEvent.MOUSE_MOVED, 0, 0, 5, row.y + 1, 0, false))
            }
            assertEquals(root.resolve(first).toString(), tooltip(0))
            assertEquals(root.resolve(second).toString(), tooltip(1))
            assertTrue(tooltip(2).orEmpty().contains("File missing or unreadable"))
        } finally {
            settings.replace(previous)
        }
    }

    fun testPathTableUsesTheEditorSnapshotAndConfigurationFilesAreSkipped() {
        val root = Path.of("test-plugin-files").toAbsolutePath()
        val table = root.resolve("local.paths.efdf")
        val base = root.resolve("standalone")
        val original = base.resolve("base.gui")
        val overlay = root.resolve("overlay.gui.efdf")
        val sourceRoot = base.toString().replace('\\', '/')
        val files = CompilationFiles(root, mapOf(
            table to "vanilla = \"$sourceRoot\"",
            original to "fleet = { x = 4 y = 20 }",
            overlay to "&modifier_file = \"!{vanilla}/base.gui\"\nfleet = { x = 9 }",
        ))
        val selected = files.pathTable("local.paths.efdf")
        assertNull(selected.issue)
        assertEquals(base, selected.options.pathAliases["vanilla"])
        val result = ParaWeaveEngine.compile(files.source(overlay), options = selected.options)
        assertTrue(result.successful)
        assertTrue(result.text.orEmpty().contains("x = 9"))
        assertTrue(result.text.orEmpty().contains("y = 20"))
        assertFalse(canCompilePath("local.paths.efdf"))
        assertFalse(canCompilePath("example.mod.efdf"))
        assertNotNull(files.pathTable("missing.paths.efdf").issue)
    }

    fun testConfigurationContextActionsRegisterTheCorrectInputs() {
        val settings = project.service<ReferenceSettings>()
        val root = requireNotNull(projectRoot(project))
        val directory = Files.createTempDirectory("paraweave-context-")
        val reference = directory.resolve("fleet.REF.efdf")
        val table = directory.resolve("local.paths.efdf")
        try {
            Files.writeString(reference, "&export = \"fleet\"")
            Files.writeString(table, "")
            val fileSystem = LocalFileSystem.getInstance()
            val refFile = requireNotNull(fileSystem.refreshAndFindFileByNioFile(reference))
            val tableFile = requireNotNull(fileSystem.refreshAndFindFileByNioFile(table))
            assertEquals(fileSystem.findFileByNioFile(directory), chooserStart(directory))

            val manager = ActionManager.getInstance()
            val add = requireNotNull(manager.getAction("ParaWeave.AddReferenceFiles"))
            val select = requireNotNull(manager.getAction("ParaWeave.SelectPathTable"))
            val refEvent = context(add, refFile)
            add.update(refEvent)
            assertTrue(refEvent.presentation.isEnabledAndVisible)
            add.actionPerformed(refEvent)
            add.actionPerformed(refEvent)
            assertEquals(reference, root.resolve(settings.snapshot().single().path))

            val tableEvent = context(select, tableFile)
            select.update(tableEvent)
            assertTrue(tableEvent.presentation.isEnabledAndVisible)
            select.actionPerformed(tableEvent)
            assertEquals(table, root.resolve(settings.pathTable))

            val wrongType = context(add, tableFile)
            add.update(wrongType)
            assertFalse(wrongType.presentation.isVisible)
        } finally {
            settings.replace(emptyList())
            settings.pathTable = ""
            Files.deleteIfExists(reference)
            Files.deleteIfExists(table)
            Files.deleteIfExists(directory)
        }
    }

    fun testLiftActionUsesSupportedFilesAndKeepsExistingEfdf() {
        val directory = Files.createTempDirectory("paraweave-lift-")
        val source = directory.resolve("fleet.GUI")
        val output = directory.resolve("fleet.GUI.efdf")
        val invalid = directory.resolve("invalid.txt")
        val invalidOutput = directory.resolve("invalid.txt.efdf")
        try {
            Files.writeString(source, "fleet = { x = 4 }")
            Files.writeString(invalid, "fleet = {")
            val fileSystem = LocalFileSystem.getInstance()
            val virtualSource = requireNotNull(fileSystem.refreshAndFindFileByNioFile(source))
            val action = requireNotNull(ActionManager.getInstance().getAction("ParaWeave.LiftFile"))

            val sourceEvent = context(action, virtualSource)
            action.update(sourceEvent)
            assertTrue(sourceEvent.presentation.isEnabledAndVisible)
            val editorEvent = context(action, virtualSource, ActionPlaces.EDITOR_POPUP)
            action.update(editorEvent)
            assertTrue(editorEvent.presentation.isEnabledAndVisible)

            assertEquals(output, liftFile(source, "fleet = { x = 9 }"))
            val contents = Files.readString(output)
            assertTrue(contents.contains("x = 9"))
            assertEquals("fleet = { x = 4 }", Files.readString(source))
            assertThrows(FileAlreadyExistsException::class.java) { liftFile(source) }
            assertEquals(contents, Files.readString(output))

            val virtualOutput = requireNotNull(fileSystem.refreshAndFindFileByNioFile(output))
            val outputEvent = context(action, virtualOutput)
            action.update(outputEvent)
            assertFalse(outputEvent.presentation.isVisible)

            Files.delete(output)
            assertThrows(FileAlreadyExistsException::class.java) {
                liftFile(source) { Files.writeString(output, "created concurrently") }
            }
            assertEquals("created concurrently", Files.readString(output))
            Files.delete(output)
            liftFile(source, "guiTypes = { containerWindowType = { name = screen position = { x = 3 } } }")
            val lifted = Files.readString(output)
            assertTrue("containerWindowType%screen" in lifted)
            assertTrue("position = {" in lifted)
            assertThrows(IOException::class.java) { liftFile(invalid) }
            assertFalse(Files.exists(invalidOutput))
        } finally {
            Files.deleteIfExists(invalidOutput)
            Files.deleteIfExists(invalid)
            Files.deleteIfExists(output)
            Files.deleteIfExists(source)
            Files.deleteIfExists(directory)
        }
    }

    fun testLiftActionOffersHoi4LocalizationAndUsesTheEfdfBasename() {
        val directory = Files.createTempDirectory("paraweave-lift-localization-")
        try {
            val diskText = "\uFEFFl_english:\n FLEET:0 \"Fleet\"\n"
            val source = Files.writeString(directory.resolve("fleet_l_english.yml"), diskText)
            val virtualSource = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(source))
            val action = requireNotNull(ActionManager.getInstance().getAction("ParaWeave.LiftFile"))
            for (place in listOf(ActionPlaces.PROJECT_VIEW_POPUP, ActionPlaces.EDITOR_POPUP)) {
                val event = context(action, virtualSource, place)
                action.update(event)
                assertTrue(event.presentation.isEnabledAndVisible)
            }

            val lifted = liftFile(source, diskText.replace("Fleet", "Fleet in editor"))
            assertEquals(directory.resolve("fleet.yml.efdf"), lifted)
            val compiled = ParaWeaveEngine.compile(SourceFile(lifted.toString(), Files.readString(lifted)))
            assertEquals("fleet_l_english.yml", compiled.outputName)
            assertEquals("\uFEFFl_english:\n FLEET: \"Fleet in editor\"\n", compiled.text)
            assertEquals(diskText, Files.readString(source))
            assertThrows(FileAlreadyExistsException::class.java) { liftFile(source) }
        } finally {
            FileUtil.delete(directory.toFile())
        }
    }

    fun testNewEfdfActionCreatesEmptyFileUsingSelectedSuffix() {
        assertEquals("fleet.efdf", efdfFileName("fleet"))
        assertEquals("fleet.txt.efdf", efdfFileName("fleet", ".txt.efdf"))
        assertEquals("fleet.txt.efdf", efdfFileName("fleet.txt", ".txt.efdf"))
        assertEquals("fleet.efdf", efdfFileName("fleet.efdf"))
        assertEquals("fleet.txt.efdf", efdfFileName("fleet.efdf", ".txt.efdf"))
        assertNull(efdfFileName(""))
        assertNull(efdfFileName("../fleet"))

        val directory = Files.createTempDirectory("paraweave-new-")
        val name = requireNotNull(efdfFileName("fleet", ".gfx.efdf"))
        val output = directory.resolve(name)
        try {
            val virtualDirectory = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory))
            val action = requireNotNull(ActionManager.getInstance().getAction("ParaWeave.NewEfdfFile"))
            val directoryEvent = context(action, virtualDirectory)
            action.update(directoryEvent)
            assertTrue(directoryEvent.presentation.isEnabledAndVisible)

            val file = createEfdfFile(project, virtualDirectory, name)
            assertInstanceOf(file, EfdfFile::class.java)
            assertEquals("", Files.readString(output))
            assertThrows(IncorrectOperationException::class.java) { createEfdfFile(project, virtualDirectory, name) }
            assertTrue(Files.exists(output))
        } finally {
            Files.deleteIfExists(output)
            Files.deleteIfExists(directory)
        }
    }

    fun testNewReferenceTemplateAddsOnlyNamedReferencesAndPositionsCaret() {
        val filled = newReferenceTemplate(" fleet_templates ", true)
        val blank = newReferenceTemplate("", true)
        val unchecked = newReferenceTemplate("ignored", false)
        assertEquals(unchecked, blank)
        assertFalse(blank.addToReferences)
        assertEquals("&export = \"", blank.text.take(blank.caretOffset))
        assertEquals("\"\n\n&define = {\n    \n}\n", blank.text.drop(blank.caretOffset))
        assertTrue(filled.addToReferences)
        assertTrue(filled.text.take(filled.caretOffset).endsWith("&define = {\n    "))
        assertEquals("\n}\n", filled.text.drop(filled.caretOffset))
        val reference = ParaWeaveEngine.readReference(SourceFile("fleet.ref.efdf", filled.text))
        assertEquals("fleet_templates", reference.exportName)
        assertEmpty(reference.diagnostics)

        val directory = Files.createTempDirectory("paraweave-new-reference-")
        val settings = project.service<ReferenceSettings>()
        val previous = settings.snapshot()
        try {
            settings.replace(emptyList())
            val folder = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory))
            val namedFile = createEfdfFile(project, folder, "fleet.ref.efdf", filled)
            val unnamedFile = createEfdfFile(project, folder, "unnamed.ref.efdf", blank)
            val documents = FileDocumentManager.getInstance()
            assertEquals(filled.text, documents.getDocument(namedFile.virtualFile)?.text)
            assertEquals(blank.text, documents.getDocument(unnamedFile.virtualFile)?.text)
            assertEquals(filled.text, Files.readString(directory.resolve("fleet.ref.efdf")).replace("\r\n", "\n"))
            assertEquals(blank.text, Files.readString(directory.resolve("unnamed.ref.efdf")).replace("\r\n", "\n"))
            val root = requireNotNull(projectRoot(project))
            val entry = settings.snapshot().single()
            assertEquals(directory.resolve("fleet.ref.efdf"), root.resolve(entry.path))
            assertTrue(entry.enabled)
        } finally {
            settings.replace(previous)
            FileUtil.delete(directory.toFile())
        }
    }

    fun testProjectTreeNestsOnlyMatchingOutputsBesideCompilableSources() {
        val directory = Files.createTempDirectory("paraweave-nesting-")
        try {
            Files.createDirectory(directory.resolve("other"))
            val paths = listOf(
                "fleet.gui.efdf", "fleet.gui", "fleet.gui.efdf.efdf", "plain.efdf", "plain",
                "references.ref.efdf", "references.ref.efdf.efdf", "references.ref",
                "workspace.paths.efdf", "workspace.paths",
                "example.mod.efdf", "example.mod", "missing.txt.efdf", "other/missing.txt",
                "locale.yml.efdf", "renamed_l_simp_chinese.yml", "old.name.gui.efdf", "renamed.gui",
            ).map { name ->
                val contents = when (name) {
                    "locale.yml.efdf" -> "&loc = \"simp_chinese\" &output_name = \"renamed\""
                    "old.name.gui.efdf" -> "&output_name = \"renamed\""
                    else -> ""
                }
                Files.writeString(directory.resolve(name), contents)
            }
            val fileSystem = LocalFileSystem.getInstance()
            val psi = PsiManager.getInstance(project)
            val settings = object : ProjectViewSettings {}
            val folder = requireNotNull(psi.findDirectory(requireNotNull(fileSystem.refreshAndFindFileByNioFile(directory))))
            val parent = PsiDirectoryNode(project, folder, settings)
            val nodes = paths.map { path ->
                val file = requireNotNull(psi.findFile(requireNotNull(fileSystem.refreshAndFindFileByNioFile(path))))
                PsiFileNode(project, file, settings)
            }
            val provider = TreeStructureProvider.EP.findExtensionOrFail(EfdfNestingProvider::class.java, project)
            val result = provider.modify(parent, nodes, settings).filterIsInstance<PsiFileNode>()
                .associateBy { it.virtualFile?.name }
            assertEquals(
                setOf(
                    "fleet.gui.efdf.efdf", "plain.efdf", "references.ref.efdf", "references.ref.efdf.efdf",
                    "references.ref", "workspace.paths.efdf", "workspace.paths", "example.mod.efdf",
                    "example.mod", "missing.txt.efdf", "missing.txt", "locale.yml.efdf", "old.name.gui.efdf",
                ),
                result.keys,
            )

            val top = result.getValue("fleet.gui.efdf.efdf")
            val original = top.children.filterIsInstance<PsiFileNode>().single()
            assertEquals("fleet.gui.efdf", original.virtualFile?.name)
            val output = original.children.filterIsInstance<PsiFileNode>().single()
            assertEquals("fleet.gui", output.virtualFile?.name)
            assertTrue(top.contains(requireNotNull(output.virtualFile)))
            val plainOutput = result.getValue("plain.efdf").children.filterIsInstance<PsiFileNode>().single()
            assertEquals("plain", plainOutput.virtualFile?.name)
            assertEquals("renamed_l_simp_chinese.yml", result.getValue("locale.yml.efdf").children.filterIsInstance<PsiFileNode>().single().virtualFile?.name)
            assertEquals("renamed.gui", result.getValue("old.name.gui.efdf").children.filterIsInstance<PsiFileNode>().single().virtualFile?.name)

            val localeSource = requireNotNull(result.getValue("locale.yml.efdf").virtualFile)
            val localeDocument = requireNotNull(FileDocumentManager.getInstance().getDocument(localeSource))
            val header = localeDocument.text
            for (body in listOf("&", "&define = {\n&", "&define = {}\n&\n# 科技点科技")) {
                WriteCommandAction.runWriteCommandAction(project) { localeDocument.setText("$header\n$body") }
                val edited = provider.modify(parent, nodes, settings).filterIsInstance<PsiFileNode>()
                val editedSource = edited.single { it.virtualFile == localeSource }
                assertEquals("renamed_l_simp_chinese.yml", editedSource.children.filterIsInstance<PsiFileNode>().single().virtualFile?.name)
            }
            WriteCommandAction.runWriteCommandAction(project) {
                localeDocument.setText(header.replace("simp_chinese", "english") + "\n&")
            }
            val changedLanguage = provider.modify(parent, nodes, settings).filterIsInstance<PsiFileNode>()
            assertTrue(changedLanguage.any { it.virtualFile?.name == "renamed_l_simp_chinese.yml" })

            val renameSource = requireNotNull(result.getValue("old.name.gui.efdf").virtualFile)
            val document = requireNotNull(FileDocumentManager.getInstance().getDocument(renameSource))
            provider.modify(parent, nodes, settings)
            WriteCommandAction.runWriteCommandAction(project) {
                document.setText("&output_name = \"unbuilt\"")
            }
            val afterEdit = provider.modify(parent, nodes, settings).filterIsInstance<PsiFileNode>()
            assertTrue(afterEdit.any { it.virtualFile?.name == "renamed.gui" })

            val nestingDisabled = object : ProjectViewSettings {
                override fun isUseFileNestingRules() = false
            }
            assertSame(nodes, provider.modify(parent, nodes, nestingDisabled))
        } finally {
            FileUtil.delete(directory.toFile())
        }
    }

    private fun context(action: AnAction, file: VirtualFile, place: String = ActionPlaces.PROJECT_VIEW_POPUP): AnActionEvent {
        val data = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.VIRTUAL_FILE, file)
            .build()
        return AnActionEvent.createFromAnAction(action, null, place, data)
    }
}

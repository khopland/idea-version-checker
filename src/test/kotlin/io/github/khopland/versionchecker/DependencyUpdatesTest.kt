package io.github.khopland.versionchecker

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.khopland.versionchecker.core.Advisory
import io.github.khopland.versionchecker.core.Change
import io.github.khopland.versionchecker.core.DeclarationProvider
import io.github.khopland.versionchecker.core.DependencyReport
import io.github.khopland.versionchecker.core.Edit
import io.github.khopland.versionchecker.core.Edits
import io.github.khopland.versionchecker.core.FakeProvider
import io.github.khopland.versionchecker.core.Pkg
import io.github.khopland.versionchecker.core.UpdateKind
import io.github.khopland.versionchecker.core.VersionService
import io.github.khopland.versionchecker.core.VersionsChangedListener
import io.github.khopland.versionchecker.core.VulnerabilityService
import io.github.khopland.versionchecker.core.VulnerabilitySource
import com.intellij.openapi.util.TextRange

/** The Dependency Updates tool window against a fake provider: `<lib name="x" version="1.0"/>`. */
class DependencyUpdatesTest : BasePlatformTestCase() {
    override fun setUp() {
        super.setUp()
        DeclarationProvider.EP.point.registerExtension(FakeProvider(), testRootDisposable)
        VersionService.getInstance().clear()
    }

    private fun check(): DependencyReport.State {
        val job = DependencyReport.getInstance(project).refresh()
        waitUntil { job.isCompleted }
        return DependencyReport.getInstance(project).current.value
    }

    private fun waitUntil(state: () -> Any? = { null }, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("Timed out: ${state()}", System.currentTimeMillis() < deadline)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    private fun document(file: PsiFile) = PsiDocumentManager.getInstance(project).getDocument(file)!!

    fun testListsOutdatedDeprecatedAndUncheckedVersions() {
        myFixture.addFileToProject("app/fake.xml", """
            <libs>
              <lib name="current" version="2.0.0"/>
              <lib name="broken" version="1.0.0"/>
              <lib name="a" version="1.0.0"/>
            </libs>
        """.trimIndent())
        myFixture.addFileToProject("lib/fake.xml", """
            <libs>
              <!--suppress OutdatedDependencyVersion -->
              <lib name="a" version="1.0.0"/>
              <lib name="shared-y" version="1.0.1"/>
            </libs>
        """.trimIndent())
        myFixture.addFileToProject("kept/fake.xml", """
            <libs>
              <!--suppress OutdatedDependencyVersion -->
              <lib name="a" version="1.0.0"/>
            </libs>
        """.trimIndent())
        val state = check()
        assertTrue(state.done)
        assertEquals("Suppressed versions are not counted", 4, state.checked)
        assertEquals("A file with only suppressed versions was still checked", 3, state.files.size)
        // Up-to-date versions are left out, and versions that could not be checked come last.
        assertEquals(listOf("a app/fake.xml:4", "shared-y lib/fake.xml:4", "broken app/fake.xml:3"),
            state.rows.map { "${it.declaration.name} ${it.file.parent.name}/${it.file.name}:${it.line}" })

        val a = state.rows[0]
        assertEquals(listOf("1.0.1", "1.2.0", "2.0.0"), UpdateKind.entries.map { a.offered(it) })
        assertEquals("a 1.0.0 → 1.0.1 (patch) · 1.2.0 (minor) · 2.0.0 (major). 1.0.0 is deprecated: Use other", a.message)
        val shared = state.rows[1]
        assertEquals("Only the column of the update's kind is filled", listOf(null, "1.1.0", null), UpdateKind.entries.map { shared.offered(it) })
        assertEquals(mapOf(UpdateKind.MINOR to "1.1.0", UpdateKind.MAJOR to "1.1.0"), shared.fixes)
        assertEquals("Could not check broken: repo needs credentials", state.rows[2].message)
    }

    fun testUpdatesTheSelectedRowsAsOneUndoableEdit() {
        val app = myFixture.addFileToProject("app/fake.xml", """<libs><lib name="a" version="1.0.0"/></libs>""")
        val lib = myFixture.addFileToProject("lib/fake.xml", """<libs><lib name="shared-y" version="1.0.0"/></libs>""")
        val panel = DependencyUpdatesPanel(project, testRootDisposable)
        check()
        waitUntil { panel.table.items.size == 2 }

        panel.table.selection = panel.table.items.filter { it.declaration.name == "a" }
        panel.update(UpdateKind.MINOR)
        assertEquals("""<libs><lib name="a" version="1.2.0"/></libs>""", document(app).text)
        assertEquals("""<libs><lib name="shared-y" version="1.0.0"/></libs>""", document(lib).text)

        check()
        waitUntil { panel.table.items.any { it.declaration.current == "1.2.0" } }
        assertEquals("The selection survives the new check", listOf("a"), panel.table.selectedObjects.map { it.declaration.name })

        // Without a selection, every row updates.
        panel.table.clearSelection()
        panel.update(UpdateKind.PATCH)
        assertEquals("""<libs><lib name="shared-y" version="1.0.1"/></libs>""", document(lib).text)
        assertEquals("a 1.2.0 has no patch update", """<libs><lib name="a" version="1.2.0"/></libs>""", document(app).text)

        UndoManager.getInstance(project).undo(null)
        assertEquals("""<libs><lib name="shared-y" version="1.0.0"/></libs>""", document(lib).text)
    }

    fun testCurrentColumnSortsByVersion() {
        myFixture.addFileToProject("fake.xml", """<libs><lib name="shared-y" version="1.0.1"/><lib name="a" version="1.0.0"/><lib name="shared-x" version="1.0.10"/></libs>""")
        val panel = DependencyUpdatesPanel(project, testRootDisposable)
        check()
        waitUntil { panel.table.items.size == 3 }
        panel.table.rowSorter.toggleSortOrder(1)
        assertEquals(listOf("1.0.0", "1.0.1", "1.0.10"), (0 until panel.table.rowCount).map { panel.table.getRow(it).declaration.current })
    }

    fun testEditingAnyCheckedBuildFileChecksAgain() {
        val upToDate = myFixture.addFileToProject("app/fake.xml", """<libs><lib name="current" version="2.0.0"/></libs>""")
        val other = myFixture.addFileToProject("other.txt", "text")
        val panel = DependencyUpdatesPanel(project, testRootDisposable)
        check()
        waitUntil { DependencyReport.getInstance(project).current.value.done }
        assertTrue("A build file without outdated versions", panel.watches(upToDate.virtualFile))
        assertFalse(panel.watches(other.virtualFile))
    }

    fun testGoToDeclarationFollowsEditsBeforeTheNextCheck() {
        val file = myFixture.addFileToProject("fake.xml", """<libs><lib name="a" version="1.0.0"/></libs>""")
        val row = check().rows.single()
        val offset = file.text.indexOf("1.0.0")
        assertEquals(offset, row.source.offset)
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) { document(file).insertString(0, "<!-- x -->\n") }
        assertEquals(offset + 11, row.source.offset)
    }

    fun testEmptyListSaysWhy() {
        val panel = DependencyUpdatesPanel(project, testRootDisposable)
        myFixture.addFileToProject("fake.xml", """<libs><lib name="current" version="2.0.0"/></libs>""")
        check()
        waitUntil({ panel.table.emptyText.text }) { panel.table.emptyText.text == "All dependencies are up to date" }
    }

    fun testNothingIsCheckedInAProjectTheUserDoesNotTrust() {
        val file = myFixture.addFileToProject("fake.xml", """<libs><lib name="a" version="1.0.0"/></libs>""")
        val panel = DependencyUpdatesPanel(project, testRootDisposable)
        val service = VersionService.getInstance()
        val fetch = service.fetch
        var asked = 0
        service.fetch = { asked++; fetch(it) }
        try {
            TrustedProjects.setProjectTrusted(project, false)
            assertNull(DeclarationProvider.forFile(file))
            assertEquals(0, check().checked)
            waitUntil({ panel.table.emptyText.text }) { panel.table.emptyText.text == "Trust this project to check its versions" }
            assertEquals(0, asked)

            var changed = 0
            project.messageBus.connect(testRootDisposable).subscribe(VersionsChangedListener.TOPIC, VersionsChangedListener { changed++ })
            TrustedProjects.setProjectTrusted(project, true)
            waitUntil { changed > 0 }
            assertEquals(1, check().rows.size)
        } finally {
            TrustedProjects.setProjectTrusted(project, true)
            service.fetch = fetch
        }
    }

    fun testFilesInTestSourcesAreNotPartOfTheProject() {
        myFixture.addFileToProject("fake.xml", """<libs><lib name="a" version="1.0.0"/></libs>""")
        val fixture = myFixture.addFileToProject("resources/demo/fake.xml", """<libs><lib name="a" version="1.0.1"/></libs>""")
        val root = fixture.virtualFile.parent.parent
        PsiTestUtil.addSourceRoot(module, root, true)
        try {
            assertEquals(listOf("1.0.0"), check().rows.map { it.declaration.current })
            assertNotNull("The file itself is still checked in the editor", DeclarationProvider.forFile(fixture))
        } finally {
            PsiTestUtil.removeSourceRoot(module, root)
        }
    }

    fun testListsVulnerableVersionsFirstAndUpdatesThemToSafeVersions() {
        val service = VulnerabilityService.getInstance()
        val previous = service.source
        VersionCheckerSettings.getInstance().state.checkVulnerabilities = true
        service.clear()
        service.source = object : VulnerabilitySource {
            override suspend fun check(packages: List<Pkg>) = packages.associateWith { pkg ->
                listOfNotNull(
                    Advisory("CVE-1", emptyList(), "HIGH", "Bad parsing", listOf("1.1.0")).takeIf { pkg.name == "a" },
                    Advisory("CVE-2", emptyList(), "CRITICAL", null, emptyList()).takeIf { pkg.name == "current" },
                ).filter { it.affects(pkg.version) }
            }
        }
        try {
            val app = myFixture.addFileToProject("app/fake.xml", """
                <libs>
                  <lib name="shared-y" version="1.0.0"/>
                  <lib name="a" version="1.0.0"/>
                  <lib name="current" version="2.0.0"/>
                </libs>
            """.trimIndent())
            val kept = myFixture.addFileToProject("kept/fake.xml", """
                <libs>
                  <!--suppress OutdatedDependencyVersion -->
                  <lib name="a" version="1.0.1"/>
                  <!--suppress VulnerableDependency -->
                  <lib name="a" version="1.0.0"/>
                </libs>
            """.trimIndent())
            val panel = DependencyUpdatesPanel(project, testRootDisposable)
            val state = check()
            assertTrue(state.vulnerabilities)
            // The worst first. A version kept from the outdated versions still shows when it is vulnerable, without its updates.
            assertEquals(listOf("current 2.0.0 CRITICAL null", "a 1.0.0 HIGH 1.1.0", "a 1.0.1 HIGH 1.1.0", "shared-y 1.0.0 null null", "a 1.0.0 null null"),
                state.rows.map { "${it.declaration.name} ${it.declaration.current} ${it.worst?.severity} ${it.safe}" })
            assertEquals("CVE-1 (high): Bad parsing. Fixed in 1.1.0. a 1.0.0 → 1.0.1 (patch) · 1.2.0 (minor) · 2.0.0 (major). 1.0.0 is deprecated: Use other", state.rows[1].message)
            assertEquals("CVE-1 (high): Bad parsing. Fixed in 1.1.0", state.rows[2].message)
            assertEquals(emptyList<String?>(), UpdateKind.entries.mapNotNull { state.rows[2].offered(it) })

            waitUntil { panel.table.items.size == 5 }
            assertEquals(listOf("Dependency", "Current", "Vulnerabilities", "Safe", "Patch", "Minor", "Major", "Location"),
                (0 until panel.table.columnCount).map { panel.table.getColumnName(it) })
            panel.updateSafe()
            assertEquals("""<lib name="a" version="1.1.0"/>""", document(app).text.lines()[2].trim())
            assertEquals("""<lib name="shared-y" version="1.0.0"/>""", document(app).text.lines()[1].trim())
            assertEquals(listOf("""<lib name="a" version="1.1.0"/>""", """<lib name="a" version="1.0.0"/>"""), document(kept).text.lines().filter { "lib name" in it }.map { it.trim() })

            VersionCheckerSettings.getInstance().state.checkVulnerabilities = false
            check()
            waitUntil { panel.table.columnCount == 6 }
        } finally {
            VersionCheckerSettings.getInstance().state.checkVulnerabilities = false
            service.source = previous
            service.clear()
        }
    }

    fun testEditsTellTheListToCheckAgain() {
        val file = myFixture.addFileToProject("fake.xml", """<libs><lib name="a" version="1.0.0"/></libs>""")
        var changed = 0
        project.messageBus.connect(testRootDisposable).subscribe(VersionsChangedListener.TOPIC, VersionsChangedListener { changed++ })
        val start = file.text.indexOf("1.0.0")
        val edit = Edit(file.virtualFile, TextRange(start, start + 5), "1.0.0")
        Edits.apply(project, listOf(Change(edit, "1.0.1")), "Update")
        assertEquals(1, changed)
        Edits.apply(project, listOf(Change(edit, "1.0.2")), "Update")
        assertEquals("Nothing changes when the text is no longer as expected", 1, changed)
    }

    fun testProjectSummaryAnnouncesAListOnce() {
        val shown = mutableListOf<String>()
        project.messageBus.connect(testRootDisposable).subscribe(com.intellij.notification.Notifications.TOPIC,
            object : com.intellij.notification.Notifications {
                override fun notify(notification: com.intellij.notification.Notification) {
                    if (notification.groupId == "Version Checker") shown += "${notification.title}: ${notification.content}"
                }
            })
        val file = myFixture.addFileToProject("app/fake.xml", """
            <libs>
              <lib name="current" version="2.0.0"/>
              <lib name="broken" version="1.0.0"/>
              <lib name="a" version="1.0.0"/>
            </libs>
        """.trimIndent())
        myFixture.addFileToProject("lib/fake.xml", """<libs><lib name="shared-y" version="1.0.1"/></libs>""")

        var state = check()
        assertEquals("Versions that could not be checked are not counted",
            "2 outdated versions in 2 build files", ProjectSummary.text(ProjectSummary.counts(state)))
        assertTrue(ProjectSummary.notifyIfChanged(project, state))
        assertEquals(listOf("Dependency updates: 2 outdated versions in 2 build files"), shown)
        assertFalse("The same list is not announced again", ProjectSummary.notifyIfChanged(project, check()))

        val start = file.text.indexOf("""name="a" version="""") + """name="a" version="""".length
        Edits.apply(project, listOf(Change(Edit(file.virtualFile, TextRange(start, start + 5), "1.0.0"), "2.0.0")), "Update")
        state = check()
        assertEquals("1 outdated version in 1 build file", ProjectSummary.text(ProjectSummary.counts(state)))
        assertTrue("A changed list is announced", ProjectSummary.notifyIfChanged(project, state))
        assertEquals(2, shown.size)
    }

    fun testProjectSummaryIsQuietWithoutUpdates() {
        myFixture.addFileToProject("fake.xml", """<libs><lib name="current" version="2.0.0"/><lib name="broken" version="1.0.0"/></libs>""")
        val state = check()
        assertNull(ProjectSummary.text(ProjectSummary.counts(state)))
        assertFalse(ProjectSummary.notifyIfChanged(project, state))
    }

    fun testProjectSummaryText() {
        assertEquals("1 outdated version, 3 vulnerable in 2 build files", ProjectSummary.text(ProjectSummary.Counts(1, 3, 2)))
        assertEquals("1 vulnerable in 1 build file", ProjectSummary.text(ProjectSummary.Counts(0, 1, 1)))
        assertNull(ProjectSummary.text(ProjectSummary.Counts(0, 0, 0)))
    }
}

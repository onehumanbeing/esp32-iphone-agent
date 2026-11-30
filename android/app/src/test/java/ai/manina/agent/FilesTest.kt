package ai.manina.agent

import ai.manina.agent.files.FileSandbox
import ai.manina.agent.files.FileSearch
import ai.manina.agent.files.FilesLayout
import ai.manina.agent.files.FolderZip
import ai.manina.agent.files.ManageError
import ai.manina.agent.files.Markdown
import ai.manina.agent.files.MdBlock
import ai.manina.agent.files.manageError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class FilesTest {
    private fun box(): FileSandbox {
        val root = Files.createTempDirectory("docs").toFile()
        FilesLayout.prepare(root)
        return FileSandbox(root)
    }

    @Test fun sandboxRefusesEscapes() {
        val b = box()
        assertEquals(b.root, b.resolve(""))
        assertEquals(b.root, b.resolve("."))
        assertNotNull(b.resolve("memory/MEMORY.md"))
        for (bad in listOf("..", "../x", "a/../../x", "/etc/passwd", "~/x", "a//b", "a\u0000b")) assertNull(bad, b.resolve(bad))
    }

    @Test fun sandboxRefusesSymlinkOut() {
        val b = box()
        val outside = Files.createTempDirectory("outside")
        Files.createSymbolicLink(File(b.root, "out").toPath(), outside)
        Files.createSymbolicLink(File(b.root, "in").toPath(), File(b.root, "memory").toPath())
        assertNull(b.resolve("out"))
        assertNull(b.resolve("out/secret.txt"))
        assertNotNull(b.resolve("in/MEMORY.md"))
    }

    @Test fun manageKeepsSystemItems() {
        val b = box()
        assertEquals(ManageError.AppFile, b.remove("memory", false))
        assertEquals(ManageError.AppFile, b.remove("memory/MEMORY.md", false))
        assertEquals(ManageError.AppFile, b.rename("logs", "x", false))
        assertTrue(File(b.root, "memory/MEMORY.md").exists())

        assertEquals("orders", b.makeFolder("", "orders").getOrThrow())
        assertEquals("orders 2", b.makeFolder("", "orders").getOrThrow())
        assertEquals(ManageError.BadName, b.makeFolder("", ".hidden").manageError)
        assertEquals(ManageError.BadName, b.makeFolder("", "a/b").manageError)
        assertEquals("orders/list.md", b.makeNote("orders", "list").getOrThrow())
        assertEquals("# list\n", File(b.root, "orders/list.md").readText())
        assertEquals(ManageError.Taken, b.rename("orders 2", "orders", false))
        assertNull(b.rename("orders 2", "shops", false))
        assertNull(b.remove("orders", false))
        assertFalse(File(b.root, "orders").exists())
        assertEquals(ManageError.Outside, b.makeNote("../", "x").manageError)
    }

    @Test fun importAndSave() {
        val b = box()
        assertNull(b.importFile("hi".byteInputStream(), "a.txt"))
        assertNull(b.importFile("again".byteInputStream(), "a.txt"))
        assertEquals("again", File(b.root, "a 2.txt").readText())
        assertEquals(ManageError.BadName, b.importFile("x".byteInputStream(), ".."))
        assertNull(b.saveUserText("new", "a.txt"))
        assertEquals("new", b.textFile("a.txt"))
        File(b.root, "bin").writeBytes(byteArrayOf(1, 0, 2))
        assertNull(b.textFile("bin"))
    }

    @Test fun layoutVisibilityAndReserved() {
        assertTrue(FilesLayout.isVisible("memory", false))
        assertTrue(FilesLayout.isVisible("orders", false))
        assertFalse(FilesLayout.isVisible("developer", false))
        assertFalse(FilesLayout.isVisible("harness-inbox", false))
        assertTrue(FilesLayout.isVisible("developer", true))
        assertTrue(FilesLayout.isVisible("developer/x.txt", false)) // only top-level names hide
        assertTrue(FilesLayout.isSystem("Memory/MEMORY.md"))
        assertTrue(FilesLayout.isReserved("plans/a.md"))
        assertFalse(FilesLayout.isReserved("orders-20261130"))
        assertFalse(FileSandbox.canChange("orders/review.json", false))
        assertTrue(FileSandbox.canChange("orders/review.json", true))
        assertEquals(listOf(0, 1, 3), listOf("memory", "memory/MEMORY.md", "logs").map { FilesLayout.rank(it) })
    }

    @Test fun resultsSearchAndZip() {
        val b = box()
        val r = File(b.root, "orders").apply { mkdirs() }
        File(r, "README.md").writeText("# Orders\nTotal spent: 42 yuan\n")
        File(r, "page.jpg").writeBytes(byteArrayOf(1))
        assertTrue(FilesLayout.isResult(r, "orders"))
        assertFalse(FilesLayout.isResult(File(b.root, "memory"), "memory"))

        val hits = FileSearch.run("total yuan", b.root, developer = false)
        assertEquals(listOf("orders/README.md"), hits.map { it.relative })
        assertEquals("Total spent: 42 yuan", hits[0].line)
        assertEquals(listOf("orders/page.jpg"), FileSearch.run("PAGE", b.root, false).map { it.relative })

        val zip = FolderZip.make(r, Files.createTempDirectory("out").toFile())!!
        assertEquals(setOf("orders/README.md", "orders/page.jpg"), ZipFile(zip).use { z -> z.entries().toList().map { it.name }.toSet() })
    }

    @Test fun markdownBlocks() {
        val md = """
            # Orders

            Some **bold** text
            continued.

            - one
              - two
            1. first

            ![page](page-01.jpg)

            | a | b |
            |---|---|
            | 1 | 2 |

            ```
            code
            ```
            ---
            > quoted
        """.trimIndent()
        assertEquals(listOf(
            MdBlock.Heading(1, "Orders"), MdBlock.Paragraph("Some **bold** text continued."),
            MdBlock.Item("•", "one", 0), MdBlock.Item("•", "two", 1), MdBlock.Item("1.", "first", 0),
            MdBlock.Image("page", "page-01.jpg"), MdBlock.Table(listOf(listOf("a", "b"), listOf("1", "2"))),
            MdBlock.Code("code"), MdBlock.Rule, MdBlock.Quote("quoted"),
        ), Markdown.blocks(md))
        assertEquals("orders/page%201.jpg".replace("%20", " "), Markdown.localImage("orders", "./page%201.jpg"))
        assertEquals("shots/a.jpg", Markdown.localImage("orders", "../shots/a.jpg"))
        assertNull(Markdown.localImage("", "../a.jpg"))
        assertNull(Markdown.localImage("orders", "https://example.com/a.jpg"))
    }
}

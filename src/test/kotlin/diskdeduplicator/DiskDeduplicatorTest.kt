package diskdeduplicator

import org.junit.jupiter.api.io.TempDir
import picocli.CommandLine
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiskDeduplicatorTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `matches only supported media with both the same creation time and size`() {
        FileSystems.newFileSystem(temp.resolve("fixtures.zip"), mapOf("create" to "true")).use { zip ->
            val root = zip.getPath("/")
            val nested = Files.createDirectory(root.resolve("nested"))
            val created = FileTime.from(Instant.parse("2024-01-02T03:04:05Z"))
            val later = FileTime.from(Instant.parse("2024-01-02T03:04:06Z"))

            fun fixture(path: Path, content: String, time: FileTime = created): Path {
                Files.writeString(path, content)
                Files.getFileAttributeView(path, BasicFileAttributeView::class.java).setTimes(null, null, time)
                return path
            }

            val first = fixture(root.resolve("a.HEIC"), "one")
            val second = fixture(nested.resolve("b.MOV"), "two")
            val third = fixture(nested.resolve("c.mp4"), "one")
            fixture(nested.resolve("larger.jpg"), "four")
            fixture(nested.resolve("newer.jpeg"), "one", later)
            fixture(nested.resolve("excluded.txt"), "one")

            assertEquals(listOf(DuplicateGroup(3, listOf(first, second, third))), findDuplicates(root))
        }
    }

    @Test
    fun `reports every matching path without changing media or overwriting output`() {
        val root = Files.createDirectory(temp.resolve("media"))
        val nested = Files.createDirectories(root.resolve("sub & folder"))
        val first = Files.writeString(root.resolve("a.HEIC"), "photo")
        val second = Files.createLink(nested.resolve("copy [1].heic"), first)
        val report = temp.resolve("duplicates.md")
        val errors = StringWriter()
        val cli = CommandLine(DiskDeduplicator()).setErr(PrintWriter(errors)).setOut(PrintWriter(StringWriter()))

        assertEquals(0, cli.execute("-tf", root.toString(), "-rf", report.toString()))
        val originalReport = """
            # a.HEIC (5 bytes)

            | # | File name | Directory |
            | ---: | --- | --- |
            | 1 | a.HEIC | $root |
            | 2 | copy [1].heic | $nested |


        """.trimIndent()
        val reportText = Files.readString(report)
        assertTrue(reportText.contains("| 2 | copy &#91;1&#93;.heic |"))
        val decodedReport = Regex("&#(\\d+);").replace(reportText) { match ->
            match.groupValues[1].toInt().toChar().toString()
        }
        assertEquals(originalReport, decodedReport)

        assertEquals(CommandLine.ExitCode.SOFTWARE, cli.execute("--top-folder", root.toString(), "--report-file", report.toString()))
        assertTrue(errors.toString().contains("Report already exists"))
        assertEquals(reportText, Files.readString(report))
        assertEquals("photo", Files.readString(first))
        assertEquals("photo", Files.readString(second))
    }
}

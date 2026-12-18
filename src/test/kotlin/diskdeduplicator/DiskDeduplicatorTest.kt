package diskdeduplicator

import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import picocli.CommandLine
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystems
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermission
import java.time.Instant
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiskDeduplicatorTest {
    @TempDir
    lateinit var temp: Path

    private val records = mutableListOf<LogRecord>()
    private val logHandler = object : Handler() {
        override fun publish(record: LogRecord) { records.add(record) }
        override fun flush() {}
        override fun close() {}
    }

    @BeforeEach
    fun captureLogs() {
        Logger.getLogger(DiskDeduplicator::class.java.name).addHandler(logHandler)
    }

    @AfterEach
    fun stopCapturingLogs() {
        Logger.getLogger(DiskDeduplicator::class.java.name).removeHandler(logHandler)
    }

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
            fixture(nested.resolve("source.ts"), "one")
            fixture(nested.resolve("source-copy.TS"), "one")
            fixture(nested.resolve("extensionless"), "one")

            assertEquals(listOf(DuplicateGroup(3, listOf(first, second, third))), findDuplicates(root, minimalSizeBytes = 0))
        }
    }

    @Test
    fun `minimum size is inclusive and configurable in megabytes`() {
        val root = Files.createDirectory(temp.resolve("media"))
        val below = Files.write(root.resolve("below.jpg"), ByteArray(9_999_999))
        Files.createLink(root.resolve("below-copy.jpg"), below)
        val exact = Files.write(root.resolve("exact.mp4"), ByteArray(10_000_000))
        Files.createLink(root.resolve("exact-copy.mp4"), exact)

        fun report(name: String, vararg options: String): String {
            val output = temp.resolve("$name.md")
            assertEquals(0, CommandLine(DiskDeduplicator()).execute("-tf", root.toString(), "-rf", output.toString(), *options))
            return Files.readString(output)
        }

        val defaultReport = report("default")
        assertTrue(defaultReport.contains("exact.mp4"))
        assertFalse(defaultReport.contains("below.jpg"))
        assertTrue(report("lower", "-ms", "9").contains("below.jpg"))
        assertEquals("No duplicate photos or videos found.\n", report("higher", "--minimal-size", "11"))
    }

    @Test
    fun `rejects minimum sizes outside the supported range`() {
        val report = temp.resolve("invalid.md")
        for (size in listOf("-1", Long.MAX_VALUE.toString())) {
            val cli = CommandLine(DiskDeduplicator())
            assertEquals(CommandLine.ExitCode.USAGE, cli.execute("-tf", temp.toString(), "-rf", report.toString(), "-ms", size))
        }
        assertEquals(2, records.count { it.level == Level.SEVERE && it.message.startsWith("--minimal-size must be") })
        assertFalse(Files.exists(report))
    }

    @Test
    fun `reports every matching path without changing media or overwriting output`() {
        val root = Files.createDirectory(temp.resolve("media"))
        val nested = Files.createDirectories(root.resolve("sub & folder"))
        val first = Files.writeString(root.resolve("a.HEIC"), "photo")
        val second = Files.createLink(nested.resolve("copy [1].heic"), first)
        Files.createLink(root.resolve("source.ts"), first)
        Files.createLink(nested.resolve("source-copy.TS"), first)
        val report = temp.resolve("duplicates.md")
        val cli = CommandLine(DiskDeduplicator())

        assertEquals(0, cli.execute("-tf", root.toString(), "-rf", report.toString(), "-ms", "0"))
        assertTrue(records.any { it.level == Level.INFO && it.message.contains("Wrote 1 duplicate group(s)") })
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
        assertTrue(records.any { it.level == Level.SEVERE && it.message.contains("Report already exists") })
        assertEquals(reportText, Files.readString(report))
        assertEquals("photo", Files.readString(first))
        assertEquals("photo", Files.readString(second))
    }

    @Test
    fun `permission failures are warned and unrelated failures remain fatal`() {
        val skipped = mutableListOf<Path>()
        val visitor = MediaVisitor(temp, minimalSizeBytes = 0) { path, _ -> skipped.add(path) }
        val denied = temp.resolve("denied")
        val restricted = temp.resolve("restricted")
        assertEquals(FileVisitResult.CONTINUE, visitor.visitFileFailed(denied, AccessDeniedException(denied.toString())))
        assertEquals(
            FileVisitResult.CONTINUE,
            visitor.postVisitDirectory(restricted, FileSystemException(restricted.toString(), null, "Operation not permitted")),
        )
        val first = Files.writeString(temp.resolve("a.jpg"), "photo")
        val second = Files.createLink(temp.resolve("b.jpg"), first)
        visitor.visitFile(first, Files.readAttributes(first, BasicFileAttributes::class.java))
        visitor.visitFile(second, Files.readAttributes(second, BasicFileAttributes::class.java))
        assertEquals(listOf(denied, restricted), skipped)
        assertEquals(listOf(DuplicateGroup(5, listOf(first, second))), visitor.duplicates())
        assertFailsWith<AccessDeniedException> { visitor.visitFileFailed(temp, AccessDeniedException(temp.toString())) }
        assertFailsWith<IOException> { visitor.visitFileFailed(temp.resolve("broken"), IOException("disk error")) }
    }

    @Test
    fun `inaccessible subtree is reported while accessible duplicates are included`() {
        assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("posix"))
        val root = Files.createDirectory(temp.resolve("media"))
        val blocked = Files.createDirectory(root.resolve("blocked"))
        val first = Files.writeString(root.resolve("a.jpg"), "photo")
        Files.createLink(root.resolve("b.jpg"), first)
        val report = temp.resolve("report.md")
        val originalPermissions = Files.getPosixFilePermissions(blocked)
        try {
            Files.setPosixFilePermissions(blocked, emptySet<PosixFilePermission>())
            val denied = try {
                Files.newDirectoryStream(blocked).use { it.iterator().hasNext() }
                false
            } catch (_: AccessDeniedException) {
                true
            }
            assumeTrue(denied, "The current user can still read the directory")
            val cli = CommandLine(DiskDeduplicator())
            assertEquals(0, cli.execute("-tf", root.toString(), "-rf", report.toString(), "-ms", "0"))
            assertTrue(records.any { it.level == Level.WARNING && it.message.contains("Skipped $blocked") })
            val content = Files.readString(report)
            assertTrue(content.contains("This report is incomplete"))
            assertTrue(content.contains(blocked.toString().replace("_", "&#95;")))
            assertTrue(content.contains("# a.jpg (5 bytes)"))
            assertTrue(content.contains("b.jpg"))
        } finally {
            Files.setPosixFilePermissions(blocked, originalPermissions)
        }
    }
}

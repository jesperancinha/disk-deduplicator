package diskdeduplicator

import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Option
import picocli.CommandLine.Spec
import java.io.IOException
import java.io.Writer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.Callable
import kotlin.system.exitProcess

@Command(
    name = "disk-deduplicator",
    mixinStandardHelpOptions = true,
    version = ["disk-deduplicator 1.0-SNAPSHOT"],
    description = ["Report photos and videos with matching filesystem creation times and byte sizes."],
)
internal class DiskDeduplicator : Callable<Int> {
    @Option(names = ["-tf", "--top-folder"], required = true, paramLabel = "FOLDER", description = ["Folder to scan recursively."])
    private lateinit var topFolder: Path

    @Option(names = ["-rf", "--report-file"], defaultValue = "report.md", paramLabel = "FILE", description = ["New Markdown report (default: \${DEFAULT-VALUE})."])
    private lateinit var reportFile: Path

    @Spec
    private lateinit var spec: CommandSpec

    override fun call(): Int {
        val console = spec.commandLine()
        val root = topFolder.toAbsolutePath()
        val report = reportFile.toAbsolutePath()
        return try {
            if (!Files.readAttributes(root, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory) {
                console.err.println("Top folder must be a directory, not a file or symbolic link: $root")
                return CommandLine.ExitCode.USAGE
            }
            val groups = findDuplicates(root)
            Files.newBufferedWriter(report, CREATE_NEW, WRITE).use { writeReport(it, groups) }
            console.out.println("Wrote ${groups.size} duplicate group(s) to $report")
            CommandLine.ExitCode.OK
        } catch (_: FileAlreadyExistsException) {
            console.err.println("Report already exists and was not overwritten: $report")
            CommandLine.ExitCode.SOFTWARE
        } catch (error: IOException) {
            console.err.println("Could not complete the report: ${error.message ?: error}")
            CommandLine.ExitCode.SOFTWARE
        }
    }
}

private val mediaExtensions = setOf(
    "jpg", "jpeg", "jpe", "jfif", "png", "gif", "webp", "heic", "heif", "hif", "avif",
    "tif", "tiff", "bmp", "ico", "svg", "jxl", "jp2", "j2k", "dng", "cr2", "cr3", "nef",
    "nrw", "arw", "raf", "orf", "rw2", "pef", "srw", "raw",
    "mov", "mp4", "m4v", "mkv", "avi", "webm", "wmv", "mpg", "mpeg", "mpe", "m2v",
    "ts", "mts", "m2ts", "3gp", "3g2", "flv", "f4v", "vob", "ogv", "asf", "rm", "rmvb",
)

private data class FileIdentity(val creationTime: FileTime, val size: Long)

internal data class DuplicateGroup(val size: Long, val files: List<Path>)

internal fun findDuplicates(root: Path): List<DuplicateGroup> {
    val matches = mutableMapOf<FileIdentity, MutableList<Path>>()
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (attrs.isRegularFile && file.fileName.toString().substringAfterLast('.', "").lowercase() in mediaExtensions) {
                val identity = FileIdentity(attrs.creationTime(), attrs.size())
                matches.getOrPut(identity, ::mutableListOf).add(file)
            }
            return FileVisitResult.CONTINUE
        }
    })
    return matches.entries
        .filter { it.value.size > 1 }
        .map { (identity, files) -> DuplicateGroup(identity.size, files.sortedBy(Path::toString)) }
        .sortedBy { it.files.first().toString() }
}

private fun writeReport(writer: Writer, groups: List<DuplicateGroup>) {
    if (groups.isEmpty()) {
        writer.write("No duplicate photos or videos found.\n")
        return
    }

    groups.forEach { group ->
        writer.appendLine("# ${markdownText(group.files.first().fileName.toString())} (${group.size} bytes)")
        writer.appendLine()
        writer.appendLine("| # | File name | Directory |")
        writer.appendLine("| ---: | --- | --- |")
        group.files.forEachIndexed { index, file ->
            writer.appendLine("| ${index + 1} | ${markdownText(file.fileName.toString())} | ${markdownText(file.parent.toString())} |")
        }
        writer.appendLine()
    }
}

private fun markdownText(text: String): String = buildString {
    text.forEach { char ->
        when (char) {
            '\n' -> append("&#92;n")
            '\r' -> append("&#92;r")
            '\t' -> append("&#92;t")
            in "\\`*_[]<>()#!|~&" -> append("&#${char.code};")
            else -> append(char)
        }
    }
}

fun main(args: Array<String>) {
    exitProcess(CommandLine(DiskDeduplicator()).execute(*args))
}

package diskdeduplicator

import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import java.io.IOException
import java.io.Writer
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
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
import java.util.logging.Logger
import kotlin.system.exitProcess

private const val BYTES_PER_MEGABYTE = 1_000_000L
private const val DEFAULT_MINIMAL_SIZE_MB = 10L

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

    @Option(
        names = ["-ms", "--minimal-size"],
        defaultValue = "$DEFAULT_MINIMAL_SIZE_MB",
        paramLabel = "MB",
        description = ["Minimum file size in whole megabytes (1 MB = 1,000,000 bytes; default: \${DEFAULT-VALUE})."],
    )
    private var minimalSizeMb = DEFAULT_MINIMAL_SIZE_MB

    override fun call(): Int {
        val maxSizeMb = Long.MAX_VALUE / BYTES_PER_MEGABYTE
        if (minimalSizeMb !in 0..maxSizeMb) {
            logger.severe("--minimal-size must be between 0 and $maxSizeMb MB.")
            return CommandLine.ExitCode.USAGE
        }
        val root = topFolder.toAbsolutePath()
        val report = reportFile.toAbsolutePath()
        return try {
            if (!Files.readAttributes(root, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory) {
                logger.severe("Top folder must be a directory, not a file or symbolic link: $root")
                return CommandLine.ExitCode.USAGE
            }
            val skipped = mutableListOf<Path>()
            val groups = findDuplicates(root, minimalSizeMb * BYTES_PER_MEGABYTE) { path, error ->
                skipped.add(path)
                logger.warning("Skipped $path: ${error.message ?: error}. The report will be incomplete.")
            }
            Files.newBufferedWriter(report, CREATE_NEW, WRITE).use { writeReport(it, groups, skipped) }
            logger.info("Wrote ${groups.size} duplicate group(s) to $report")
            CommandLine.ExitCode.OK
        } catch (_: FileAlreadyExistsException) {
            logger.severe("Report already exists and was not overwritten: $report")
            CommandLine.ExitCode.SOFTWARE
        } catch (error: IOException) {
            logger.severe("Could not complete the report: ${error.message ?: error}")
            CommandLine.ExitCode.SOFTWARE
        }
    }

    private companion object {
        val logger: Logger = Logger.getLogger(DiskDeduplicator::class.java.name)
    }
}

private val mediaExtensions = setOf(
    "jpg", "jpeg", "jpe", "jfif", "png", "gif", "webp", "heic", "heif", "hif", "avif",
    "tif", "tiff", "bmp", "ico", "svg", "jxl", "jp2", "j2k", "dng", "cr2", "cr3", "nef",
    "nrw", "arw", "raf", "orf", "rw2", "pef", "srw", "raw",
    "mov", "mp4", "m4v", "mkv", "avi", "webm", "wmv", "mpg", "mpeg", "mpe", "m2v",
    "mts", "m2ts", "3gp", "3g2", "flv", "f4v", "vob", "ogv", "asf", "rm", "rmvb",
)

private data class FileIdentity(val creationTime: FileTime, val size: Long)

internal data class DuplicateGroup(val size: Long, val files: List<Path>)

internal fun findDuplicates(
    root: Path,
    minimalSizeBytes: Long,
    warn: (Path, IOException) -> Unit = { _, error -> throw error },
): List<DuplicateGroup> {
    val visitor = MediaVisitor(root, minimalSizeBytes, warn)
    Files.walkFileTree(root, visitor)
    return visitor.duplicates()
}

internal class MediaVisitor(
    private val root: Path,
    private val minimalSizeBytes: Long,
    private val warn: (Path, IOException) -> Unit,
) : SimpleFileVisitor<Path>() {
    private val matches = mutableMapOf<FileIdentity, MutableList<Path>>()

    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (attrs.isRegularFile && attrs.size() >= minimalSizeBytes &&
            file.fileName.toString().substringAfterLast('.', "").lowercase() in mediaExtensions
        ) {
            val identity = FileIdentity(attrs.creationTime(), attrs.size())
            matches.getOrPut(identity, ::mutableListOf).add(file)
        }
        return FileVisitResult.CONTINUE
    }

    override fun visitFileFailed(file: Path, error: IOException): FileVisitResult = handleFailure(file, error)

    override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult =
        if (error == null) FileVisitResult.CONTINUE else handleFailure(dir, error)

    private fun handleFailure(path: Path, error: IOException): FileVisitResult {
        val permissionDenied = error is AccessDeniedException ||
            (error is FileSystemException && error.reason == "Operation not permitted")
        if (path == root || !permissionDenied) throw error
        warn(path, error)
        return FileVisitResult.CONTINUE
    }

    fun duplicates(): List<DuplicateGroup> = matches.entries
        .filter { it.value.size > 1 }
        .map { (identity, files) -> DuplicateGroup(identity.size, files.sortedBy(Path::toString)) }
        .sortedBy { it.files.first().toString() }
}

private fun writeReport(writer: Writer, groups: List<DuplicateGroup>, skipped: List<Path>) {
    if (skipped.isNotEmpty()) {
        writer.appendLine("**Warning: This report is incomplete. Access was denied to:**")
        writer.appendLine()
        skipped.forEach { writer.appendLine("- ${markdownText(it.toString())}") }
        writer.appendLine()
    }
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

# Disk Deduplicator

A read-only media scanner for Java 25.

## Make commands

| Command         | Alias | Defaults                                            | Description                                                                                   |
|-----------------|-------|-----------------------------------------------------|-----------------------------------------------------------------------------------------------|
| `make build`    | None  | —                                                   | Builds the project and installs the CLI distribution.                                         |
| `make test`     | None  | —                                                   | Runs the test suite.                                                                          |
| `make run`      | None  | `TOP_FOLDER=build`, `REPORT_FILE=build/report.md`   | Scans a directory and writes a Markdown report. Override either variable on the command line. |
| `make run-home` | None  | Scan folder: `$HOME`; `REPORT_FILE=build/report.md` | Scans your home directory and enables Gradle stack traces on failure.                         |

For example:

```sh
make run TOP_FOLDER="/path/to/photos" REPORT_FILE="/path/to/duplicates.md"
```

## CLI options

You can also run the CLI directly with the included Gradle wrapper:

```sh
./gradlew run --args='-tf "/path/to/photos" -rf "/path/to/duplicates.md" -ms 25'
```

| Option                | Aliases | Default                                      | Description                                                                                                           |
|-----------------------|---------|----------------------------------------------|-----------------------------------------------------------------------------------------------------------------------|
| `--top-folder FOLDER` | `-tf`   | Required                                     | Recursively scans the specified folder.                                                                               |
| `--report-file FILE`  | `-rf`   | `report.md` in the current working directory | Writes a new Markdown report. The parent directory must exist, and existing files are not overwritten.                |
| `--minimal-size MB`   | `-ms`   | `10` MB                                      | Includes files at or above this size in whole megabytes (1 MB = 1,000,000 bytes). Use `0` to disable the size filter. |
| `--help`              | `-h`    | Off                                          | Shows usage and exits.                                                                                                |
| `--version`           | `-V`    | Off                                          | Shows the CLI version and exits.                                                                                      |

## Scan behavior

The scanner walks subdirectories without following symbolic links and recognizes common photo, camera RAW, and video
extensions case-insensitively, including HEIC, MOV, and MP4. It excludes `.ts` files because that extension is also used
for TypeScript; MPEG transport streams with `.mts` or `.m2ts` extensions are supported. Media selection is based on the
filename extension, not file contents. A match requires the exact same filesystem creation timestamp and size in bytes,
regardless of filename or extension. This is not a content comparison: distinct files can match, and copies with
different creation times will not. Creation time is whatever the filesystem reports, not the capture date stored in the
media.

When access to a file or subdirectory is denied, the scanner warns on standard error and continues. The report lists
skipped paths and is marked incomplete. An inaccessible top folder or another I/O error stops the scan.

Status messages, warnings, and errors use Java's built-in logging, which writes to standard error by default and can be
configured with a standard Java logging properties file.

Each Markdown section uses the first path's filename and byte size as its heading, then lists every matching path with
its filename and absolute directory. Entries are sorted by path. No media files are modified or deleted.

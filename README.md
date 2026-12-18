# Disk Deduplicator

A read-only media scanner for Java 25. Build, test, or scan the `build/` directory with Make:

```sh
make build
make test
make run
make run TOP_FOLDER="/path/to/photos" REPORT_FILE="/path/to/duplicates.md"
```

`make run` uses Gradle's `run` task and writes `build/report.md` by default. Choose a new report path for another run if that file already exists.

You can also run the CLI directly with the included Gradle wrapper:

```sh
./gradlew run --args='-tf "/path/to/photos" -rf "/path/to/duplicates.md"'
```

`-tf` / `--top-folder` is required. `-rf` / `--report-file` defaults to `report.md` in the current working directory. The report's parent directory must already exist, and the scanner refuses to overwrite an existing file. Use `--help` to see the CLI options.

The scanner walks subdirectories without following symbolic links and recognizes common photo, camera RAW, and video extensions case-insensitively, including HEIC, MOV, and MP4. It excludes `.ts` files because that extension is also used for TypeScript; MPEG transport streams with `.mts` or `.m2ts` extensions are supported. Media selection is based on the filename extension, not file contents. A match requires the exact same filesystem creation timestamp and size in bytes, regardless of filename or extension. This is not a content comparison: distinct files can match, and copies with different creation times will not. Creation time is whatever the filesystem reports, not the capture date stored in the media.

When access to a file or subdirectory is denied, the scanner warns on standard error and continues. The report lists skipped paths and is marked incomplete. An inaccessible top folder or another I/O error stops the scan.

Status messages, warnings, and errors use Java's built-in logging, which writes to standard error by default and can be configured with a standard Java logging properties file.

Each Markdown section uses the first path's filename and byte size as its heading, then lists every matching path with its filename and absolute directory. Entries are sorted by path. No media files are modified or deleted.

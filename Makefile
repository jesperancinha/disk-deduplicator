TOP_FOLDER ?= build
REPORT_FILE ?= build/report.md
export TOP_FOLDER REPORT_FILE

.PHONY: build test run

build:
	./gradlew build installDist

test:
	./gradlew test

run:
	./gradlew run --args="-tf \"$$TOP_FOLDER\" -rf \"$$REPORT_FILE\""

run-home:
	./gradlew run --args="-tf $$HOME -rf \"$$REPORT_FILE\"" -stacktrace

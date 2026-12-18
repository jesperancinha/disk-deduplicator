plugins {
    kotlin("jvm") version "2.4.21"
    application
}

group = "nl.ns.reisbegeleiding"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    implementation("info.picocli:picocli:4.7.7")
    testImplementation(kotlin("test"))
}

application {
    mainClass.set("diskdeduplicator.DiskDeduplicatorKt")
}

kotlin {
    jvmToolchain(25)
}

tasks.test {
    useJUnitPlatform()
}
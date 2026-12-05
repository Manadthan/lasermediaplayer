/*
 * DBZ — FEAT-004 : index d'un ISO de DVD distant (S3, Google Drive) ou local, en Kotlin pur (aucune dépendance
 * Android) : système de fichiers UDF / ISO 9660, IFO (titres, chapitres), identité DVDDiscID, état CSS, cache de clés
 * libdvdcss. Bibliothèque de l'appli (FEAT-006a/b) et outil en ligne de commande du labo (`installDist`).
 * Testable sur JVM sans SDK Android : ./gradlew :dbz-stream:test
 * Test « médias » sur un vrai ISO : -Pdbz.stream.iso=<ISO> [-Pdbz.stream.expected=<JSON du labo>] (sinon sauté).
 */
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization") version "2.4.21"     // = dbz-sync
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

application {
    mainClass.set("io.github.manadthan.dbzdvd.stream.IndexCliKt")
    applicationName = "dbz-stream"
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")  // = dbz-sync
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    for (p in listOf("dbz.stream.iso", "dbz.stream.expected")) {
        (findProperty(p) as String?)?.let { systemProperty(p, it) }
    }
    testLogging { events("failed", "skipped"); showStandardStreams = false }
}

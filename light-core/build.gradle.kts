/*
 * LMP Light (FEAT-030a) — cœur en Kotlin pur (aucune dépendance Android) : ouverture d'un ISO de DVD (IFO, PGC,
 * cellules), chronologie d'un épisode, démuxeur MPEG-2 (vidéo seule), règle matériel / logiciel des décodeurs,
 * navigation Google Drive, lignes du journal. Réutilise plus-stream (ByteSource, UDF, Drive, OAuth) et plus-sync
 * (disposition Pony Canyon) tels quels.
 * Testable sur JVM sans SDK Android : ./gradlew :light-core:test
 * Tests « médias » : -Plight.iso=<ISO de référence> [-Plight.cells=<JSON de tools/dvd_cells.py --json>] (sinon sautés).
 */
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("ru.vyarus.animalsniffer") version "2.0.1"      // usine : API Android 28 (minSdk de Light, voir fin de fichier)
    kotlin("jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    signature("com.toasttab.android:gummy-bears-api-28:0.12.0@signature")
    api(project(":plus-stream"))
    api(project(":plus-sync"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")  // = plus-stream
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    for (p in listOf("light.iso", "light.cells", "light.report", "light.flacreport", "light.debug", "light.subtitles")) {
        (findProperty(p) as String?)?.let { systemProperty(p, it) }
    }
    maxHeapSize = "1g"
    testLogging { events("failed", "skipped"); showStandardStreams = true }
}

/* Usine : le code tourne sur Android 9 (minSdk 28 de Light) ; Animal Sniffer compare le bytecode principal à la
 * signature Android API 28 (gummy-bears) : `check` échoue sur un appel absent d'Android 9. Tests JVM non contrôlés. */
animalsniffer {
    sourceSets = listOf(project.sourceSets.getByName("main"))
}

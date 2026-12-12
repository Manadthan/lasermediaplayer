/*
 * Plus — FEAT-004 : index d'un ISO de DVD distant (S3, Google Drive) ou local, en Kotlin pur (aucune dépendance
 * Android) : système de fichiers UDF / ISO 9660, IFO (titres, chapitres), identité DVDDiscID, état CSS, cache de clés
 * libdvdcss. Bibliothèque de l'appli (FEAT-006a/b) et outil en ligne de commande du labo (`installDist`).
 * Testable sur JVM sans SDK Android : ./gradlew :plus-stream:test
 * Test « médias » sur un vrai ISO : -Pplus.stream.iso=<ISO> [-Pplus.stream.expected=<JSON du labo>] (sinon sauté).
 */
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("ru.vyarus.animalsniffer") version "2.0.1"      // usine : API Android 23 (voir fin de fichier)
    kotlin("jvm")
    kotlin("plugin.serialization") version "2.5.0"     // = plus-sync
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
    mainClass.set("io.github.manadthan.lmpplus.stream.IndexCliKt")
    applicationName = "plus-stream"
}

dependencies {
    signature("com.toasttab.android:gummy-bears-api-23:0.12.0@signature")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")  // = plus-sync
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    for (p in listOf("plus.stream.iso", "plus.stream.expected", "plus.update.live")) {   // plus.update.live : FEAT-017 A3
        (findProperty(p) as String?)?.let { systemProperty(p, it) }
    }
    testLogging { events("failed", "skipped"); showStandardStreams = false }
}

/* Usine : le code tourne aussi sur Android 6 (minSdk 23 de l'appli) ; aucun test JVM ne voit un appel d'API absent
 * d'Android 6 (FEAT-006a1 : CompletableFuture API 24, InputStream.readNBytes API 33). Animal Sniffer compare le bytecode
 * principal à la signature Android API 23 (gummy-bears) : `check` échoue sur un tel appel. Tests JVM non contrôlés. */
animalsniffer {
    sourceSets = listOf(project.sourceSets.getByName("main"))
}

/*
 * Plus — moteur de synchro FLAC en Kotlin pur (aucune dépendance Android) : SyncPolicy et FlacSyncCore
 * (FlacSync V2.1), modèles du catalogue Pony Canyon. Copiés à l'identique de dbz-dvd-player v4.0.2 (897337f).
 * Testable sur JVM sans SDK Android : ./gradlew :plus-sync:test
 * Versions déclarées ici (et non dans gradle/libs.versions.toml) pour ne pas modifier les fichiers amont.
 */
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("ru.vyarus.animalsniffer") version "2.0.1"      // usine : API Android 23 (voir fin de fichier)
    kotlin("jvm")                                       // KGP déjà sur le classpath (plugin compose de l'amont)
    kotlin("plugin.serialization") version "2.4.21"     // = version Kotlin de l'amont (libs.versions.toml)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    signature("com.toasttab.android:gummy-bears-api-23:0.12.0@signature")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")  // = dbz-dvd-player v4.0.2
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")              // StateFlow de FlacSyncCore (= coroutines de l'amont)
    testImplementation("junit:junit:4.13.2")
}

/* Usine : le code tourne aussi sur Android 6 (minSdk 23 de l'appli) ; aucun test JVM ne voit un appel d'API absent
 * d'Android 6 (FEAT-006a1 : CompletableFuture API 24, InputStream.readNBytes API 33). Animal Sniffer compare le bytecode
 * principal à la signature Android API 23 (gummy-bears) : `check` échoue sur un tel appel. Tests JVM non contrôlés. */
animalsniffer {
    sourceSets = listOf(project.sourceSets.getByName("main"))
}

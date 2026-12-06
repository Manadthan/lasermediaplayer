/*
 * Plus — moteur de synchro FLAC en Kotlin pur (aucune dépendance Android) : SyncPolicy et FlacSyncCore
 * (FlacSync V2.1), modèles du catalogue Pony Canyon. Copiés à l'identique de dbz-dvd-player v4.0.2 (897337f).
 * Testable sur JVM sans SDK Android : ./gradlew :plus-sync:test
 * Versions déclarées ici (et non dans gradle/libs.versions.toml) pour ne pas modifier les fichiers amont.
 */
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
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
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")  // = dbz-dvd-player v4.0.2
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")              // StateFlow de FlacSyncCore (= coroutines de l'amont)
    testImplementation("junit:junit:4.13.2")
}

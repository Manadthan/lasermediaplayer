/*
 * DBZ — partie Android : lecteur FLAC externe synchronisé (FlacSyncEngine, Media3), catalogue Pony Canyon
 * (SAF), préférences, presets vidéo. Copié à l'identique de dbz-dvd-player v4.0.2 (897337f) à l'étape M2a.
 * Versions déclarées ici pour ne pas modifier gradle/libs.versions.toml (amont).
 * Media3 reste en 1.5.1 (version réglée avec FlacSync V2.1) : toute montée se fait à part, mesurée par le labo.
 */
plugins {
    id("com.android.library")                           // AGP déjà sur le classpath (plugin application de l'amont)
    kotlin("plugin.serialization") version "2.4.21"
}

android {
    namespace = "io.github.manadthan.dbzdvd"
    compileSdk = 37
    defaultConfig { minSdk = 23 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":dbz-sync"))
    api(project(":dbz-stream"))                         // FEAT-006a1 : ISO lus en flux (S3), flavor dbz seulement
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation(libs.androidx.core.ktx)              // FileProvider (export des journaux)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation(libs.kotlinx.coroutines.android)
    testImplementation("junit:junit:4.13.2")
}

// FEAT-006a1 A4 : test « médias » sur l'ISO de référence, -Pdbz.stream.iso=<ISO> (sauté sinon)
tasks.withType<Test>().configureEach {
    (findProperty("dbz.stream.iso") as String?)?.let { systemProperty("dbz.stream.iso", it) }
}

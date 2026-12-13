/*
 * Plus — partie Android : lecteur FLAC externe synchronisé (FlacSyncEngine, Media3), catalogue Pony Canyon
 * (SAF), préférences, presets vidéo. Copié à l'identique de dbz-dvd-player v4.0.2 (897337f) à l'étape M2a.
 * Versions déclarées ici pour ne pas modifier gradle/libs.versions.toml (amont).
 * Media3 reste en 1.5.1 (version réglée avec FlacSync V2.1) : toute montée se fait à part, mesurée par le labo.
 */
plugins {
    id("com.android.library")                           // AGP déjà sur le classpath (plugin application de l'amont)
    kotlin("plugin.serialization") version "2.5.0"
}

android {
    namespace = "io.github.manadthan.lmpplus"
    compileSdk = 37
    defaultConfig {
        minSdk = 23
        // FEAT-007b : bibliothèque native plusdisc (copie d'un disque), mêmes ABI que l'AAR libVLC
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    /* FEAT-007b : lecture des secteurs du lecteur USB (liblaser + libdvdcss trouvés dans le libvlc.so de l'AAR à
     * l'exécution, aucun lien à la compilation) — src/main/cpp. NDK et CMake installés par le labo / la CI. */
    ndkVersion = "29.0.14206865"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    /* Usine : appels d'API absents d'Android 6 (minSdk 23) dans ce module : ./gradlew :plus:lintDebug, règle NewApi
     * seule, en erreur. Les modules JVM plus-sync / plus-stream sont contrôlés par Animal Sniffer (signature API 23). */
    lint {
        checkOnly += "NewApi"
        error += "NewApi"
        abortOnError = true
    }
}

dependencies {
    api(project(":plus-sync"))
    api(project(":plus-stream"))                         // FEAT-006a1 : ISO lus en flux (S3), flavor plus seulement
    // FEAT-006b : connexion Google d'Android (AuthorizationClient, portée drive.readonly), flavor plus seulement
    api("com.google.android.gms:play-services-auth:21.3.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")   // = media3 de l'amont (media3-session 1.11.1) : version réellement résolue
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation(libs.androidx.core.ktx)              // FileProvider (export des journaux)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation(libs.kotlinx.coroutines.android)
    testImplementation("junit:junit:4.13.2")
}

// FEAT-006a1 A4 : test « médias » sur l'ISO de référence, -Pplus.stream.iso=<ISO> (sauté sinon)
tasks.withType<Test>().configureEach {
    (findProperty("plus.stream.iso") as String?)?.let { systemProperty("plus.stream.iso", it) }
}

/*
 * LMP Light (FEAT-030a) — seconde appli : lecture d'ISO de DVD (vidéo MPEG-2 par MediaCodec, Media3) depuis Google
 * Drive, sans libVLC, sans FlacSync. Cible Galaxy Tab S3 (Android 9). Ne dépend ni de :app ni de :plus.
 * FEAT-030a2 : décodeur intégré (FFmpeg `mpeg2video` réduit, LGPL 2.1) quand l'appareil n'a pas de décodeur MPEG-2
 * MediaCodec — liblmplight.so (arm64-v8a, src/main/cpp) liée à FFmpeg construit par ffmpeg/build.sh (archive épinglée
 * par SHA-256, cache hors Git : $LMP_FFMPEG_CACHE, sinon ~/.cache/lmplight-ffmpeg). Même code C compilé pour l'hôte
 * (tâche hostNative) : bibliothèque chargée par les tests JVM (A1 / A2, propriété light.native).
 * Versions déclarées ici (et non dans gradle/libs.versions.toml) pour ne pas modifier les fichiers amont.
 * Numérotation (FEAT-030a Q3) : versionCode = celui de Plus pour le même commit (nombre de commits + 10),
 * versionName = 0.1.0-light.<n>-<commit>[-debug].
 */
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")                       // AGP déjà sur le classpath (plugin application de l'amont)
}

fun git(vararg args: String) = providers.exec { commandLine("git", *args); isIgnoreExitValue = true }
    .standardOutput.asText.map { it.trim() }.getOrElse("")
val shallow = git("rev-parse", "--is-shallow-repository") == "true"
val lightBuild = git("rev-list", "--count", "HEAD").toIntOrNull()?.takeUnless { shallow }?.plus(10) ?: 1   // = plusBuildOffset de :app
val lightCommit = git("rev-parse", "--short=7", "HEAD").ifEmpty { "local" } + if (shallow) "-shallow" else ""

/* FEAT-030a2 — FFmpeg réduit : préfixes d'installation dans le cache, nommés d'après l'empreinte de build.sh. */
val ndkVersionLight = "29.0.14206865"                    // = :plus, installé par le labo et la CI
val ffmpegScript = file("ffmpeg/build.sh")
val ffmpegCache = providers.environmentVariable("LMP_FFMPEG_CACHE")
    .getOrElse(System.getProperty("user.home") + "/.cache/lmplight-ffmpeg")
val ffmpegId = MessageDigest.getInstance("SHA-256").digest(ffmpegScript.readBytes())
    .joinToString("") { "%02x".format(it) }.take(12)
fun ffmpegPrefix(target: String) = "$ffmpegCache/$target-$ffmpegId"

/* FEAT-031a — libdvdread 6.1.3 + libdvdnav 6.1.1 (GPLv2) : même logique de cache hors Git. */
val dvdnavScript = file("dvdnav/build.sh")
val dvdnavCache = providers.environmentVariable("LMP_DVDNAV_CACHE")
    .getOrElse(System.getProperty("user.home") + "/.cache/lmplight-dvdnav")
val dvdnavId = MessageDigest.getInstance("SHA-256").digest(dvdnavScript.readBytes())
    .joinToString("") { "%02x".format(it) }.take(12)
fun dvdnavPrefix(target: String) = "$dvdnavCache/$target-$dvdnavId"

val sdkDir: String = run {
    val p = Properties()
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { p.load(it) }
    p.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: ""
}

android {
    namespace = "io.github.manadthan.lmplight"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.manadthan.lmplight"
        minSdk = 28
        targetSdk = 37
        versionCode = lightBuild
        versionName = "0.1.0-light.$lightBuild-$lightCommit"
        ndk { abiFilters += listOf("arm64-v8a") }       // liblmplight.so (FEAT-030a2 + 031a) : arm64 seulement
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DFFMPEG_PREFIX=${ffmpegPrefix("android-arm64")}",
                    "-DDVDNAV_PREFIX=${dvdnavPrefix("android-arm64")}",
                    "-DANDROID_STL=none",
                )
            }
        }
    }
    ndkVersion = ndkVersionLight
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true                       // R8 (FEAT-030a A4 : APK ≤ 8 Mo)
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // installable telle quelle : clé de debug (la clé stable du labo / de la CI quand elle est installée)
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    lint {
        checkOnly += "NewApi"
        error += "NewApi"
        abortOnError = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true          // android.util.Log de Media3 dans les tests JVM
        unitTests.all { t ->
            for (p in listOf("light.iso", "light.flac", "light.flacreport", "light.ffmpeg", "light.mpeg2report", "light.fieldclips")) {
                (findProperty(p) as String?)?.let { t.systemProperty(p, it) }
            }
            // FEAT-030a2 + 031a : bibliothèque hôte (FFmpeg + libdvdnav) pour les tests JVM
            t.dependsOn("hostNative")
            t.systemProperty("light.native", layout.buildDirectory.file("host-native/liblmplight.so").get().asFile.absolutePath)
            t.maxHeapSize = "1g"
        }
    }
    packaging {
        resources.excludes += listOf("META-INF/*.kotlin_module", "META-INF/versions/**", "kotlin/**", "DebugProbesKt.bin")
    }
}

/* Nom des APK : LMPLight-<versionName>.apk (registre du labo, releases light-*). */
androidComponents {
    onVariants { v ->
        // licences de FFmpeg (LGPL 2.1) et libdvdread/libdvdnav (GPLv2) dans l'APK : assets/licenses/
        v.sources.assets?.addGeneratedSourceDirectory(ffmpegLicenseAssets, FfmpegLicenses::outputDir)
        v.sources.assets?.addGeneratedSourceDirectory(dvdnavLicenseAssets, DvdnavLicenses::outputDir)
        // FEAT-030b Q2 : catalogue embarqué de Plus (Vol. 1 et 18), copié au build — une seule source
        v.sources.assets?.addGeneratedSourceDirectory(plusCatalogAsset, PlusCatalog::outputDir)
        // FEAT-102 : réseaux d'Anime4K de Plus (taille M) et de la page web (taille VL), copiés au build — une seule source
        v.sources.assets?.addGeneratedSourceDirectory(anime4kAssets, Anime4kAssets::outputDir)
        v.outputs.forEach { out ->
            (out as? com.android.build.api.variant.impl.VariantOutputImpl)?.outputFileName?.set(out.versionName.map { "LMPLight-$it.apk" })
        }
    }
}

/* FEAT-030a2 — FFmpeg pour l'APK (arm64), avant la configuration CMake d'AGP. */
val ffmpegAndroid = tasks.register<Exec>("ffmpegAndroid") {
    group = "build"
    description = "FFmpeg réduit (mpeg2video, ac3) pour arm64-v8a — light/ffmpeg/build.sh"
    inputs.file(ffmpegScript)
    commandLine("bash", ffmpegScript.absolutePath, "android-arm64", ffmpegPrefix("android-arm64"))
    environment("ANDROID_NDK_HOME", "$sdkDir/ndk/$ndkVersionLight")
}

/* FEAT-031a — libdvdread + libdvdnav pour l'APK (arm64). */
val dvdnavAndroid = tasks.register<Exec>("dvdnavAndroid") {
    group = "build"
    description = "libdvdread + libdvdnav pour arm64-v8a — light/dvdnav/build.sh"
    inputs.file(dvdnavScript)
    commandLine("bash", dvdnavScript.absolutePath, "android-arm64", dvdnavPrefix("android-arm64"))
    environment("ANDROID_NDK_HOME", "$sdkDir/ndk/$ndkVersionLight")
}

/* Licence de FFmpeg copiée dans les assets générés (texte LGPL, URL et empreinte des sources, ligne configure). */
abstract class FfmpegLicenses : DefaultTask() {
    @get:Input abstract val prefix: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun copy() {
        val out = outputDir.get().asFile.resolve("licenses")
        out.deleteRecursively(); out.mkdirs()
        File(prefix.get(), "licenses").listFiles()?.forEach { it.copyTo(File(out, it.name), overwrite = true) }
    }
}
val ffmpegLicenseAssets = tasks.register<FfmpegLicenses>("ffmpegLicenseAssets") {
    dependsOn(ffmpegAndroid)
    prefix.set(ffmpegPrefix("android-arm64"))
}

abstract class DvdnavLicenses : DefaultTask() {
    @get:Input abstract val prefix: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun copy() {
        val out = outputDir.get().asFile.resolve("licenses")
        out.deleteRecursively(); out.mkdirs()
        File(prefix.get(), "licenses").listFiles()?.forEach { it.copyTo(File(out, it.name), overwrite = true) }
    }
}
val dvdnavLicenseAssets = tasks.register<DvdnavLicenses>("dvdnavLicenseAssets") {
    dependsOn(dvdnavAndroid)
    prefix.set(dvdnavPrefix("android-arm64"))
}

/* FEAT-030b — catalogue embarqué de Plus (`plus/src/main/assets/default_catalog.json`) dans les assets de Light. */
abstract class PlusCatalog : DefaultTask() {
    @get:InputFile abstract val catalog: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun copy() {
        val out = outputDir.get().asFile
        out.mkdirs()
        catalog.get().asFile.copyTo(File(out, "default_catalog.json"), overwrite = true)
    }
}
val plusCatalogAsset = tasks.register<PlusCatalog>("plusCatalogAsset") {
    catalog.set(rootProject.file("plus/src/main/assets/default_catalog.json"))
}

/* FEAT-102 — shaders d'Anime4K (bloc97, licence MIT jointe) ; FEAT-106 — agrandissement FSR de Plus (AMD, licence MIT dans src/main/assets/licenses). */
abstract class Anime4kAssets : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val folders: ConfigurableFileCollection
    @get:InputFile abstract val license: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun copy() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        folders.files.forEach { it.copyRecursively(File(out, "shaders/${it.name}")) }
        license.get().asFile.copyTo(File(out, "licenses/${license.get().asFile.name}"))
    }
}
val anime4kAssets = tasks.register<Anime4kAssets>("anime4kAssets") {
    val plusShaders = rootProject.file("plus/src/main/assets/shaders"); val webShaders = rootProject.file("light-web/shaders")
    folders.from(File(plusShaders, "anime4k_restore_cnn"), File(plusShaders, "anime4k_cnn"), File(webShaders, "anime4k_restore_vl"), File(webShaders, "anime4k_cnn_vl"),
        File(plusShaders, "fsr_easu.frag"))
    license.set(File(webShaders, "Anime4K-LICENSE.txt"))
}

/* FEAT-030a2 + 031a — bibliothèque hôte des tests JVM : FFmpeg hôte + libdvdnav hôte + le même CMakeLists. */
val ffmpegHost = tasks.register<Exec>("ffmpegHost") {
    group = "build"
    description = "FFmpeg réduit (mpeg2video, ac3) pour l'hôte — tests JVM A1 / A2"
    inputs.file(ffmpegScript)
    commandLine("bash", ffmpegScript.absolutePath, "host", ffmpegPrefix("host"))
}
val dvdnavHost = tasks.register<Exec>("dvdnavHost") {
    group = "build"
    description = "libdvdread + libdvdnav pour l'hôte — tests JVM FEAT-031a"
    inputs.file(dvdnavScript)
    commandLine("bash", dvdnavScript.absolutePath, "host", dvdnavPrefix("host"))
}
val hostNative = tasks.register<Exec>("hostNative") {
    group = "build"
    description = "liblmplight.so pour l'hôte (tests JVM MPEG-2 + libdvdnav)"
    dependsOn(ffmpegHost, dvdnavHost)
    val out = layout.buildDirectory.dir("host-native").get().asFile
    inputs.dir("src/main/cpp")
    inputs.file(ffmpegScript)
    inputs.file(dvdnavScript)
    outputs.file(File(out, "liblmplight.so"))
    val cmake = "$sdkDir/cmake/3.22.1/bin"
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("bash", "-ec", """
        "$cmake/cmake" -S "${file("src/main/cpp")}" -B "$out" -G Ninja -DCMAKE_MAKE_PROGRAM="$cmake/ninja"           -DCMAKE_BUILD_TYPE=Release -DFFMPEG_PREFIX="${ffmpegPrefix("host")}" -DDVDNAV_PREFIX="${dvdnavPrefix("host")}" > "$out.log"
        "$cmake/cmake" --build "$out" >> "$out.log"
    """.trimIndent())
    doFirst { out.mkdirs() }
}

tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) dependsOn(ffmpegAndroid, dvdnavAndroid)
}

dependencies {
    implementation(project(":light-core"))
    implementation("androidx.media3:media3-exoplayer:1.11.1")   // = media3 de Plus (version réellement résolue)
    implementation("androidx.recyclerview:recyclerview:1.4.0")  // FEAT-047 : rangées et grille de l'accueil
    testImplementation("junit:junit:4.13.2")
}

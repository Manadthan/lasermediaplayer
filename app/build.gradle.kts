import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    /* AGP 9 compiles Kotlin itself: no Kotlin Android plugin. */
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val appVersion = "0.2.3"

/* Laser Media Player Plus (flavor plus) : numéro de build et commit, lus dans git (docs/dbz/VERSIONING.md).
 * Clone superficiel (CI sans fetch-depth: 0) : décompte impossible, version marquée « -shallow ». */
fun git(vararg args: String) = providers.exec { commandLine("git", *args); isIgnoreExitValue = true }
    .standardOutput.asText.map { it.trim() }.getOrElse("")
val plusShallow = git("rev-parse", "--is-shallow-repository") == "true"
/* Décalage de continuité après fusion en squash des PR #14-#16 (APK 151 déjà installé sur RP6). */
val plusBuildOffset = 10
val plusBuild = git("rev-list", "--count", "HEAD").toIntOrNull()?.takeUnless { plusShallow }?.plus(plusBuildOffset) ?: 1
val plusCommit = git("rev-parse", "--short=7", "HEAD").ifEmpty { "local" } + if (plusShallow) "-shallow" else ""

/* F-Droid's build, asked for with -Pfdroid: F-Droid updates the app, which
 * then does not look for its releases itself. Without it, the build released
 * on GitHub. */
val fdroid = providers.gradleProperty("fdroid").isPresent

/* libaacs in the APK, asked for with -Plibaacs: built beforehand by
 * external/build-libaacs.sh into app/libaacs/<abi>/libaacs.so. Without it,
 * AACS discs need the libaacs provider APK. */
val libaacs = providers.gradleProperty("libaacs").isPresent

/* The ABIs of the libVLC AAR - and of libaacs. */
val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
if (libaacs) {
    val missing = abis.filter { !file("libaacs/$it/libaacs.so").isFile }
    if (missing.isNotEmpty())
        throw GradleException("-Plibaacs: no libaacs.so for ${missing.joinToString()} in " +
                "app/libaacs - run external/build-libaacs.sh first")
}

/* The release key, from keystore.properties at the project's root - not in
 * git: storeFile, storePassword, keyAlias, keyPassword. Without it, a
 * release build comes out unsigned. */
val keystore = rootProject.file("keystore.properties").takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use { load(it) } } }

/* The APKs' and bundles' names: LaserMediaPlayer-0.2.0-release.apk rather
 * than app-release.apk - LaserMediaPlayer-0.2.0-fdroid-release.apk for
 * F-Droid's build, -libaacs- with libaacs in the APK. */
base {
    archivesName = "LaserMediaPlayer-$appVersion" + (if (fdroid) "-fdroid" else "") +
            (if (libaacs) "-libaacs" else "")
}

android {
    namespace = "io.github.pierrebog.lasermediaplayer"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.pierrebog.lasermediaplayer"
        minSdk = 23
        targetSdk = 37
        versionCode = 2
        versionName = appVersion
        buildConfigField("boolean", "UPDATE_CHECK", (!fdroid).toString())
        buildConfigField("boolean", "LIBAACS_BUNDLED", libaacs.toString())
        ndk {
            //noinspection ChromeOsAbiSupport
            abiFilters += abis
        }
    }

    /* Plus (docs/dbz/SOCLE-PATCHES.md) : "stock" = Laser Media Player d'origine, "plus" = Laser Media Player Plus (piste
     * audio externe synchronisée, bibliothèque cloud…) ; identifiants distincts, installables côte à côte. */
    flavorDimensions += "edition"
    productFlavors {
        create("stock") { dimension = "edition" }
        create("plus") {
            dimension = "edition"
            applicationId = "io.github.manadthan.dbzlaser"   // inchangé : préférences et dossier conservés
            /* Laser Media Player Plus : chaque build est numéroté (docs/dbz/VERSIONING.md).
             * versionCode = nombre de commits de HEAD (croît à chaque commit de dbz/main : un APK plus récent
             * s'installe par-dessus le précédent) ; versionName = 0.2.1-plus.<n>-<commit>[-debug]. */
            versionCode = plusBuild
            versionNameSuffix = "-plus.$plusBuild-$plusCommit"
            /* Pas de proposition de mise à jour vers les releases de Laser Media Player (autre application). */
            buildConfigField("boolean", "UPDATE_CHECK", "false")
        }
    }

    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = rootProject.file(keystore.getProperty("storeFile"))
            storePassword = keystore.getProperty("storePassword")
            keyAlias = keystore.getProperty("keyAlias")
            keyPassword = keystore.getProperty("keyPassword")
        }
    }

    buildTypes {
        /* Installable beside the release: its own package, files and
         * settings, and its own name in the launcher (src/debug/res). */
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        /* libvlc.so is large; keep it compressed in the APK. Extracted on
         * install, into the native library directory, as libaacs.so is
         * looked for (NativeEnvironment). */
        jniLibs.useLegacyPackaging = true
    }
    /* libaacs.so beside libVLC's libraries. */
    if (libaacs) sourceSets.getByName("main") {
        jniLibs.directories.add("libaacs")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    /* libVLC 4 built by libvlcjni with laser, liblaser, libdvdcss and
     * libaacs support - see app/libs/README.md. */
    implementation(files("libs/libvlc-release.aar"))
    implementation(libs.androidx.annotation)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    /* The player's media session: system controls, media keys, headsets. */
    implementation(libs.androidx.media3.session)
    debugImplementation(libs.androidx.compose.ui.tooling)
    "plusImplementation"(project(":plus"))   // Plus (docs/dbz/SOCLE-PATCHES.md)
    testImplementation("org.json:json:20250517")   // FEAT-067 : org.json d'Android est vide dans les tests JVM
    testImplementation("junit:junit:4.13.2")   // FEAT-002 : tests JVM du socle (docs/dbz/SOCLE-PATCHES.md)
}

/* Laser Media Player Plus : APK nommé d'après sa version, LaserMediaPlayerPlus-0.2.1-plus.<n>-<commit>-debug.apk. */
androidComponents {
    onVariants(selector().withFlavor("edition" to "plus")) { variant ->
        variant.outputs.forEach { out ->
            (out as? com.android.build.api.variant.impl.VariantOutputImpl)?.outputFileName?.set(
                out.versionName.map { "LaserMediaPlayerPlus-$it.apk" })
        }
    }
}

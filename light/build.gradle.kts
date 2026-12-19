/*
 * LMP Light (FEAT-030a) — seconde appli : lecture d'ISO de DVD (vidéo MPEG-2 par MediaCodec, Media3) depuis Google
 * Drive, sans libVLC, sans FlacSync. Cible Galaxy Tab S3 (Android 9). Ne dépend ni de :app ni de :plus.
 * Versions déclarées ici (et non dans gradle/libs.versions.toml) pour ne pas modifier les fichiers amont.
 * Numérotation (FEAT-030a Q3) : versionCode = celui de Plus pour le même commit (nombre de commits + 4),
 * versionName = 0.1.0-light.<n>-<commit>[-debug].
 */
plugins {
    id("com.android.application")                       // AGP déjà sur le classpath (plugin application de l'amont)
}

fun git(vararg args: String) = providers.exec { commandLine("git", *args); isIgnoreExitValue = true }
    .standardOutput.asText.map { it.trim() }.getOrElse("")
val shallow = git("rev-parse", "--is-shallow-repository") == "true"
val lightBuild = git("rev-list", "--count", "HEAD").toIntOrNull()?.takeUnless { shallow }?.plus(4) ?: 1   // = plusBuildOffset de :app
val lightCommit = git("rev-parse", "--short=7", "HEAD").ifEmpty { "local" } + if (shallow) "-shallow" else ""

android {
    namespace = "io.github.manadthan.lmplight"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.manadthan.lmplight"
        minSdk = 28
        targetSdk = 37
        versionCode = lightBuild
        versionName = "0.1.0-light.$lightBuild-$lightCommit"
        ndk { abiFilters += listOf("arm64-v8a") }       // aucune bibliothèque native aujourd'hui ; cible arm64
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
            (findProperty("light.iso") as String?)?.let { t.systemProperty("light.iso", it) }
        }
    }
    packaging {
        resources.excludes += listOf("META-INF/*.kotlin_module", "META-INF/versions/**", "kotlin/**", "DebugProbesKt.bin")
    }
}

/* Nom des APK : LMPLight-<versionName>.apk (registre du labo, releases light-*). */
androidComponents {
    onVariants { v ->
        v.outputs.forEach { out ->
            (out as? com.android.build.api.variant.impl.VariantOutputImpl)?.outputFileName?.set(out.versionName.map { "LMPLight-$it.apk" })
        }
    }
}

dependencies {
    implementation(project(":light-core"))
    implementation("androidx.media3:media3-exoplayer:1.11.1")   // = media3 de Plus (version réellement résolue)
    testImplementation("junit:junit:4.13.2")
}

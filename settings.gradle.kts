pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "LaserMediaPlayer"
include(":app")
include(":plus-sync")   // Plus (docs/dbz/SOCLE-PATCHES.md)
include(":plus")        // Plus (docs/dbz/SOCLE-PATCHES.md)
include(":plus-stream") // Plus FEAT-004 (docs/dbz/SOCLE-PATCHES.md)
include(":light-core", ":light") // LMP Light FEAT-030a (docs/dbz/SOCLE-PATCHES.md)

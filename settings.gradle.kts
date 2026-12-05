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
include(":dbz-sync")   // DBZ (docs/dbz/SOCLE-PATCHES.md)
include(":dbz")        // DBZ (docs/dbz/SOCLE-PATCHES.md)
include(":dbz-stream") // DBZ FEAT-004 (docs/dbz/SOCLE-PATCHES.md)

// Stage 6 root settings — CONTRACTS §10: Gradle 9.9.2 + AGP 8.7.x + Kotlin 2.0.21.
// Repositories are declared here (google() then mavenCentral()) so every module,
// including future feature/platform modules owned by other teams, resolves
// identically. CONTRACTS §10: "Repo resolution: google(), mavenCentral()."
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

// ASSUMPTION (CONTRACTS §10 does not fix a module graph): single-app module "app";
// future modules from teams B–J are expected to be added by the integration lead.
rootProject.name = "wormhole-android"
include(":app")
include(":ui")

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.8.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Optional sandbox/mirror override: create a file named
        // local.repositories.gradle.kts next to this settings file listing
        // one extra repository URL per line (comments start with //). It is
        // gitignored so CI and developer machines resolve from the canonical
        // repositories.
        val localRepos = rootDir.resolve("local.repositories.gradle.kts")
        if (localRepos.exists()) {
            localRepos.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("//") }
                .forEach { url -> maven(url) }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "dVPN-Android"

include(":app")
include(":core:solana")
include(":core:sentinel")
include(":core:vpn")
include(":core:wallet")

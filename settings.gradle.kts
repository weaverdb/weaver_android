pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        mavenLocal()
    }
}

rootProject.name = "dblib"
includeBuild("weaverdb") {
    // Substitution key for :connect17. The Android library bundles that jar
    // and does not publish an org.weaverdb:weaverdb dependency.
    dependencySubstitution {
        substitute(module("org.weaverdb:weaverdb")).using(project(":connect17"))
    }
}
include(":android")
include(":example")

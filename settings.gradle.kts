@file:Suppress("UnstableApiUsage")

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        // Google/Firebase/GMS/Androidx libraries
        // Don't use exclusiveContent for androidx libraries so that snapshots work.
        google {
            content {
                includeGroupByRegex("android.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("org\\.chromium.*")
            }
        }
        // For Gradle plugins only. Last because proxies to mavenCentral.
        gradlePluginPortal()
    }

    // For local development.
//    includeBuild("../fluxo-bcv-js")
//    includeBuild("../fluxo-kmp-conf")
}

plugins {
    // https://plugins.gradle.org/plugin/com.gradle.develocity
    id("com.gradle.develocity") version "4.6.2"
    // https://github.com/Kotlin/kotlinx-kover/releases
    // Coverage of every module, aggregated at the root. It instruments only with -Pkover (the CI
    // jvm lane, updateBaseline), so ordinary builds pay nothing; then check runs koverVerify, and
    // fluxo-kmp-conf adds koverLog, which this plugin lacks.
    id("org.jetbrains.kotlinx.kover.aggregation") version "0.9.11"
}

kover {
    reports {
        // conformance-test is test support shipped as main code; counting it would inflate coverage.
        excludedProjects.add(":conformance-test")
        // It measures the library; running it proves nothing about what the tests cover.
        excludedProjects.add(":benchmarks")
        excludedClasses.add("*Test")
        verify {
            rule {
                groupBy = kotlinx.kover.gradle.plugin.dsl.GroupingEntityType.APPLICATION
                bound {
                    minValue = 80
                    coverageUnits = kotlinx.kover.gradle.plugin.dsl.CoverageUnit.LINE
                }
                bound {
                    minValue = 80
                    coverageUnits = kotlinx.kover.gradle.plugin.dsl.CoverageUnit.INSTRUCTION
                }
                bound {
                    minValue = 55
                    coverageUnits = kotlinx.kover.gradle.plugin.dsl.CoverageUnit.BRANCH
                }
            }
        }
    }
}

dependencyResolutionManagement {
    // Not supported in Kotlin Multiplatform plugin yet.
    // repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

    repositories {
        // Google/Firebase/GMS/Androidx libraries
        // Don't use exclusiveContent for androidx libraries so that snapshots work.
        google {
            content {
                includeGroupByRegex("android.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("org\\.chromium.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "fluxo-io"

include(":fluxo-io-rad")
include(":fluxo-io-rad-okio")
include(":fluxo-io-rad-kotlinx-io")
include(":fluxo-io-rad-coroutines")
include(":fluxo-io-bom")
// Unpublished test support; see conformance-test/build.gradle.kts.
include(":conformance-test")
// Unpublished; see benchmarks/build.gradle.kts.
include(":benchmarks")

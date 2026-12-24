plugins {
    alias(libs.plugins.android.lib) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.atomicfu) apply false
    alias(libs.plugins.kotlinx.bcv) apply false
    alias(libs.plugins.dokka) apply false
    alias(libs.plugins.fluxo.bcv.js) apply false
    alias(libs.plugins.gradle.doctor) apply false
    alias(libs.plugins.vanniktech.mvn.publish) apply false
    alias(libs.plugins.fluxo.kmp.conf)
}

// The release workflow sets SCM_TAG. `publicationConfig` has its own `scmTag`, but it is still null while the block runs.
val scmRef = providers.environmentVariable("SCM_TAG").orElse("dev")

// Setup project defaults.
fkcSetupRaw {
    explicitApi()

    projectName = "fluxo-io"
    description = "I/O functionality for Kotlin Multiplatform from Fluxo"
    githubProject = "fluxo-kt/fluxo-io"
    group = "io.github.fluxo-kt"

    publicationConfig {
        developerId = "amal"
        developerName = "Art Shendrik"
        developerEmail = "artyom.shendrik@gmail.com"
        licenseName = "MIT + No Capture License (MITNC-1.1)"
        // The release tag, not a branch: a published version keeps the license it was released with.
        licenseUrl = "https://github.com/fluxo-kt/fluxo-io/blob/${scmRef.get()}/LICENSE"
        inceptionYear = "2024"
        // Central Portal release stays manual (.github/AGENTS.md "Release publication").
        automaticRelease = false
    }

    enableApiValidation = true
    useDokka = true

    setupVerification = true
    enableGenericAndroidLint = true
    enableGradleDoctor = true
    experimentalLatestCompilation = true
    latestSettingsForTests = true
    // Without this, latestSettingsForTests also compiles tests for the newest JDK the build
    // finds, and the oldest-JDK test lane cannot load them (e.g. class file 65 on a Java 8 runtime).
    javaTestsLangTarget = libs.versions.javaLangTarget.get()
    allWarningsAsErrors = false
    optInInternal = true
    optIns = listOf(
        "kotlin.ExperimentalStdlibApi",
        "kotlin.js.ExperimentalJsExport",
    )
}


// Wasm tests need no npm packages, so KGP's wasm yarn lock is an empty header that nothing
// tracks. On Windows yarn writes no lock at all for such a workspace, and the store task then
// fails input validation ("build/wasm/yarn.lock doesn't exist"). The JS lock stays stored.
tasks.matching { it.name == "kotlinWasmStoreYarnLock" }.configureEach { enabled = false }

// Every copy must carry the license texts, and consumers get only the published files (each target has a sources jar).
// Only these two names: Android packaging drops their duplicates by default and fails on any other.
val licenseFiles = layout.projectDirectory.files("LICENSE", "NOTICE")

allprojects {
    // The supertype: Kotlin registers sources jars as `org.gradle.jvm.tasks.Jar`, not as the script-default `Jar`.
    tasks.withType<org.gradle.jvm.tasks.Jar>().configureEach { metaInf { from(licenseFiles) } }
    tasks.withType<Zip>().named { it.startsWith("bundle") && it.endsWith("Aar") }.configureEach {
        from(licenseFiles) { into("META-INF") }
    }

    plugins.withId("org.jetbrains.dokka") {
        extensions.configure<org.jetbrains.dokka.gradle.DokkaExtension>("dokka") {
            dokkaSourceSets.configureEach {
                if (name.startsWith("ios")) {
                    displayName.set("ios")
                }

                sourceLink {
                    localDirectory.set(rootDir)
                    remoteUrl("https://github.com/fluxo-kt/fluxo-io/blob/${scmRef.get()}")
                    remoteLineSuffix.set("#L")
                }
            }
        }
    }
}

// A single-file Java program run by the Gradle JVM's `java`: it scans text only, so keeping it out
// of build logic spares every build a compile and keeps configuration-cache entries valid on a
// fresh checkout. The file set and every rule live in scripts/VerifyBuildPolicy.java.
tasks.register<Exec>("verifyBuildPolicy") {
    group = "verification"
    description = "Verifies non-negotiable build, publication, and workflow policy invariants."
    val java = providers.systemProperty("java.home").map { "$it/bin/java" }
    commandLine(java.get(), "scripts/VerifyBuildPolicy.java", ".")
}

tasks.named("check") {
    dependsOn("verifyBuildPolicy")
}

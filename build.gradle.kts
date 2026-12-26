plugins {
    alias(libs.plugins.android.lib) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlinx.benchmark) apply false
    alias(libs.plugins.kotlin.allopen) apply false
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

allprojects {
    plugins.withId("org.jetbrains.dokka") {
        // Dokka ships every font twice; its CSS falls back to `.woff` only in browsers without `.woff2`,
        // and each docs jar goes to Maven Central, which limits megabytes per month.
        tasks.withType<org.gradle.jvm.tasks.Jar>().configureEach { exclude("ui-kit/fonts/*.woff") }

        // Central demands a javadoc jar beside every artifact, and Dokka writes the same pages for each. Only the
        // `-jvm` one, which Java IDEs open, carries them; the others hold a README that points there.
        val placeholder = rootProject.layout.projectDirectory.file("gradle/javadoc-placeholder/README.md")
        tasks.withType<org.gradle.jvm.tasks.Jar>()
            .matching { it.name.endsWith("DokkaJavadocJar") && it.name != "jvmDokkaJavadocJar" }
            .configureEach {
                from(placeholder)
                exclude { it.name != "README.md" }
            }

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

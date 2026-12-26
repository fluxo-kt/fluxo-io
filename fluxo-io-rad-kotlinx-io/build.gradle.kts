@file:OptIn(kotlinx.validation.ExperimentalBCVApi::class)

// Published adapter: the core stays dependency-free, this module carries the kotlinx-io dependency.
// No Android target: Android consumers get the JVM variant, which needs no Android API.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlinx.bcv)
    alias(libs.plugins.vanniktech.mvn.publish)
    alias(libs.plugins.dokka)
}

fkcSetupMultiplatform(
    optIns = listOf("fluxo.io.internal.InternalFluxoIoApi"),
    config = {
        setupCoroutines = false
        setupDependencies = false
        enablePublication = true
        // The artifactId; a module inherits the root's otherwise.
        projectName = "fluxo-io-rad-kotlinx-io"
        description = "kotlinx-io adapter for fluxo-io-rad: RandomAccessData as a RawSource."
        apiValidation {
            @Suppress("UnstableApiUsage")
            klibValidationEnabled = true
        }
    },
    kmp = {
        js { target { nodejs() } }
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
        wasmJs { target { nodejs() } }
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
        wasmWasi { target { nodejs() } }
        allDefaultTargets(android = false, js = false, wasm = false, wasmWasi = false)
        // The target groups skip every target Kotlin deprecates; name those still published.
        iosX64()
        androidNativeArm32(); androidNativeArm64(); androidNativeX64(); androidNativeX86()
    },
    kotlin = {
        common.main.dependencies {
            api(projects.fluxoIoRad)
            api(project.dependencies.platform(projects.fluxoIoBom))
            api(libs.kotlinx.io.core)
        }
        // Kotlin/JS links only against a standard library at least as new as the compiler.
        commonJs.main.dependencies {
            implementation(libs.kotlin.stdlib)
        }
        common.test.dependencies {
            implementation(libs.kotlin.test)
            implementation(projects.conformanceTest)
        }
    },
)

// Kotlin's WASI test driver preopens no directory, so no test here can create a file; the core tests
// `open(path)` on WASI, which this adapter only calls.
tasks.withType<org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest>()
    .matching { it.name == "wasmWasiNodeTest" }
    .configureEach { filter.excludeTestsMatching("*RadPathTest*") }

apiValidation {
    klib {
        enabled = true
    }
}


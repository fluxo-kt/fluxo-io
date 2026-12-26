@file:OptIn(kotlinx.validation.ExperimentalBCVApi::class)

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.lib)
    alias(libs.plugins.kotlinx.bcv)
    alias(libs.plugins.atomicfu)
    alias(libs.plugins.vanniktech.mvn.publish)
    alias(libs.plugins.dokka)
    alias(libs.plugins.fluxo.bcv.js)
}

fkcSetupMultiplatform(
    namespace = "kt.fluxo.io.rad",
    optIns = listOf(
        "fluxo.io.internal.InternalFluxoIoApi",
        "kotlin.ExperimentalMultiplatform",
        "kotlin.ExperimentalSubclassOptIn",
    ),
    config = {
        projectName = "fluxo-io"
        description = "I/O functionality for Kotlin Multiplatform from Fluxo" +
            ", including read-only random data access interface with multiple implementations" +
            ", and more."

        setupCoroutines = false
        setupDependencies = false
        enablePublication = true
        // The artifactId; a module inherits the root's otherwise.
        projectName = "fluxo-io-rad"
        description = "Read-only random-access I/O for Kotlin Multiplatform."
        apiValidation {
            ignoredPackages.add("fluxo.io.internal")
            @Suppress("UnstableApiUsage")
            klibValidationEnabled = true
            tsApiChecks = true
        }
    },
    kmp = {
        js {
            target {
                nodejs {
                    // Stops only a hang. A 4 GB sparse file is free on APFS, but macOS tmpfs
                    // allocates all of it: 14 s on a busy machine, against Mocha's default limit of 2 s.
                    testTask { useMocha { timeout = "180s" } }
                }
                binaries.executable()
                useEsModules()
                compilerOptions {
                    moduleKind.set(org.jetbrains.kotlin.gradle.dsl.JsModuleKind.MODULE_ES)
                    sourceMap.set(true)
                    useEsClasses.set(true)
                }
                compilations.configureEach {
                    compileTaskProvider.configure {
                        compilerOptions {
                            moduleKind.set(org.jetbrains.kotlin.gradle.dsl.JsModuleKind.MODULE_ES)
                            sourceMap.set(true)
                            useEsClasses.set(true)
                        }
                    }
                }
            }
        }
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
        wasmJs {
            target {
                nodejs()
                binaries.executable()
                // `wasmMemory`, the only way JS code reaches the linear memory since Kotlin 2.5, needs
                // API 2.4. No consumer loses: reading this klib takes a newer compiler than that.
                compilations.configureEach {
                    compileTaskProvider.configure {
                        compilerOptions {
                            languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_4)
                            apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_4)
                            optIn.addAll(
                                "kotlin.js.ExperimentalWasmJsInterop",
                                "kotlin.wasm.ExperimentalWasmInterop",
                            )
                        }
                    }
                }
            }
        }
        // Declared here, not via allDefaultTargets: fkc adds wasmWasi only together with its
        // own wasmJs, which this build declares itself.
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
        wasmWasi { target { nodejs() } }
        allDefaultTargets(js = false, wasm = false, wasmWasi = false)
        // The target groups skip every target Kotlin deprecates; name those still published.
        iosX64()
        androidNativeArm32(); androidNativeArm64(); androidNativeX64(); androidNativeX86()
    },
    kotlin = {
        common.main.dependencies {
            // Gradle aligns every fluxo-io artifact a consumer uses to one version (see the BOM).
            api(project.dependencies.platform(projects.fluxoIoBom))
        }
        common.test.dependencies {
            implementation(libs.kotlin.test)
            implementation(projects.conformanceTest)
        }

        val commonJvm = commonJvm
        commonJvm.main.dependencies {
            compileOnly(libs.androidx.annotation)
            compileOnly(libs.jetbrains.annotation)
            compileOnly(libs.jsr305)
            compileOnly(libs.coroutines)
        }
        commonJvm.test.dependencies {
            implementation(libs.coroutines)
            implementation(libs.kotlin.test.junit)
            implementation(libs.coroutines.test)
            implementation(libs.lincheck)
        }

    //    sourceSets.jvmTest.configure {
    //        dependsOn(commonJvm.main)
    //    }

        val commonJs = commonJs
        commonJs.main.dependencies {
            // Kotlin/JS doesn't support an older standard library than the compiler.
            implementation(libs.kotlin.stdlib)
        }
    },
)

// Coordinates, POM, signing and Central settings are shared by every published module in the
// root build script; only the description is per module.

// Since 2.5 Kotlin writes no `.d.ts` for a module that exports nothing to JS. fluxo-bcv-js 1.3.3 then fails on a
// clean build and, worse, compares the previous dump when one is left over. An empty dump is the truth here, and the
// check still fails once something gets exported. Delete with the first plugin version that dumps an empty API itself.
// `matching`, not `named`: a KMP_TARGETS filter can leave the task out.
tasks.matching { it.name == "tsApiBuild" }.configureEach {
    val dump = outputs.files
    doFirst { dump.forEach { it.delete() } }
    doLast { dump.forEach { it.createNewFile() } }
}

// Kotlin's WASI test driver preopens no directory (KT-65179), so a WASI test can reach no file.
// Map the guest's /tmp to this task's temp dir by patching the generated driver just before the
// run. Only a Provider and a File are captured, which keeps the configuration cache valid.
// `matching`, not `named`: a KMP_TARGETS filter can leave the task out.
tasks.matching { it.name == "wasmWasiNodeTest" }.configureEach {
    val driver = layout.buildDirectory.file(
        "compileSync/wasmWasi/test/testDevelopmentExecutable/kotlin/fluxo-io-fluxo-io-rad-test.mjs",
    )
    val tmpDir = temporaryDir
    doFirst {
        val file = driver.get().asFile
        val original = "new WASI({ version: 'preview1', args: argv, env, })"
        // `temporaryDir` creates the directory only when configuration reads it, so a configuration
        // cache hit on a fresh checkout leaves it absent, and Node's WASI fails on a missing preopen.
        tmpDir.mkdirs()
        val hostDir = tmpDir.absolutePath.replace("\\", "\\\\").replace("'", "\\'")
        val text = file.readText()
        if (original !in text) {
            // Already patched when the sync task left its output in place.
            check("preopens: { '/tmp'" in text) { "The KGP WASI test driver changed; update this patch: $file" }
            return@doFirst
        }
        file.writeText(
            text.replace(original, "new WASI({ version: 'preview1', args: argv, env, preopens: { '/tmp': '$hostDir' } })"),
        )
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>()
    .matching { it.name == "compileAndroidDeviceTest" }
    .configureEach {
        // D8 rewrites test APK metadata and can reject the experimental test language level.
        val language = org.jetbrains.kotlin.gradle.dsl.KotlinVersion.fromVersion(
            libs.versions.kotlinLangVersion.get(),
        )
        compilerOptions.languageVersion.set(language)
        compilerOptions.apiVersion.set(language)
        compilerOptions.progressiveMode.set(false)
    }

kotlin {
    android {
        // Host tests use SDK stubs and cannot exercise real ParcelFileDescriptor semantics.
        withDeviceTest {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
        optimization {
            consumerKeepRules.apply {
                publish = true
                file("src/commonJvmMain/resources/META-INF/proguard/fluxo-io-rad.pro")
            }
        }
    }

    // `matching`, not `named`: a KMP_TARGETS filter can leave either source set out.
    sourceSets.matching { it.name == "androidMain" }.configureEach {
        dependsOn(sourceSets.getByName("commonJvmMain"))
    }
    sourceSets.matching { it.name == "androidDeviceTest" }.configureEach {
        dependencies {
            implementation(libs.kotlin.test.junit)
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.annotation)
        }
    }
    // Node's async fs and Blob reads complete on the event loop, so their tests must suspend;
    // runTest returns the Promise the JS test runners wait for.
    sourceSets.matching { it.name == "webTest" }.configureEach {
        dependencies { implementation(libs.coroutines.test) }
    }
}

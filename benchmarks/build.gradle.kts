// Unpublished: measures how long each source takes to read a real file. The workloads live once in
// `commonJvmMain`; JMH runs them on the JVM and androidx.benchmark on Android devices, so both
// always measure the same work. fluxo-kmp-conf sees the benchmark plugin and leaves this module out
// of publication and API checks. How to run it: CONTRIBUTING.md.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.lib)
    alias(libs.plugins.kotlinx.benchmark)
    // JMH subclasses the benchmark classes; fluxo-kmp-conf configures this for them.
    alias(libs.plugins.kotlin.allopen)
}

fkcSetupMultiplatform(
    namespace = "kt.fluxo.io.benchmarks",
    config = {
        setupCoroutines = false
        setupDependencies = false
        // SeekableByteChannel needs API 24.
        androidMinSdk = 24
    },
    kmp = {
        jvm()
        androidLibrary()
    },
    kotlin = {
        commonJvm.main.dependencies {
            implementation(projects.fluxoIoRad)
            implementation(libs.androidx.annotation)
            implementation(projects.fluxoIoRadCoroutines)
        }
        commonJvm.test.dependencies {
            implementation(libs.kotlin.test.junit)
        }
    },
)

benchmark {
    configurations {
        // Proves that every benchmark still runs; its figures mean nothing.
        register("smoke") {
            warmups = 0
            iterations = 1
            iterationTime = 1
            iterationTimeUnit = "ms"
            param("megabytes", 1)
            param("bufferSize", 65_536)
            advanced("jvmForks", 1)
        }
    }
}

kotlin {
    android {
        withDeviceTest {
            instrumentationRunner = "androidx.benchmark.junit4.AndroidBenchmarkRunner"
        }
    }

    sourceSets.getByName("commonJvmMain").dependsOn(sourceSets.getByName("commonMain"))
    // `matching`, not `named`: a KMP_TARGETS filter can leave a source set out.
    sourceSets.matching { it.name == "jvmMain" || it.name == "androidMain" }.configureEach {
        dependsOn(sourceSets.getByName("commonJvmMain"))
    }
    sourceSets.getByName("commonJvmTest").dependsOn(sourceSets.getByName("commonTest"))
    sourceSets.matching { it.name == "jvmTest" }.configureEach {
        dependsOn(sourceSets.getByName("commonJvmTest"))
    }
    sourceSets.matching { it.name == "androidDeviceTest" }.configureEach {
        dependencies {
            implementation(libs.androidx.benchmark.junit4)
            implementation(libs.androidx.test.runner)
        }
    }
}

// Only this compilation: androidx.benchmark inlines Java 11 bytecode, while the JVM tests here must
// still run on Java 8.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>()
    .matching { it.name == "compileAndroidDeviceTest" }
    .configureEach {
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }

// fluxo-kmp-conf adds the JMH runner's runtime to common code. Android measures with
// androidx.benchmark, and that runtime calls `java.lang.management`, which Android lacks.
configurations.matching { it.name.startsWith("android") }.configureEach {
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-benchmark-runtime")
}

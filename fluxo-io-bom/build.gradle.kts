// Version alignment for every published fluxo-io artifact. The adapters call the core's internal
// API, so a core and an adapter from different releases can fail at run time. Each module also
// depends on this platform, so Gradle aligns them on its own; Maven users import it as a BOM.
plugins {
    `java-platform`
    alias(libs.plugins.vanniktech.mvn.publish)
}

dependencies {
    constraints {
        api(projects.fluxoIoRad)
        api(projects.fluxoIoRadOkio)
        api(projects.fluxoIoRadKotlinxIo)
        api(projects.fluxoIoRadCoroutines)
        // Maven reads no Gradle metadata, so it cannot get from `fluxo-io-rad` to the JVM
        // artifact: a Maven project names the `-jvm` artifacts itself.
        val modules = listOf(
            projects.fluxoIoRad,
            projects.fluxoIoRadOkio,
            projects.fluxoIoRadKotlinxIo,
            projects.fluxoIoRadCoroutines,
        )
        for (module in modules) {
            api("io.github.fluxo-kt:${module.name}-jvm:${libs.versions.version.get()}")
        }
    }
}

// Gradle reads the same constraints from the POM, and each file on Maven Central costs four of the monthly limit.
tasks.withType<GenerateModuleMetadata>().configureEach { enabled = false }

// fluxo-kmp-conf publishes a `java-platform` module as Vanniktech's JavaPlatform.
fkcSetupRaw {
    enablePublication = true
    // The artifactId; a module inherits the root's otherwise.
    projectName = "fluxo-io-bom"
    description = "fluxo-io BOM: keeps fluxo-io-rad and its adapters on one version."
}

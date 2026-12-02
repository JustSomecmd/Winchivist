enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "winchivist"

// The Windows app
include(":app")

// TubeArchivist's and the JRWI archiver's API clients and models come from the library both apps
// share, media-clients-kotlin (app/build.gradle.kts)

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

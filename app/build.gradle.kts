import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Winchivist: Tubedroid for Windows, with the TubeArchivist pages of the phone app and mpv playing
// the videos
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

java { toolchain { languageVersion = Versions.JAVA } }

dependencies {
    // TubeArchivist's and the JRWI archiver's API clients and models, shared with Tubedroid
    implementation(libs.media.clients)
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.mp.material3)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.jna.platform)
    // Reads the HTML of the JRWI archive's posts and comments
    implementation(libs.jsoup)
    // Jellyfin's own library, as the phone app uses
    implementation(libs.jellyfin.core)
    // The Jellyfin library logs through SLF4J but leaves adding it to the app. Its logs aren't
    // kept, as the phone app keeps them only for Android's log
    implementation(libs.slf4j.api)
    runtimeOnly(libs.slf4j.nop)
}

// The version of the installer, from the build number on GitHub
val desktopVersion = providers.gradleProperty("desktopVersion").orElse("1.1.0")

// Gives memory the app no longer uses back to Windows, which counts most while it waits in the
// tray: a smaller share of the heap is kept free, and a check runs every two minutes it's idle
val memoryArgs =
    listOf("-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=30", "-XX:G1PeriodicGCInterval=120000")

compose.desktop {
    application {
        mainClass = "dev.jdtech.tubedroid.desktop.MainKt"
        jvmArgs += memoryArgs

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Winchivist"
            packageVersion = desktopVersion.get()
            description = "TubeArchivist client"
            vendor = "Winchivist"
            includeAllModules = true
            // libmpv-2.dll goes in resources/windows-x64, put there by the build on GitHub
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            windows {
                // Made from icons/winchivist.svg
                iconFile.set(project.file("icons/winchivist.ico"))
                menuGroup = "Winchivist"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // Keeps installs of newer versions replacing older ones
                upgradeUuid = "7f6b3c1e-4d2a-4b8e-9c5f-2a1d6e8b9c40"
            }
        }
    }
}

// Draws each page with sample data into PNG files, to check the layout without running the app
tasks.register<JavaExec>("renderScreens") {
    group = "verification"
    description = "Renders the pages with sample data into build/screens."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "dev.jdtech.tubedroid.desktop.preview.RenderScreensKt"
    val output = layout.buildDirectory.dir("screens")
    args(output.get().asFile.absolutePath)
    jvmArgs("-Djava.awt.headless=true")
    // The same memory settings as the app, so one this Java doesn't know fails here, not on a PC
    jvmArgs(memoryArgs)
    javaLauncher = javaToolchains.launcherFor { languageVersion = Versions.JAVA }
}

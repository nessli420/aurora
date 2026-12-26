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
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // jitpack builds whatever a github repository holds, so it is only asked for the libraries published nowhere else
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroup("com.github.TeamNewPipe")
                includeGroup("com.github.Adonai")
                includeGroup("com.github.nessli420")
            }
        }
    }
}

rootProject.name = "Aurora"
include(":core", ":desktop")

// -Paurora.desktopOnly=true leaves out the android modules, so the desktop app builds without an android sdk
val desktopOnly = providers.gradleProperty("aurora.desktopOnly").orNull == "true"
if (!desktopOnly) {
    include(":app")
    include(":extension-sdk", ":extension-example")
    project(":extension-example").projectDir = file("examples/extension")

    // Vendored decent-player USB bit-perfect driver + Media3 wrapper (MIT). Experimental.
    include(":decent-usb-audio-driver")
    include(":decent-usb-audio-wrapper-media3")
    project(":decent-usb-audio-driver").projectDir = file("decent/decent-usb-audio-driver")
    project(":decent-usb-audio-wrapper-media3").projectDir = file("decent/decent-usb-audio-wrapper-media3")
}

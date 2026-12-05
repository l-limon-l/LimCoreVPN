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
    }
}

rootProject.name = "LimCoreVPN"

// Platform-neutral code (parsers, Xray config builder, settings, subscriptions).
include(":shared")
// The old Windows app (Compose Desktop), replaced by windows/ and not in the public tree.
if (file("desktop/build.gradle.kts").exists()) include(":desktop")

// The Android app needs the Android SDK; machines that only build the desktop app skip it
// (or force it with -Plimcore.android=true / false).
val androidSdk = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
val localSdk = file("local.properties").takeIf { it.exists() }?.readText()?.contains("sdk.dir") == true
val withAndroid = providers.gradleProperty("limcore.android").orNull?.toBoolean()
    ?: (androidSdk != null && file(androidSdk).exists() || localSdk)
if (withAndroid) include(":app")
